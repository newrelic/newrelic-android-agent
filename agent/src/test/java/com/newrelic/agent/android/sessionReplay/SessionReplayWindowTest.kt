/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SessionReplayWindowTest {

    private val meta = 4
    private val full = 2
    private val inc = 3

    private fun events(vararg typeAndTimestamp: Pair<Int, Long?>): JsonArray {
        val array = JsonArray()
        for ((type, timestamp) in typeAndTimestamp) {
            val json = if (timestamp == null) """{"type":$type}""" else """{"type":$type,"timestamp":$timestamp}"""
            array.add(JsonParser.parseString(json))
        }
        return array
    }

    /** The kept events as "type@timestamp", so a failure reads as the window it produced. */
    private fun describe(kept: JsonArray): List<String> = (0 until kept.size()).map {
        val event = kept[it].asJsonObject
        "${event["type"].asInt}@${event["timestamp"]?.asLong}"
    }

    @Test
    fun startsAtTheLastMetaBeforeTheCutoffAndKeepsEverythingAfterIt() {
        val window = events(
            meta to 100L, full to 100L, inc to 130L, // an older snapshot and its diffs
            meta to 160L, full to 160L, inc to 170L, // the last Meta before the cutoff
            inc to 190L, inc to 200L,
        )

        val kept = SessionReplayWindow.keepFromLastMeta(window, cutoffMs = 180L)

        assertEquals(listOf("4@160", "2@160", "3@170", "3@190", "3@200"), describe(kept))
    }

    @Test
    fun aMetaThatIsTheFirstRecentEventIsTheStart() {
        val window = events(
            meta to 100L, full to 100L, inc to 120L,
            meta to 180L, full to 180L, inc to 190L,
        )

        val kept = SessionReplayWindow.keepFromLastMeta(window, cutoffMs = 180L)

        assertEquals(listOf("4@180", "2@180", "3@190"), describe(kept))
    }

    @Test
    fun aMetaAfterTheFirstRecentEventDoesNotMoveTheStart() {
        // the window opens at the Meta before the cutoff, not at one that came later
        val window = events(
            meta to 100L, full to 100L, inc to 185L,
            meta to 195L, full to 195L,
        )

        val kept = SessionReplayWindow.keepFromLastMeta(window, cutoffMs = 180L)

        assertEquals(listOf("4@100", "2@100", "3@185", "4@195", "2@195"), describe(kept))
    }

    @Test
    fun withNoMetaBeforeTheCutoffTheWindowStartsAtTheFirstMetaAfterIt() {
        val window = events(
            inc to 100L, inc to 190L,
            meta to 195L, full to 195L, inc to 199L,
        )

        val kept = SessionReplayWindow.keepFromLastMeta(window, cutoffMs = 180L)

        assertEquals(listOf("4@195", "2@195", "3@199"), describe(kept))
    }

    @Test
    fun whenEveryEventIsOlderThanTheCutoffTheWindowStartsAtTheLastMeta() {
        val window = events(
            meta to 10L, full to 10L, inc to 20L,
            meta to 30L, full to 30L, inc to 40L,
        )

        val kept = SessionReplayWindow.keepFromLastMeta(window, cutoffMs = 180L)

        assertEquals(listOf("4@30", "2@30", "3@40"), describe(kept))
    }

    @Test
    fun whenNothingIsOlderThanTheCutoffNothingIsDropped() {
        val window = events(meta to 200L, full to 200L, inc to 210L)

        assertSame(window, SessionReplayWindow.keepFromLastMeta(window, cutoffMs = 180L))
    }

    @Test
    fun withNoMetaAtAllEverythingIsKept() {
        val window = events(inc to 10L, inc to 20L, inc to 200L)

        assertSame(window, SessionReplayWindow.keepFromLastMeta(window, cutoffMs = 180L))
    }

    @Test
    fun anEventWithoutATimestampCountsAsRecent() {
        // the age prune keeps such an event, so it must end the "older than the cutoff" prefix here too
        val window = events(
            meta to 100L, full to 100L, inc to null,
            meta to 150L, full to 150L,
        )

        val kept = SessionReplayWindow.keepFromLastMeta(window, cutoffMs = 180L)

        assertEquals(listOf("4@100", "2@100", "3@null", "4@150", "2@150"), describe(kept))
    }

    @Test
    fun anEmptyWindowStaysEmpty() {
        val window = JsonArray()

        assertSame(window, SessionReplayWindow.keepFromLastMeta(window, cutoffMs = 180L))
    }
}
