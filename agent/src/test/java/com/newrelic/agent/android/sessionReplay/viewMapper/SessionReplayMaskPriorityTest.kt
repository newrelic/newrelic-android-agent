/*
 * Copyright (c) 2026. New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay.viewMapper

import android.content.Context
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.newrelic.agent.android.AgentConfiguration
import com.newrelic.agent.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * NR-650497 rule 3: a view with both a mask and an unmask override is always masked,
 * whichever way the masking mode points.
 */
@RunWith(RobolectricTestRunner::class)
class SessionReplayMaskPriorityTest {

    private lateinit var context: Context
    private lateinit var agentConfig: AgentConfiguration

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        agentConfig = AgentConfiguration()
        agentConfig.sessionReplayConfiguration.setMode("custom")
        agentConfig.sessionReplayConfiguration.processCustomMaskingRules()
    }

    private fun label(tv: TextView, modeMasksText: Boolean): String {
        agentConfig.sessionReplayConfiguration.setMaskApplicationText(modeMasksText)
        return SessionReplayTextViewThingy(ViewDetails(tv), tv, agentConfig).labelText
    }

    private fun textView(
        own: String? = null,
        applied: String? = null,
        inherited: String? = null,
    ): TextView = TextView(context).apply {
        text = "secret"
        layout(0, 0, 100, 50)
        if (own != null) tag = own
        if (applied != null) setTag(R.id.newrelic_privacy, applied)
        if (inherited != null) setTag(R.id.newrelic_privacy_inherited, inherited)
    }

    private fun isImageMasked(iv: ImageView, modeMasksImages: Boolean): Boolean {
        agentConfig.sessionReplayConfiguration.setMaskAllImages(modeMasksImages)
        val thingy = SessionReplayImageViewThingy(ViewDetails(iv), iv, agentConfig)
        val f = SessionReplayImageViewThingy::class.java.getDeclaredField("isMasked")
        f.isAccessible = true
        return f.getBoolean(thingy)
    }

    private fun imageView(
        own: String? = null,
        applied: String? = null,
        inherited: String? = null,
    ): ImageView = ImageView(context).apply {
        layout(0, 0, 10, 10)
        if (own != null) tag = own
        if (applied != null) setTag(R.id.newrelic_privacy, applied)
        if (inherited != null) setTag(R.id.newrelic_privacy_inherited, inherited)
    }

    // ---------------- text ----------------

    @Test
    fun text_modeMasks_loneUnmask_stillReveals() {
        assertEquals("secret", label(textView(own = "nr-unmask"), modeMasksText = true))
    }

    @Test
    fun text_modeMasks_unmaskPlusCustomerMask_isMasked() {
        assertEquals("******", label(textView(own = "nr-unmask", applied = "nr-mask"), true))
    }

    @Test
    fun text_modeMasks_unmaskPlusInheritedMask_isMasked() {
        assertEquals("******", label(textView(own = "nr-unmask", inherited = "nr-mask"), true))
    }

    @Test
    fun text_modeMasks_unmaskPlusMaskedClassRule_isMasked() {
        agentConfig.sessionReplayLocalConfiguration.addMaskViewClass(TextView::class.java.name)
        assertEquals("******", label(textView(own = "nr-unmask"), true))
    }

    @Test
    fun text_modeMasks_unmaskPlusMaskedTagRule_isMasked() {
        agentConfig.sessionReplayLocalConfiguration.addMaskViewTag("secret-tag")
        agentConfig.sessionReplayLocalConfiguration.addUnmaskViewTag("secret-tag")
        assertEquals("******", label(textView(own = "secret-tag"), true))
    }

    @Test
    fun text_modeOff_maskOverride_isMasked() {
        assertEquals("******", label(textView(own = "nr-mask"), modeMasksText = false))
    }

    @Test
    fun text_modeOff_unmaskPlusCustomerMask_isMasked() {
        assertEquals("******", label(textView(own = "nr-unmask", applied = "nr-mask"), false))
    }

    @Test
    fun text_modeOff_unmaskPlusMaskedClassRule_isMasked() {
        agentConfig.sessionReplayLocalConfiguration.addMaskViewClass(TextView::class.java.name)
        assertEquals("******", label(textView(own = "nr-unmask"), false))
    }

    @Test
    fun text_modeOff_noOverrides_isVisible() {
        assertEquals("secret", label(textView(), modeMasksText = false))
    }

    @Test
    fun text_modeMasks_noOverrides_isMasked() {
        assertEquals("******", label(textView(), modeMasksText = true))
    }

    @Test
    fun text_inheritedMask_appliesDespiteNonPrivacyOwnTag() {
        assertEquals("******", label(textView(own = "container", inherited = "nr-mask"), false))
    }

    @Test
    fun text_modeMasks_inheritedUnmaskAlone_reveals() {
        assertEquals("secret", label(textView(inherited = "nr-unmask"), true))
    }

    // ---------------- image ----------------

    @Test
    fun image_modeMasks_loneUnmask_stillReveals() {
        assertFalse(isImageMasked(imageView(own = "nr-unmask"), true))
    }

    @Test
    fun image_modeMasks_unmaskPlusCustomerMask_isMasked() {
        assertTrue(isImageMasked(imageView(own = "nr-unmask", applied = "nr-mask"), true))
    }

    @Test
    fun image_modeMasks_unmaskPlusInheritedMask_isMasked() {
        assertTrue(isImageMasked(imageView(own = "nr-unmask", inherited = "nr-mask"), true))
    }

    @Test
    fun image_modeMasks_unmaskPlusMaskedClassRule_isMasked() {
        agentConfig.sessionReplayLocalConfiguration.addMaskViewClass(ImageView::class.java.name)
        assertTrue(isImageMasked(imageView(own = "nr-unmask"), true))
    }

    @Test
    fun image_modeOff_maskOverride_isMasked() {
        assertTrue(isImageMasked(imageView(own = "nr-mask"), false))
    }

    @Test
    fun image_modeOff_unmaskPlusCustomerMask_isMasked() {
        assertTrue(isImageMasked(imageView(own = "nr-unmask", applied = "nr-mask"), false))
    }

    @Test
    fun image_modeOff_noOverrides_isVisible() {
        assertFalse(isImageMasked(imageView(), false))
    }
}
