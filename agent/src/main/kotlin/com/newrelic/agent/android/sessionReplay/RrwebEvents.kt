/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

import com.google.gson.JsonArray
import com.google.gson.JsonElement

/**
 * What the agent needs to know about an rrweb event without decoding it. One place defines a
 * Meta, so the ingest gate, the harvest and the orphan recoverer agree.
 */
internal object RrwebEvents {

    /** rrweb's `EventType.Meta`: the viewport and url a player needs before it can draw a snapshot. */
    const val TYPE_META = 4

    /** True for a JSON object whose numeric `type` is [TYPE_META]. Anything else reads as not a Meta. */
    @JvmStatic
    fun isMeta(event: JsonElement?): Boolean {
        if (event == null || !event.isJsonObject) return false
        val type = event.asJsonObject.get("type") ?: return false
        return type.isJsonPrimitive && type.asJsonPrimitive.isNumber && type.asInt == TYPE_META
    }

    /** True if any event in [events] is a Meta. */
    @JvmStatic
    fun containsMeta(events: JsonArray?): Boolean {
        if (events == null) return false
        for (event in events) {
            if (isMeta(event)) return true
        }
        return false
    }
}
