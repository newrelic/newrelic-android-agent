/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.newrelic.agent.android.sessionReplay.models.RRWebEvent

/**
 * Chooses which events an error-mode sliding window keeps when the capture source is not the
 * agent. An external source (Flutter) emits a Meta and FullSnapshot on its own clock, not on the
 * agent's tick, so cutting by age alone can start the window on incrementals that have nothing to
 * apply to. This keeps the window renderable.
 */
internal object SessionReplayWindow {

    /**
     * The tail of [events] that a player can render and that covers at least everything from
     * [cutoffMs] on. It starts at the last Meta at or before the first event that is not older
     * than the cutoff, so it can reach back past the cutoff but never starts mid-snapshot.
     *
     * - An event with no timestamp counts as recent, as the age prune treats it.
     * - If every event is older than the cutoff, the window starts at the last Meta.
     * - If no Meta is at or before the cutoff, the window starts at the first Meta after it; the
     *   events before that have no base to apply to.
     * - If the events hold no Meta at all, they are all kept: nothing here can be made renderable,
     *   and dropping them would only lose data.
     *
     * Returns [events] itself when nothing is dropped.
     */
    @JvmStatic
    fun keepFromLastMeta(events: JsonArray, cutoffMs: Long): JsonArray {
        val firstRecent = firstRecentIndex(events, cutoffMs)

        var start = -1
        var firstMeta = -1
        for (i in 0 until events.size()) {
            if (!isMeta(events[i])) continue
            if (firstMeta < 0) firstMeta = i
            if (i <= firstRecent) start = i
        }
        if (start < 0) start = firstMeta
        if (start <= 0) return events

        val kept = JsonArray()
        for (i in start until events.size()) kept.add(events[i])
        return kept
    }

    /** Index of the first event whose timestamp is at or after [cutoffMs], or the size if none is. */
    private fun firstRecentIndex(events: JsonArray, cutoffMs: Long): Int {
        for (i in 0 until events.size()) {
            val timestamp = timestampOf(events[i]) ?: return i
            if (timestamp >= cutoffMs) return i
        }
        return events.size()
    }

    private fun timestampOf(event: JsonElement): Long? {
        if (!event.isJsonObject) return null
        val value = event.asJsonObject.get("timestamp") ?: return null
        return if (value.isJsonPrimitive && value.asJsonPrimitive.isNumber) value.asLong else null
    }

    private fun isMeta(event: JsonElement): Boolean {
        if (!event.isJsonObject) return false
        val type = event.asJsonObject.get("type") ?: return false
        return type.isJsonPrimitive && type.asJsonPrimitive.isNumber && type.asInt == RRWebEvent.RRWE_EVENT_META
    }
}
