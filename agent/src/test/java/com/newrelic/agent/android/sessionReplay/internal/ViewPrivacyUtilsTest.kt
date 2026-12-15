/*
 * Copyright (c) 2026. New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay.internal

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import android.widget.FrameLayout
import com.newrelic.agent.android.R
import com.newrelic.agent.android.sessionReplay.SessionReplayConfiguration
import com.newrelic.agent.android.sessionReplay.SessionReplayLocalConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ViewPrivacyUtilsTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun view(
        own: Any? = null,
        applied: String? = null,
        inherited: String? = null,
    ): View = View(context).apply {
        if (own != null) tag = own
        if (applied != null) setTag(R.id.newrelic_privacy, applied)
        if (inherited != null) setTag(R.id.newrelic_privacy_inherited, inherited)
    }

    // ---- shouldMask truth table: masked iff hasMask || (modeMasks && !hasUnmask) ----

    @Test
    fun shouldMask_truthTable() {
        // (modeMasks, hasMask, hasUnmask) -> expected
        val rows = listOf(
            Triple(false, false, false) to false,
            Triple(false, false, true) to false,
            Triple(false, true, false) to true,
            Triple(false, true, true) to true, // rule 3, mode off
            Triple(true, false, false) to true,
            Triple(true, false, true) to false, // a lone unmask still reveals
            Triple(true, true, false) to true,
            Triple(true, true, true) to true, // rule 3, mode on (the NR-650497 bug)
        )
        for ((input, expected) in rows) {
            assertEquals(
                "shouldMask$input",
                expected,
                ViewPrivacyUtils.shouldMask(input.first, input.second, input.third),
            )
        }
    }

    // ---- getEffectivePrivacyTag: block > mask > unmask across own / applied / inherited ----

    @Test
    fun effectiveTag_noTags_isEmpty() {
        assertEquals("", ViewPrivacyUtils.getEffectivePrivacyTag(view()))
    }

    @Test
    fun effectiveTag_nonPrivacyOwnTag_isReturnedAsIs() {
        assertEquals("container", ViewPrivacyUtils.getEffectivePrivacyTag(view(own = "container")))
    }

    @Test
    fun effectiveTag_nonPrivacyOwnTag_doesNotShadowInheritedMask() {
        val v = view(own = "container", inherited = "nr-mask")
        assertEquals("nr-mask", ViewPrivacyUtils.getEffectivePrivacyTag(v))
        assertTrue(ViewPrivacyUtils.isMasked(v))
    }

    @Test
    fun effectiveTag_ownUnmaskPlusInheritedMask_isMask() {
        val v = view(own = "nr-unmask", inherited = "nr-mask")
        assertEquals("nr-mask", ViewPrivacyUtils.getEffectivePrivacyTag(v))
        assertFalse(ViewPrivacyUtils.isUnmasked(v))
    }

    @Test
    fun effectiveTag_ownUnmaskPlusCustomerAppliedMask_isMask() {
        val v = view(own = "nr-unmask", applied = "nr-mask")
        assertEquals("nr-mask", ViewPrivacyUtils.getEffectivePrivacyTag(v))
    }

    @Test
    fun effectiveTag_inheritedUnmaskAlone_isUnmask() {
        assertTrue(ViewPrivacyUtils.isUnmasked(view(inherited = "nr-unmask")))
    }

    @Test
    fun effectiveTag_blockBeatsMask() {
        val v = view(own = "nr-mask", applied = "nr-block")
        assertEquals("nr-block", ViewPrivacyUtils.getEffectivePrivacyTag(v))
        assertTrue(ViewPrivacyUtils.isBlocked(v))
    }

    // ---- cascadeTag: what a view hands to its children ----

    @Test
    fun cascade_nothing_isNull() {
        assertNull(ViewPrivacyUtils.cascadeTag(view(), null))
    }

    @Test
    fun cascade_inheritedMaskPasses_throughViewWithNonPrivacyTag() {
        assertEquals("nr-mask", ViewPrivacyUtils.cascadeTag(view(own = "container"), "nr-mask"))
    }

    @Test
    fun cascade_inheritedMaskBeatsOwnUnmask() {
        assertEquals("nr-mask", ViewPrivacyUtils.cascadeTag(view(own = "nr-unmask"), "nr-mask"))
    }

    @Test
    fun cascade_ownMaskBeatsInheritedUnmask() {
        assertEquals("nr-mask", ViewPrivacyUtils.cascadeTag(view(own = "nr-mask"), "nr-unmask"))
    }

    @Test
    fun cascade_ownUnmaskAndInheritedUnmask_areUnmask() {
        assertEquals("nr-unmask", ViewPrivacyUtils.cascadeTag(view(own = "nr-unmask"), null))
        assertEquals("nr-unmask", ViewPrivacyUtils.cascadeTag(view(), "nr-unmask"))
    }

    @Test
    fun cascade_customerAppliedTag_countsAsOwn() {
        assertEquals("nr-mask", ViewPrivacyUtils.cascadeTag(view(applied = "nr-mask"), null))
    }

    @Test
    fun cascade_inheritedSlotIsNotOwn() {
        // A stale inherited tag on the view must not feed back into what it hands down.
        assertNull(ViewPrivacyUtils.cascadeTag(view(inherited = "nr-mask"), null))
    }

    // ---- setInheritedTag ----

    @Test
    fun setInheritedTag_writesAndClears_onlyTheInheritedSlot() {
        val v = view(own = "container", applied = "nr-unmask")

        ViewPrivacyUtils.setInheritedTag(v, "nr-mask")
        assertEquals("nr-mask", v.getTag(R.id.newrelic_privacy_inherited))

        ViewPrivacyUtils.setInheritedTag(v, null)
        assertNull(v.getTag(R.id.newrelic_privacy_inherited))

        // Customer tags untouched
        assertEquals("container", v.tag)
        assertEquals("nr-unmask", v.getTag(R.id.newrelic_privacy))
    }

    // ---- matchesMaskRule ----

    private fun serverConfigWithMaskRule(identifier: String, name: String) =
        SessionReplayConfiguration().apply {
            setCustomMaskingRules(listOf(
                SessionReplayConfiguration.CustomMaskingRule().apply {
                    setIdentifier(identifier)
                    setOperator("equals")
                    setType("mask")
                    setName(listOf(name))
                }
            ))
            processCustomMaskingRules()
        }

    @Test
    fun matchesMaskRule_serverTagRule() {
        val cfg = serverConfigWithMaskRule("tag", "pii")
        assertTrue(ViewPrivacyUtils.matchesMaskRule(view(own = "pii"), cfg, SessionReplayLocalConfiguration()))
        assertFalse(ViewPrivacyUtils.matchesMaskRule(view(own = "other"), cfg, SessionReplayLocalConfiguration()))
    }

    @Test
    fun matchesMaskRule_localTagRule() {
        val local = SessionReplayLocalConfiguration().apply { addMaskViewTag("pii") }
        assertTrue(ViewPrivacyUtils.matchesMaskRule(view(own = "pii"), SessionReplayConfiguration(), local))
        assertFalse(ViewPrivacyUtils.matchesMaskRule(view(own = "other"), SessionReplayConfiguration(), local))
    }

    @Test
    fun matchesMaskRule_classRule_includesSuperclasses() {
        class Card(c: Context) : FrameLayout(c)
        val local = SessionReplayLocalConfiguration().apply { addMaskViewClass(FrameLayout::class.java.name) }
        assertTrue(ViewPrivacyUtils.matchesMaskRule(Card(context), SessionReplayConfiguration(), local))
        assertFalse(ViewPrivacyUtils.matchesMaskRule(view(), SessionReplayConfiguration(), local))
    }

    @Test
    fun matchesMaskRule_serverClassRule() {
        val cfg = serverConfigWithMaskRule("class", FrameLayout::class.java.name)
        assertTrue(ViewPrivacyUtils.matchesMaskRule(FrameLayout(context), cfg, SessionReplayLocalConfiguration()))
    }

    @Test
    fun matchesMaskRule_ignoresUnmaskRulesAndUntaggedViews() {
        val local = SessionReplayLocalConfiguration().apply { addUnmaskViewTag("pii") }
        assertFalse(ViewPrivacyUtils.matchesMaskRule(view(own = "pii"), SessionReplayConfiguration(), local))
        assertFalse(ViewPrivacyUtils.matchesMaskRule(view(), SessionReplayConfiguration(), local))
    }

    @Test
    fun matchesMaskRule_toleratesNullConfigsAndUnprocessedRules() {
        assertFalse(ViewPrivacyUtils.matchesMaskRule(view(own = "pii"), null, null))
        // Server config whose rules were never processed has null tag and class sets
        assertFalse(ViewPrivacyUtils.matchesMaskRule(view(own = "pii"), SessionReplayConfiguration(), SessionReplayLocalConfiguration()))
    }
}
