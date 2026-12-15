/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import com.newrelic.agent.android.AgentConfiguration
import com.newrelic.agent.android.ApplicationFramework
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SessionReplayHasMetaTest {

    private lateinit var application: Application

    @Before
    fun setUp() {
        SessionReplayConfigListenerTestSupport.reset()
        application = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        // SessionReplay keeps its AgentConfiguration in a static, so leave a native one behind
        start(AgentConfiguration())
        SessionReplay.deInitialize()
        SessionReplayConfigListenerTestSupport.reset()
    }

    private fun start(configuration: AgentConfiguration) {
        configuration.sessionReplayConfiguration.isEnabled = true
        SessionReplay.initialize(application, Handler(Looper.getMainLooper()), configuration, SessionReplayMode.OFF)
    }

    private fun events(vararg json: String): JsonArray =
        JsonParser.parseString(json.joinToString(prefix = "[", postfix = "]", separator = ",")).asJsonArray

    private fun flutter() = AgentConfiguration().apply { applicationFramework = ApplicationFramework.Flutter }

    @Test
    fun aFlutterUploadWithoutAMetaReportsFalse() {
        start(flutter())

        assertFalse(SessionReplay.hasMeta(events("""{"type":3}""", """{"type":3}""")))
    }

    @Test
    fun aFlutterUploadWithAMetaReportsTrue() {
        start(flutter())

        assertTrue(SessionReplay.hasMeta(events("""{"type":4}""", """{"type":2}""", """{"type":3}""")))
    }

    @Test
    fun aNativeUploadAlwaysReportsTrue() {
        start(AgentConfiguration())

        assertTrue(SessionReplay.hasMeta(events("""{"type":3}""")))
        assertTrue(SessionReplay.hasMeta(events()))
    }
}
