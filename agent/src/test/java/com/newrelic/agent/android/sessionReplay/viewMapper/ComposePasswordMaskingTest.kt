/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay.viewMapper

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.newrelic.agent.android.AgentConfiguration
import com.newrelic.agent.android.sessionReplay.compose.ComposeViewDetails
import com.newrelic.agent.android.sessionReplay.compose.NewRelicPrivacyKey
import com.newrelic.agent.android.sessionReplay.models.RRWebElementNode
import com.newrelic.agent.android.sessionReplay.models.RRWebTextNode
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * NR-650487: Compose password fields must be masked no matter which unmask override matches
 * them, and no matter whether "mask user input text" is on.
 *
 * Compose has no `SemanticsProperties.Password` handling on the editable text path, and the
 * text path lets the `nr-unmask` privacy tag win over the password rule in custom mode.
 */
@RunWith(RobolectricTestRunner::class)
class ComposePasswordMaskingTest {

    private lateinit var agentConfiguration: AgentConfiguration

    @Before
    fun setUp() {
        agentConfiguration = AgentConfiguration()
        agentConfiguration.sessionReplayConfiguration.apply {
            setMode("custom")
            setMaskUserInputText(true)
            setMaskApplicationText(true)
        }
    }

    private fun semanticsNode(config: SemanticsConfiguration): SemanticsNode {
        val node = mockk<SemanticsNode>(relaxed = true)
        every { node.config } returns config
        return node
    }

    private fun textLayoutAction(text: String): AccessibilityAction<(MutableList<TextLayoutResult>) -> Boolean> {
        val input = mockk<TextLayoutInput>(relaxed = true)
        every { input.text } returns AnnotatedString(text)
        every { input.style } returns TextStyle(color = Color.Black, fontSize = 14.sp)
        val result = mockk<TextLayoutResult>(relaxed = true)
        every { result.layoutInput } returns input
        every { result.lineCount } returns 1
        return AccessibilityAction(null) { results -> results.add(result); true }
    }

    private fun textConfig(text: String, password: Boolean, privacyTag: String?) =
        SemanticsConfiguration().apply {
            set(SemanticsActions.GetTextLayoutResult, textLayoutAction(text))
            if (password) set(SemanticsProperties.Password, Unit)
            privacyTag?.let { set(NewRelicPrivacyKey, it) }
        }

    private fun editConfig(text: String, password: Boolean, privacyTag: String?) =
        SemanticsConfiguration().apply {
            set(SemanticsProperties.EditableText, AnnotatedString(text))
            if (password) set(SemanticsProperties.Password, Unit)
            privacyTag?.let { set(NewRelicPrivacyKey, it) }
        }

    private fun renderedText(node: RRWebElementNode): String =
        (node.childNodes.first() as RRWebTextNode).textContent

    private fun textThingyOutput(config: SemanticsConfiguration): String {
        val node = semanticsNode(config)
        val thingy = ComposeTextViewThingy(mockk<ComposeViewDetails>(relaxed = true), node, agentConfiguration)
        return renderedText(thingy.generateRRWebNode())
    }

    private fun editThingyOutput(config: SemanticsConfiguration): String {
        val node = semanticsNode(config)
        val thingy = ComposeEditTextThingy(mockk<ComposeViewDetails>(relaxed = true), node, agentConfiguration)
        return renderedText(thingy.generateRRWebNode())
    }

    // ==================== Compose text path ====================

    @Test
    fun composeText_password_withNrUnmaskTag_isMasked() {
        val output = textThingyOutput(textConfig(SECRET, password = true, privacyTag = "nr-unmask"))

        assertEquals(MASKED_SECRET, output)
    }

    @Test
    fun composeText_nonPassword_withNrUnmaskTag_staysUnmasked() {
        val output = textThingyOutput(textConfig("hello", password = false, privacyTag = "nr-unmask"))

        assertEquals("hello", output)
    }

    // ==================== Compose editable text path ====================

    @Test
    fun composeEditText_password_withNrUnmaskTag_isMasked() {
        val output = editThingyOutput(editConfig(SECRET, password = true, privacyTag = "nr-unmask"))

        assertEquals(MASKED_SECRET, output)
    }

    @Test
    fun composeEditText_password_withMaskUserInputTextOff_isMasked() {
        agentConfiguration.sessionReplayConfiguration.setMaskUserInputText(false)

        val output = editThingyOutput(editConfig(SECRET, password = true, privacyTag = null))

        assertEquals(MASKED_SECRET, output)
    }

    @Test
    fun composeEditText_password_inDefaultMode_isMasked() {
        agentConfiguration.sessionReplayConfiguration.setMode("default")
        agentConfiguration.sessionReplayConfiguration.setMaskUserInputText(false)

        val output = editThingyOutput(editConfig(SECRET, password = true, privacyTag = null))

        assertEquals(MASKED_SECRET, output)
    }

    @Test
    fun composeEditText_nonPassword_withNrUnmaskTag_staysUnmasked() {
        val output = editThingyOutput(editConfig("hello", password = false, privacyTag = "nr-unmask"))

        assertEquals("hello", output)
    }

    @Test
    fun composeEditText_nonPassword_withoutOverride_isMasked() {
        val output = editThingyOutput(editConfig("hello", password = false, privacyTag = null))

        assertEquals("*****", output)
    }

    private companion object {
        const val SECRET = "hunter2!"
        const val MASKED_SECRET = "********"
    }
}
