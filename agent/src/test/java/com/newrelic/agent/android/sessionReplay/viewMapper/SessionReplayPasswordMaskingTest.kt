/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay.viewMapper

import android.content.Context
import android.text.InputType
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import com.newrelic.agent.android.AgentConfiguration
import com.newrelic.agent.android.R
import com.newrelic.agent.android.sessionReplay.SessionReplayConfiguration
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * NR-650487: a password field must be masked no matter which unmask override matches it.
 *
 * Unmask overrides are only evaluated in the "custom" masking strategy, so every test here
 * runs in custom mode. Each unmask source named in the ticket gets its own test: the `nr-unmask`
 * tag (view tag and privacy tag), a local tag rule, a local class rule, and the server-side
 * tag and class rules.
 */
@RunWith(RobolectricTestRunner::class)
class SessionReplayPasswordMaskingTest {

    private lateinit var context: Context
    private lateinit var agentConfiguration: AgentConfiguration

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        agentConfiguration = AgentConfiguration()
        agentConfiguration.sessionReplayConfiguration.apply {
            setMode("custom")
            setMaskUserInputText(true)
            setMaskApplicationText(true)
        }
    }

    private fun passwordField(
        text: String = SECRET,
        inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    ): EditText = EditText(context).apply {
        setInputType(inputType)
        setText(text)
        layout(0, 0, 100, 50)
    }

    private fun plainField(text: String = "hello"): EditText = EditText(context).apply {
        setInputType(InputType.TYPE_CLASS_TEXT)
        setText(text)
        layout(0, 0, 100, 50)
    }

    private fun labelOf(view: EditText): String =
        SessionReplayTextViewThingy(ViewDetails(view), view, agentConfiguration).labelText

    private fun editTextLabelOf(view: EditText): String =
        SessionReplayEditTextThingy(ViewDetails(view), view, agentConfiguration).labelText

    private fun serverUnmaskRule(identifier: String, name: String) {
        val rule = SessionReplayConfiguration.CustomMaskingRule().apply {
            setIdentifier(identifier)
            setOperator("equals")
            setType("unmask")
            setName(listOf(name))
        }
        agentConfiguration.sessionReplayConfiguration.apply {
            setCustomMaskingRules(listOf(rule))
            processCustomMaskingRules()
        }
    }

    // ==================== password + each unmask source ====================

    @Test
    fun passwordField_withNrUnmaskViewTag_isMasked() {
        val field = passwordField().apply { tag = "nr-unmask" }

        assertEquals(MASKED_SECRET, labelOf(field))
    }

    @Test
    fun passwordField_withNrUnmaskPrivacyTag_isMasked() {
        val field = passwordField().apply { setTag(R.id.newrelic_privacy, "nr-unmask") }

        assertEquals(MASKED_SECRET, labelOf(field))
    }

    @Test
    fun passwordField_withLocalUnmaskTagRule_isMasked() {
        agentConfiguration.sessionReplayLocalConfiguration.addUnmaskViewTag("reveal-me")
        val field = passwordField().apply { tag = "reveal-me" }

        assertEquals(MASKED_SECRET, labelOf(field))
    }

    @Test
    fun passwordField_withLocalUnmaskClassRule_isMasked() {
        agentConfiguration.sessionReplayLocalConfiguration.addUnmaskViewClass("android.widget.EditText")

        assertEquals(MASKED_SECRET, labelOf(passwordField()))
    }

    @Test
    fun passwordField_withServerUnmaskTagRule_isMasked() {
        serverUnmaskRule("tag", "reveal-me")
        val field = passwordField().apply { tag = "reveal-me" }

        assertEquals(MASKED_SECRET, labelOf(field))
    }

    @Test
    fun passwordField_withServerUnmaskClassRule_isMasked() {
        serverUnmaskRule("class", "android.widget.EditText")

        assertEquals(MASKED_SECRET, labelOf(passwordField()))
    }

    // ==================== password variations and settings ====================

    @Test
    fun passwordField_everyPasswordInputType_isMaskedDespiteUnmaskTag() {
        val passwordInputTypes = mapOf(
            "text password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            "visible password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
            "web password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),
            "number password" to (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        )

        passwordInputTypes.forEach { (name, inputType) ->
            val field = passwordField(text = "123456", inputType = inputType).apply { tag = "nr-unmask" }

            assertEquals("$name must be masked", "******", labelOf(field))
        }
    }

    @Test
    fun passwordField_withMaskUserInputTextOff_andUnmaskTag_isMasked() {
        agentConfiguration.sessionReplayConfiguration.setMaskUserInputText(false)
        val field = passwordField().apply { tag = "nr-unmask" }

        assertEquals(MASKED_SECRET, labelOf(field))
    }

    @Test
    fun passwordField_viaEditTextThingy_withNrUnmaskTag_isMasked() {
        val field = passwordField().apply { tag = "nr-unmask" }

        assertEquals(MASKED_SECRET, editTextLabelOf(field))
    }

    // ==================== non-password fields keep their unmask behaviour ====================

    @Test
    fun plainEditText_withNrUnmaskTag_staysUnmasked() {
        val field = plainField().apply { tag = "nr-unmask" }

        assertEquals("hello", labelOf(field))
    }

    @Test
    fun plainEditText_withLocalUnmaskClassRule_staysUnmasked() {
        agentConfiguration.sessionReplayLocalConfiguration.addUnmaskViewClass("android.widget.EditText")

        assertEquals("hello", labelOf(plainField()))
    }

    @Test
    fun plainEditText_withoutUnmaskOverride_isMasked() {
        assertEquals("*****", labelOf(plainField()))
    }

    // ==================== only real password input types are treated as passwords ====================
    // TYPE_TEXT_VARIATION_URI and TYPE_DATETIME_VARIATION_DATE share the 0x10 variation bits with
    // TYPE_NUMBER_VARIATION_PASSWORD, so the input class has to be checked as well.

    @Test
    fun urlField_withNrUnmaskTag_staysUnmasked() {
        val field = plainField("https://example.com").apply {
            setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            tag = "nr-unmask"
        }

        assertEquals("https://example.com", labelOf(field))
    }

    @Test
    fun dateField_withNrUnmaskTag_staysUnmasked() {
        val field = plainField("2026-12-11").apply {
            setInputType(InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE)
            tag = "nr-unmask"
        }

        assertEquals("2026-12-11", labelOf(field))
    }

    @Test
    fun urlField_withMaskUserInputTextOff_followsConfiguration() {
        agentConfiguration.sessionReplayConfiguration.setMaskUserInputText(false)
        val field = plainField("https://example.com").apply {
            setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        }

        assertEquals("https://example.com", labelOf(field))
    }

    private companion object {
        const val SECRET = "hunter2!"
        const val MASKED_SECRET = "********"
    }
}
