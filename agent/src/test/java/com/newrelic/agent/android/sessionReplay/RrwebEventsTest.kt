/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RrwebEventsTest {

    private fun array(json: String): JsonArray = JsonParser.parseString(json).asJsonArray

    @Test
    fun aTypeFourEventIsAMeta() {
        assertTrue(RrwebEvents.isMeta(JsonParser.parseString("""{"type":4,"data":{"href":"https://x"}}""")))
    }

    @Test
    fun otherEventTypesAreNotAMeta() {
        for (type in listOf(0, 1, 2, 3, 5, 6)) {
            assertFalse("type=$type", RrwebEvents.isMeta(JsonParser.parseString("""{"type":$type}""")))
        }
    }

    @Test
    fun aMissingOrNonNumericTypeIsNotAMeta() {
        assertFalse(RrwebEvents.isMeta(JsonParser.parseString("""{"data":{}}""")))
        assertFalse(RrwebEvents.isMeta(JsonParser.parseString("""{"type":"4"}""")))
        assertFalse(RrwebEvents.isMeta(JsonParser.parseString("""{"type":null}""")))
        assertFalse(RrwebEvents.isMeta(JsonParser.parseString("""{"type":{"n":4}}""")))
    }

    @Test
    fun nonObjectsAndNullAreNotAMeta() {
        assertFalse(RrwebEvents.isMeta(null))
        assertFalse(RrwebEvents.isMeta(JsonParser.parseString("4")))
        assertFalse(RrwebEvents.isMeta(JsonParser.parseString("[4]")))
        assertFalse(RrwebEvents.isMeta(JsonParser.parseString("null")))
    }

    @Test
    fun anArrayContainsAMetaWhenAnyEventIsOne() {
        assertTrue(RrwebEvents.containsMeta(array("""[{"type":3},{"type":4},{"type":2}]""")))
        assertTrue(RrwebEvents.containsMeta(array("""[{"type":4}]""")))
    }

    @Test
    fun anArrayWithoutAMetaDoesNotContainOne() {
        assertFalse(RrwebEvents.containsMeta(array("""[{"type":3},{"type":2},5,"x",null]""")))
        assertFalse(RrwebEvents.containsMeta(array("[]")))
        assertFalse(RrwebEvents.containsMeta(null))
    }
}
