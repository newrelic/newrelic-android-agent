/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The hand-off that lets a rotation carry a visit across a recreated Activity or Fragment. A
 * configuration change destroys the instance and builds another, which is not navigation, so the
 * dying instance leaves its visit here and the new one adopts it instead of starting another.
 *
 * Keyed by something stable across the recreation, so two instances of the same class can share a
 * key (two panes of one Fragment class). Each key therefore holds a queue, not a single entry: a
 * single entry would let the second instance overwrite the first and strand its visit.
 */
internal class ConfigChangeVisits {
    private val visits = ConcurrentHashMap<String, ConcurrentLinkedQueue<String>>()

    /** The instance is going away for a configuration change: leave its visit for the next one. */
    fun handOver(key: String, visitId: String) {
        visits.getOrPut(key) { ConcurrentLinkedQueue() }.add(visitId)
    }

    /**
     * The visit a recreated instance takes over, or null if none is waiting. Visits that ended in
     * the meantime are skipped.
     */
    fun adopt(key: String, context: MobileViewContext): String? {
        val waiting = visits[key] ?: return null
        while (true) {
            val visitId = waiting.poll() ?: return null
            if (context.isVisitOpen(visitId)) {
                return visitId
            }
        }
    }

    fun clear() {
        visits.clear()
    }
}
