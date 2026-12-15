/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.newrelic.agent.android.AgentConfiguration
import com.newrelic.agent.android.ApplicationFramework
import com.newrelic.agent.android.sessionReplay.capture.SessionReplayFileManager
import com.newrelic.agent.android.util.Constants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ERROR mode for events captured outside the agent (Flutter): they are buffered in the working
 * file's sliding window, never uploaded while in ERROR, and kept whole for the next harvest once an
 * error switches the session to FULL.
 */
@RunWith(RobolectricTestRunner::class)
class SessionReplayErrorModeTest {

    private val meta = 4
    private val full = 2
    private val inc = 3

    private lateinit var application: Application

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        SessionReplay.deInitialize()
        val configuration = AgentConfiguration().apply { applicationFramework = ApplicationFramework.Flutter }
        SessionReplay.initialize(application, Handler(Looper.getMainLooper()), configuration, SessionReplayMode.ERROR)
        // sets up the file manager and the working file; the manager's mode, which the gate reads, stays ERROR
        SessionReplay.initSessionReplay(SessionReplayMode.FULL)
        SessionReplay.startRecording(SessionReplayMode.ERROR)
    }

    @After
    fun tearDown() {
        SessionReplay.deInitialize()
    }

    private fun singleton(): SessionReplay {
        val field = SessionReplay::class.java.getDeclaredField("instance")
        field.isAccessible = true
        return field.get(null) as SessionReplay
    }

    private fun slidingWindowTask(): Any? {
        val field = SessionReplay::class.java.getDeclaredField("slidingWindowTask")
        field.isAccessible = true
        return field.get(null)
    }

    private fun tick() {
        val method = SessionReplay::class.java.getDeclaredMethod("handleSlidingWindowTick")
        method.isAccessible = true
        method.invoke(null)
    }

    private fun batch(vararg typeAndAgeMs: Pair<Int, Long>): String {
        val now = System.currentTimeMillis()
        return typeAndAgeMs.joinToString(prefix = "[", postfix = "]") { (type, age) ->
            """{"type":$type,"timestamp":${now - age}}"""
        }
    }

    private fun types(): List<Int> {
        val events = SessionReplayFileManager.readEventsAsJsonArray()
        return (0 until events.size()).map { events[it].asJsonObject["type"].asInt }
    }

    /** The events are written by the ingest thread and pruned on the file-write pool, so poll the file. */
    private fun awaitTypes(expected: List<Int>) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (types() == expected) return
            Thread.sleep(25)
        }
        assertEquals("event types in the working file", expected, types())
    }

    @Test
    fun errorModeBuffersEventsAndDoesNotHarvestThem() {
        assertEquals(
            Constants.SessionReplay.INGEST_STATUS_ACCEPTED,
            SessionReplay.recordSessionReplayEvents(batch(meta to 3_000L, full to 3_000L)),
        )
        awaitTypes(listOf(meta, full))

        singleton().onHarvest()

        // a harvest would have read the file and cleared it
        assertEquals(listOf(meta, full), types())
    }

    @Test
    fun theWindowIsCutAtTheLastMetaBeforeTheCutoff() {
        SessionReplay.recordSessionReplayEvents(
            batch(
                meta to 40_000L, full to 40_000L, inc to 30_000L, // older snapshot and its diffs
                meta to 22_000L, full to 22_000L, inc to 10_000L, // the last Meta before the 15 s cutoff
                inc to 1_000L,
            ),
        )
        awaitTypes(listOf(meta, full, inc, meta, full, inc, inc))

        SessionReplayFileManager.pruneEventsOlderThan(15_000L, true) { true }

        awaitTypes(listOf(meta, full, inc, inc))
    }

    @Test
    fun theAgeOnlyPruneStillCutsAtTheExactAge() {
        SessionReplay.recordSessionReplayEvents(
            batch(meta to 22_000L, full to 22_000L, inc to 10_000L, inc to 1_000L),
        )
        awaitTypes(listOf(meta, full, inc, inc))

        SessionReplayFileManager.pruneEventsOlderThan(15_000L)

        awaitTypes(listOf(inc, inc))
    }

    @Test
    fun anErrorKeepsTheWindowForTheNextHarvestAndKeepsAccepting() {
        SessionReplay.recordSessionReplayEvents(batch(meta to 10_000L, full to 10_000L, inc to 2_000L))
        awaitTypes(listOf(meta, full, inc))

        assertTrue(SessionReplay.switchModeOnError())

        assertEquals(SessionReplayMode.FULL, SessionReplay.getCurrentMode())
        assertEquals(
            Constants.SessionReplay.INGEST_STATUS_ACCEPTED,
            SessionReplay.recordSessionReplayEvents(batch(inc to 0L)),
        )
        // nothing was flushed or pruned on the switch: the window and the later event are both there, in order
        awaitTypes(listOf(meta, full, inc, inc))
    }

    @Test
    fun aTickThatRunsAfterTheSwitchDoesNotPruneTheBuffer() {
        SessionReplay.recordSessionReplayEvents(batch(meta to 40_000L, full to 40_000L, inc to 1_000L))
        awaitTypes(listOf(meta, full, inc))
        assertTrue(SessionReplay.switchModeOnError())

        tick()
        Thread.sleep(300) // a prune, had one been queued, finishes in a few ms

        assertEquals(listOf(meta, full, inc), types())
    }

    @Test
    fun aPruneWhoseWindowHasEndedLeavesTheBufferAlone() {
        SessionReplay.recordSessionReplayEvents(batch(meta to 40_000L, full to 40_000L, inc to 1_000L))
        awaitTypes(listOf(meta, full, inc))
        val asked = CountDownLatch(1)

        SessionReplayFileManager.pruneEventsOlderThan(15_000L, true) {
            asked.countDown()
            false
        }

        // the guard runs before the task touches the file, so once it has been asked the outcome is final
        assertTrue(asked.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(meta, full, inc), types())
    }

    @Test
    fun theWindowTimerRunsInErrorModeEvenWhileNativeCaptureIsSuppressed() {
        assertNotNull(slidingWindowTask())
    }

    @Test
    fun theTimerStopsWhenTheErrorSwitchesToFull() {
        assertTrue(SessionReplay.switchModeOnError())

        assertNull(slidingWindowTask())
    }

    @Test
    fun theTimerStopsWhenTheSessionIsDeinitialized() {
        assertNotNull(slidingWindowTask())

        SessionReplay.deInitialize()

        assertNull(slidingWindowTask())
    }

    @Test
    fun aFullSessionDoesNotInheritThePreviousSessionsTimer() {
        assertNotNull(slidingWindowTask())

        SessionReplay.startRecording(SessionReplayMode.FULL)

        assertNull(slidingWindowTask())
    }
}
