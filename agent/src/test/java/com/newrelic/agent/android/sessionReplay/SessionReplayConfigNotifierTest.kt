/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SessionReplayConfigNotifierTest {

    /** Holds posted work until the test drains it, standing in for the main looper. */
    private class QueueExecutor : Executor {
        private val queue = java.util.ArrayDeque<Runnable>()

        @Synchronized
        override fun execute(command: Runnable) {
            queue.add(command)
        }

        @Synchronized
        fun size(): Int = queue.size

        fun drain() {
            while (true) {
                val next = synchronized(this) { queue.poll() } ?: return
                next.run()
            }
        }
    }

    private class Call(val configuration: Map<String, Any>) {
        val recordingMode get() = configuration["recordingMode"]
        val enabled get() = configuration["enabled"]
    }

    private class Recorder : SessionReplayConfigListener {
        val calls = mutableListOf<Call>()

        override fun onSessionReplayConfigChanged(configuration: Map<String, Any>) {
            calls.add(Call(configuration))
        }
    }

    private class Reset(val sessionId: String, val configuration: Map<String, Any>)

    private class ResetRecorder(private val events: MutableList<String>? = null) : SessionResetListener {
        val calls = mutableListOf<Reset>()

        override fun onSessionReset(sessionId: String, configuration: Map<String, Any>) {
            calls.add(Reset(sessionId, configuration))
            events?.add("reset:$sessionId")
        }
    }

    private lateinit var executor: QueueExecutor
    private lateinit var notifier: SessionReplayConfigNotifier

    @Volatile
    private var mode = SessionReplayMode.OFF

    @Volatile
    private var sessionId: String? = "session-a"

    private fun config(enabled: Boolean = true, maskAllImages: Boolean = true) =
        SessionReplayConfiguration().apply {
            setEnabled(enabled)
            setMaskAllImages(maskAllImages)
        }

    @Before
    fun setUp() {
        executor = QueueExecutor()
        mode = SessionReplayMode.OFF
        sessionId = "session-a"
        notifier = SessionReplayConfigNotifier(
            SessionReplayModeSource { mode },
            executor,
            SessionReplaySessionIdSource { sessionId },
        )
    }

    @Test
    fun publishDeliversTheConfigurationAndModeToEveryListener() {
        val first = Recorder()
        val second = Recorder()
        notifier.add(first)
        notifier.add(second)
        mode = SessionReplayMode.FULL

        notifier.publish(config(enabled = true))
        executor.drain()

        for (recorder in listOf(first, second)) {
            assertEquals(1, recorder.calls.size)
            assertEquals(true, recorder.calls[0].enabled)
            assertEquals("full", recorder.calls[0].recordingMode)
        }
    }

    @Test
    fun publishDoesNotCallListenersOnThePublishingThread() {
        val recorder = Recorder()
        notifier.add(recorder)

        notifier.publish(config())

        assertTrue("nothing runs until the executor runs it", recorder.calls.isEmpty())
        assertEquals(1, executor.size())
    }

    @Test
    fun theListenerSeesTheConfigurationAsItWasWhenPublished() {
        val recorder = Recorder()
        notifier.add(recorder)
        val live = config(maskAllImages = true)

        notifier.publish(live)
        live.setMaskAllImages(false) // the harvest thread keeps updating the live object
        executor.drain()

        assertEquals(true, recorder.calls[0].configuration["maskAllImages"])
    }

    @Test
    fun theListenerSeesTheModeAsItWasWhenPublished() {
        val recorder = Recorder()
        notifier.add(recorder)
        mode = SessionReplayMode.ERROR

        notifier.publish(config())
        mode = SessionReplayMode.FULL
        executor.drain()

        assertEquals("error", recorder.calls[0].recordingMode)
    }

    @Test
    fun notificationsArriveInTheOrderTheyWerePublished() {
        val recorder = Recorder()
        notifier.add(recorder)

        mode = SessionReplayMode.ERROR
        notifier.publish(config())
        mode = SessionReplayMode.FULL
        notifier.publish(config())
        mode = SessionReplayMode.OFF
        notifier.publish(config())
        executor.drain()

        assertEquals(listOf("error", "full", "off"), recorder.calls.map { it.recordingMode })
    }

    @Test
    fun theLastNotificationCarriesTheFinalStateWhenChangesRace() {
        val recorder = Recorder()
        notifier.add(recorder)
        val modes = SessionReplayMode.values()

        val workers = (0 until 8).map { worker ->
            thread(start = false) {
                repeat(200) { step ->
                    mode = modes[(worker + step) % modes.size]
                    notifier.publish(config())
                }
            }
        }
        workers.forEach { it.start() }
        workers.forEach { it.join() }
        val finalMode = mode
        executor.drain()

        assertEquals(8 * 200, recorder.calls.size)
        assertEquals(finalMode.value, recorder.calls.last().recordingMode)
    }

    @Test
    fun aThrowingListenerDoesNotStopTheOthersOrReachTheCaller() {
        val before = Recorder()
        val after = Recorder()
        notifier.add(before)
        notifier.add(SessionReplayConfigListener { throw IllegalStateException("listener bug") })
        notifier.add(SessionReplayConfigListener { throw NoSuchMethodError("linked against an older agent") })
        notifier.add(after)

        notifier.publish(config())
        executor.drain() // must not throw

        assertEquals(1, before.calls.size)
        assertEquals(1, after.calls.size)
    }

    @Test
    fun aListenerThatRegistersLateGetsTheLatestStateOnce() {
        mode = SessionReplayMode.FULL
        notifier.publish(config(enabled = true))
        executor.drain()
        val late = Recorder()

        notifier.add(late)
        assertTrue("the replay is queued, not run inside add()", late.calls.isEmpty())
        executor.drain()

        assertEquals(1, late.calls.size)
        assertEquals(true, late.calls[0].enabled)
        assertEquals("full", late.calls[0].recordingMode)
    }

    @Test
    fun aListenerThatRegistersBeforeAnythingWasPublishedIsNotCalled() {
        val recorder = Recorder()

        notifier.add(recorder)
        executor.drain()

        assertTrue(recorder.calls.isEmpty())
    }

    @Test
    fun theReplayCarriesTheLatestStateNotAnEarlierOne() {
        mode = SessionReplayMode.ERROR
        notifier.publish(config())
        mode = SessionReplayMode.FULL
        notifier.publish(config())
        executor.drain()
        val late = Recorder()

        notifier.add(late)
        executor.drain()

        assertEquals(listOf("full"), late.calls.map { it.recordingMode })
    }

    @Test
    fun aListenerAddedBetweenAPublishAndItsDeliveryHearsThatStateOnce() {
        val early = Recorder()
        notifier.add(early)
        mode = SessionReplayMode.FULL
        notifier.publish(config()) // queued, not yet delivered
        val late = Recorder()

        notifier.add(late) // queues a replay of the state above
        executor.drain()

        assertEquals(1, early.calls.size)
        assertEquals(1, late.calls.size)
        assertEquals("full", late.calls[0].recordingMode)
    }

    @Test
    fun aRemovedListenerIsNotCalledEvenForWorkAlreadyQueued() {
        val removed = Recorder()
        val kept = Recorder()
        notifier.add(removed)
        notifier.add(kept)

        notifier.publish(config())
        assertTrue(notifier.remove(removed))
        executor.drain()

        assertTrue(removed.calls.isEmpty())
        assertEquals(1, kept.calls.size)
    }

    @Test
    fun addingTheSameListenerTwiceIsANoOp() {
        val recorder = Recorder()

        assertTrue(notifier.add(recorder))
        assertFalse(notifier.add(recorder))
        notifier.publish(config())
        executor.drain()

        assertEquals(1, recorder.calls.size)
    }

    @Test
    fun nullAndUnknownListenersAreIgnored() {
        assertFalse(notifier.add(null))
        assertFalse(notifier.remove(null))
        assertFalse(notifier.remove(Recorder()))
    }

    @Test
    fun publishWithoutListenersPostsNothingButRemembersTheState() {
        mode = SessionReplayMode.ERROR

        notifier.publish(config())
        assertEquals(0, executor.size())
        val late = Recorder()
        notifier.add(late)
        executor.drain()

        assertEquals(listOf("error"), late.calls.map { it.recordingMode })
    }

    @Test
    fun resetForgetsListenersAndTheLatestState() {
        val recorder = Recorder()
        notifier.add(recorder)
        notifier.publish(config())
        executor.drain()

        notifier.reset()
        val late = Recorder()
        notifier.add(late)
        notifier.publish(config())
        executor.drain()

        assertEquals(1, recorder.calls.size)
        assertEquals(1, late.calls.size)
    }

    @Test
    fun aDisabledConfigurationIsReportedAsOffEvenWhileTheModeSourceSaysFull() {
        val recorder = Recorder()
        notifier.add(recorder)
        mode = SessionReplayMode.FULL // nothing resets the mode manager when a later config disables replay

        notifier.publish(config(enabled = false))
        executor.drain()

        assertEquals(mapOf<String, Any>("enabled" to false, "recordingMode" to "off"), recorder.calls[0].configuration)
    }

    @Test
    fun anEnabledConfigurationDeliversAllSevenKeys() {
        val recorder = Recorder()
        notifier.add(recorder)
        mode = SessionReplayMode.ERROR

        notifier.publish(config(enabled = true, maskAllImages = false))
        executor.drain()

        assertEquals(
            setOf(
                "enabled", "mode", "recordingMode", "maskApplicationText", "maskUserInputText",
                "maskAllImages", "maskAllUserTouches",
            ),
            recorder.calls[0].configuration.keys
        )
        assertEquals("error", recorder.calls[0].recordingMode)
        assertEquals(false, recorder.calls[0].configuration["maskAllImages"])
    }

    @Test
    fun theDeliveredMapIsUnmodifiable() {
        val recorder = Recorder()
        notifier.add(recorder)

        notifier.publish(config())
        executor.drain()

        @Suppress("UNCHECKED_CAST")
        val delivered = recorder.calls[0].configuration as MutableMap<String, Any>
        assertThrows(UnsupportedOperationException::class.java) { delivered["enabled"] = false }
    }

    @Test
    fun publishNeverThrowsEvenWhenTheModeSourceFails() {
        var failing = true
        notifier = SessionReplayConfigNotifier(
            SessionReplayModeSource {
                if (failing) throw IllegalStateException("mode source bug")
                mode
            },
            executor
        )
        val recorder = Recorder()
        notifier.add(recorder)

        notifier.publish(config()) // must not throw
        executor.drain()
        assertTrue(recorder.calls.isEmpty())

        failing = false
        mode = SessionReplayMode.FULL
        notifier.publish(config())
        executor.drain()

        assertEquals(listOf("full"), recorder.calls.map { it.recordingMode })
    }

    @Test
    fun aReplayToAThrowingListenerDoesNotThrowOrBlockOthers() {
        notifier.publish(config())
        executor.drain()
        val recorder = Recorder()

        notifier.add(SessionReplayConfigListener { throw IllegalStateException("listener bug") })
        notifier.add(recorder)
        executor.drain() // must not throw

        assertEquals(1, recorder.calls.size)
    }

    @Test
    fun aSecondPublishWaitsUntilTheFirstHasReadTheModeAndPosted() {
        val calls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        notifier = SessionReplayConfigNotifier(
            SessionReplayModeSource {
                if (calls.getAndIncrement() == 0) {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                mode
            },
            executor
        )
        notifier.add(Recorder())

        val first = thread { notifier.publish(config()) }
        assertTrue("the first publish reads the mode", entered.await(5, TimeUnit.SECONDS))
        val second = thread { notifier.publish(config()) }
        second.join(200)

        assertTrue("the second publish is still blocked on the lock", second.isAlive)
        assertEquals(1, calls.get())
        assertEquals(0, executor.size())

        release.countDown()
        first.join(5000)
        second.join(5000)

        assertEquals(2, executor.size())
    }

    // ---- session reset ----

    @Test
    fun aNewSessionIdAnnouncesTheResetBeforeTheConfigurationFromOneTask() {
        val events = mutableListOf<String>()
        val resets = ResetRecorder(events)
        val configs = Recorder()
        notifier.addResetListener(resets)
        notifier.add(SessionReplayConfigListener { events.add("config") })
        notifier.add(configs)
        mode = SessionReplayMode.FULL

        notifier.publish(config())

        assertEquals("reset and config share one executor task", 1, executor.size())
        executor.drain()

        assertEquals(listOf("reset:session-a", "config"), events)
        assertEquals("session-a", resets.calls[0].sessionId)
        assertSame(
            "the reset carries the same map the configuration listeners get",
            resets.calls[0].configuration,
            configs.calls[0].configuration,
        )
        assertEquals("full", resets.calls[0].configuration["recordingMode"])
    }

    @Test
    fun theSameSessionIdSendsOnlyTheConfiguration() {
        val resets = ResetRecorder()
        val configs = Recorder()
        notifier.addResetListener(resets)
        notifier.add(configs)

        notifier.publish(config())
        notifier.publish(config())
        executor.drain()

        assertEquals(1, resets.calls.size)
        assertEquals(2, configs.calls.size)
    }

    @Test
    fun aChangedSessionIdAnnouncesAgain() {
        val resets = ResetRecorder()
        notifier.addResetListener(resets)

        notifier.publish(config())
        sessionId = "session-b"
        notifier.publish(config())
        executor.drain()

        assertEquals(listOf("session-a", "session-b"), resets.calls.map { it.sessionId })
    }

    @Test
    fun theResetIsNotDeliveredOnThePublishingThread() {
        val resets = ResetRecorder()
        notifier.addResetListener(resets)

        notifier.publish(config())

        assertTrue(resets.calls.isEmpty())
        assertEquals(1, executor.size())
    }

    @Test
    fun aPublishWithNoListenersStillRemembersTheAnnouncedId() {
        notifier.publish(config()) // nobody is listening; session-a is announced to no one
        assertEquals(0, executor.size())
        val resets = ResetRecorder()
        notifier.addResetListener(resets)

        notifier.publish(config()) // same session
        executor.drain()

        assertTrue("a listener that registers later does not see an old session as new", resets.calls.isEmpty())
    }

    @Test
    fun aResetListenerThatRegistersLateIsNotReplayedTheCurrentSession() {
        notifier.add(Recorder())
        notifier.publish(config())
        executor.drain()

        val late = ResetRecorder()
        notifier.addResetListener(late)
        executor.drain()

        assertTrue(late.calls.isEmpty())
    }

    @Test
    fun aListenerThatRegistersLateStillHearsTheNextSession() {
        notifier.publish(config())
        val late = ResetRecorder()
        notifier.addResetListener(late)

        sessionId = "session-b"
        notifier.publish(config())
        executor.drain()

        assertEquals(listOf("session-b"), late.calls.map { it.sessionId })
    }

    @Test
    fun aThrowingResetListenerDoesNotStopTheOthersOrTheConfigurationListeners() {
        val before = ResetRecorder()
        val after = ResetRecorder()
        val configs = Recorder()
        notifier.addResetListener(before)
        notifier.addResetListener(SessionResetListener { _, _ -> throw IllegalStateException("listener bug") })
        notifier.addResetListener(SessionResetListener { _, _ -> throw NoSuchMethodError("linked against an older agent") })
        notifier.addResetListener(after)
        notifier.add(configs)

        notifier.publish(config())
        executor.drain() // must not throw

        assertEquals(1, before.calls.size)
        assertEquals(1, after.calls.size)
        assertEquals(1, configs.calls.size)
    }

    @Test
    fun aNullOrEmptySessionIdNeverAnnouncesAndIsNotRecorded() {
        val resets = ResetRecorder()
        notifier.addResetListener(resets)

        sessionId = null
        notifier.publish(config())
        sessionId = ""
        notifier.publish(config())
        executor.drain()
        assertTrue(resets.calls.isEmpty())

        sessionId = "session-a"
        notifier.publish(config())
        executor.drain()
        assertEquals(listOf("session-a"), resets.calls.map { it.sessionId })
    }

    @Test
    fun aSessionIdSourceThatThrowsStillDeliversTheConfiguration() {
        notifier = SessionReplayConfigNotifier(
            SessionReplayModeSource { mode },
            executor,
            SessionReplaySessionIdSource { throw IllegalStateException("id source bug") },
        )
        val resets = ResetRecorder()
        val configs = Recorder()
        notifier.addResetListener(resets)
        notifier.add(configs)

        notifier.publish(config()) // must not throw
        executor.drain()

        assertTrue(resets.calls.isEmpty())
        assertEquals(1, configs.calls.size)
    }

    @Test
    fun aDisabledConfigurationAnnouncesTheOffMap() {
        val resets = ResetRecorder()
        notifier.addResetListener(resets)
        mode = SessionReplayMode.FULL

        notifier.publish(config(enabled = false))
        executor.drain()

        assertEquals(
            mapOf<String, Any>("enabled" to false, "recordingMode" to "off"),
            resets.calls[0].configuration,
        )
    }

    @Test
    fun resetListenersAreAddedAndRemovedLikeConfigListeners() {
        val resets = ResetRecorder()

        assertTrue(notifier.addResetListener(resets))
        assertFalse(notifier.addResetListener(resets))
        assertFalse(notifier.addResetListener(null))
        assertFalse(notifier.removeResetListener(null))
        assertFalse(notifier.removeResetListener(ResetRecorder()))

        notifier.publish(config())
        assertTrue(notifier.removeResetListener(resets))
        executor.drain()

        assertTrue("a removed listener is not called even for work already queued", resets.calls.isEmpty())
    }

    @Test
    fun theDeliveredResetMapIsUnmodifiable() {
        val resets = ResetRecorder()
        notifier.addResetListener(resets)

        notifier.publish(config())
        executor.drain()

        @Suppress("UNCHECKED_CAST")
        val delivered = resets.calls[0].configuration as MutableMap<String, Any>
        assertThrows(UnsupportedOperationException::class.java) { delivered["enabled"] = false }
    }

    @Test
    fun resetForgetsResetListenersAndTheAnnouncedId() {
        val resets = ResetRecorder()
        notifier.addResetListener(resets)
        notifier.publish(config())
        executor.drain()

        notifier.reset()
        val again = ResetRecorder()
        notifier.addResetListener(again)
        notifier.publish(config()) // session-a again, but the notifier forgot it announced it
        executor.drain()

        assertEquals(1, resets.calls.size)
        assertEquals(listOf("session-a"), again.calls.map { it.sessionId })
    }
}
