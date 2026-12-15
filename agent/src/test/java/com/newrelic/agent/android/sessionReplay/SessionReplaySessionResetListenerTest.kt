/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

import android.os.Looper
import com.newrelic.agent.android.AgentConfiguration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class SessionReplaySessionResetListenerTest {

    private val resets = mutableListOf<Pair<String, Map<String, Any>>>()
    private val listener = SessionResetListener { sessionId, configuration -> resets.add(sessionId to configuration) }

    @Before
    fun setUp() {
        SessionReplayConfigListenerTestSupport.reset()
    }

    @After
    fun tearDown() {
        SessionReplayConfigListenerTestSupport.reset()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun currentSessionId(): String = AgentConfiguration.getInstance().sessionID

    private fun publish() {
        SessionReplay.notifyConfigListeners(SessionReplayConfiguration().apply { setEnabled(true) })
        idle()
    }

    @Test
    fun aRegisteredListenerHearsTheFirstPublishWithTheCurrentSessionId() {
        SessionReplay.addSessionResetListener(listener)

        publish()

        assertEquals(1, resets.size)
        assertEquals(currentSessionId(), resets[0].first)
        assertEquals(true, resets[0].second["enabled"])
    }

    @Test
    fun aSecondPublishInTheSameSessionDoesNotAnnounceAgain() {
        SessionReplay.addSessionResetListener(listener)

        publish()
        publish()

        assertEquals(1, resets.size)
    }

    @Test
    fun aNewSessionIdAnnouncesAgain() {
        SessionReplay.addSessionResetListener(listener)
        publish()
        val first = currentSessionId()

        AgentConfiguration.getInstance().provideSessionId()
        publish()

        assertEquals(2, resets.size)
        assertEquals(first, resets[0].first)
        assertNotEquals(first, resets[1].first)
        assertEquals(currentSessionId(), resets[1].first)
    }

    @Test
    fun aRemovedListenerIsNotCalled() {
        SessionReplay.addSessionResetListener(listener)
        SessionReplay.removeSessionResetListener(listener)

        publish()

        assertTrue(resets.isEmpty())
    }

    @Test
    fun addingTheSameListenerTwiceCallsItOnce() {
        SessionReplay.addSessionResetListener(listener)
        SessionReplay.addSessionResetListener(listener)

        publish()

        assertEquals(1, resets.size)
    }

    @Test
    fun nullListenersAreIgnored() {
        SessionReplay.addSessionResetListener(null)
        SessionReplay.removeSessionResetListener(null)
        SessionReplay.addSessionResetListener(listener)

        publish()

        assertEquals(1, resets.size)
    }

    @Test
    fun aListenerThatRegistersAfterTheAnnouncementIsNotReplayed() {
        publish()

        SessionReplay.addSessionResetListener(listener)
        idle()

        assertTrue(resets.isEmpty())
    }
}
