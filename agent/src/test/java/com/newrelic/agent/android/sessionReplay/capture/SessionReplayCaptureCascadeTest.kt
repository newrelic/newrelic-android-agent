/*
 * Copyright (c) 2026. New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay.capture

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.newrelic.agent.android.AgentConfiguration
import com.newrelic.agent.android.R
import com.newrelic.agent.android.sessionReplay.SessionReplayConfiguration
import com.newrelic.agent.android.sessionReplay.viewMapper.SessionReplayTextViewThingy
import com.newrelic.agent.android.sessionReplay.viewMapper.SessionReplayViewThingyInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * NR-650497 rule 4 and the cascade findings: a parent's mask reaches the whole subtree on the
 * first pass, is not reset by a descendant's own non-privacy tag, beats a child's unmask, and
 * stale inherited state is cleared.
 */
@RunWith(RobolectricTestRunner::class)
class SessionReplayCaptureCascadeTest {

    private lateinit var context: Context
    private lateinit var agentConfig: AgentConfiguration
    private lateinit var capture: SessionReplayCapture

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        agentConfig = AgentConfiguration()
        val cfg = agentConfig.sessionReplayConfiguration
        cfg.setMode("custom")
        cfg.setMaskApplicationText(false) // only the cascade can mask here
        cfg.setMaskUserInputText(false)
        cfg.processCustomMaskingRules()
        capture = SessionReplayCapture(agentConfig)
    }

    private fun box(tag: String? = null): FrameLayout = FrameLayout(context).apply {
        if (tag != null) this.tag = tag
    }

    private fun text(tag: String? = null): TextView = TextView(context).apply {
        text = "secret"
        if (tag != null) this.tag = tag
    }

    /** Lay the tree out so every view is "visible" to capture. */
    private fun layoutAll(v: View) {
        v.layout(0, 0, 100, 100)
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) layoutAll(v.getChildAt(i))
        }
    }

    private fun run(root: ViewGroup): SessionReplayViewThingyInterface {
        layoutAll(root)
        return capture.capture(root, agentConfig)
    }

    /** Follows first-child links to the deepest thingy, which is a TextView in these trees. */
    private fun deepestLabel(t: SessionReplayViewThingyInterface): String {
        var cur = t
        while (cur.subviews.isNotEmpty()) cur = cur.subviews[0]
        return (cur as SessionReplayTextViewThingy).labelText
    }

    /** root -> P -> C -> G -> H(text) */
    private class Chain(
        val root: FrameLayout,
        val p: FrameLayout,
        val c: FrameLayout,
        val g: FrameLayout,
        val h: TextView,
    )

    private fun chain(pTag: String? = null, cTag: String? = null, hTag: String? = null): Chain {
        val root = box()
        val p = box(pTag)
        val c = box(cTag)
        val g = box()
        val h = text(hTag)
        root.addView(p)
        p.addView(c)
        c.addView(g)
        g.addView(h)
        return Chain(root, p, c, g, h)
    }

    @Test
    fun maskedParent_masksWholeSubtree_onFirstPass() {
        val t = chain(pTag = "nr-mask")
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun maskedParent_isNotResetByDescendantWithOwnNonPrivacyTag() {
        val t = chain(pTag = "nr-mask", cTag = "container")
        assertEquals("******", deepestLabel(run(t.root)))
        // and stays masked on every later pass
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun maskedParent_beatsChildUnmask_whenModeMasksText() {
        agentConfig.sessionReplayConfiguration.setMaskApplicationText(true)
        val t = chain(pTag = "nr-mask", hTag = "nr-unmask")
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun maskedParent_beatsMidTreeUnmask_forDescendants() {
        agentConfig.sessionReplayConfiguration.setMaskApplicationText(true)
        val t = chain(pTag = "nr-mask", cTag = "nr-unmask")
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun unmaskedParent_doesNotUnmaskChildWithOwnMask() {
        agentConfig.sessionReplayConfiguration.setMaskApplicationText(true)
        val t = chain(pTag = "nr-unmask", hTag = "nr-mask")
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun unmaskedParent_unmasksUntaggedDescendants_whenModeMasksText() {
        agentConfig.sessionReplayConfiguration.setMaskApplicationText(true)
        val t = chain(pTag = "nr-unmask")
        assertEquals("secret", deepestLabel(run(t.root)))
    }

    @Test
    fun rootOwnMask_cascadesToChildren() {
        val t = chain()
        t.root.tag = "nr-mask"
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun noPrivacyTags_nothingIsMasked_andNoInheritedTagIsWritten() {
        val t = chain()
        assertEquals("secret", deepestLabel(run(t.root)))
        assertNull(t.h.getTag(R.id.newrelic_privacy_inherited))
    }

    @Test
    fun inheritedTag_isClearedWhenParentLosesItsMask() {
        val t = chain(pTag = "nr-mask")
        assertEquals("******", deepestLabel(run(t.root)))
        assertEquals("nr-mask", t.h.getTag(R.id.newrelic_privacy_inherited))

        t.p.tag = null
        assertEquals("secret", deepestLabel(run(t.root)))
        assertNull(t.h.getTag(R.id.newrelic_privacy_inherited))
    }

    @Test
    fun inheritedTag_isClearedWhenViewIsMovedOutOfMaskedParent() {
        val t = chain(pTag = "nr-mask")
        run(t.root)
        assertEquals("nr-mask", t.h.getTag(R.id.newrelic_privacy_inherited))

        t.g.removeView(t.h)
        val other = box()
        t.root.addView(other)
        other.addView(t.h)

        assertEquals("secret", deepestLabelOf(run(t.root), 1))
        assertNull(t.h.getTag(R.id.newrelic_privacy_inherited))
    }

    /** Label of the deepest thingy under the root's [index]-th child. */
    private fun deepestLabelOf(t: SessionReplayViewThingyInterface, index: Int): String =
        deepestLabel(t.subviews[index])

    @Test
    fun customerSetPrivacyTag_isNeverModified() {
        val t = chain(pTag = "nr-mask")
        t.h.setTag(R.id.newrelic_privacy, "nr-unmask")
        run(t.root)
        assertEquals("nr-unmask", t.h.getTag(R.id.newrelic_privacy))
        assertEquals("nr-mask", t.h.getTag(R.id.newrelic_privacy_inherited))
    }

    @Test
    fun customerSetPrivacyTag_cascadesLikeAnOwnTag() {
        val t = chain()
        t.p.setTag(R.id.newrelic_privacy, "nr-mask")
        assertEquals("******", deepestLabel(run(t.root)))
        assertEquals("nr-mask", t.p.getTag(R.id.newrelic_privacy)) // unchanged
        assertNull(t.p.getTag(R.id.newrelic_privacy_inherited)) // P inherited nothing
    }

    // ---- a container matched by a mask rule hands MASK down, like nr-mask ----

    private fun serverMaskRule(identifier: String, name: String) {
        val rule = SessionReplayConfiguration.CustomMaskingRule().apply {
            setIdentifier(identifier)
            setOperator("equals")
            setType("mask")
            setName(listOf(name))
        }
        agentConfig.sessionReplayConfiguration.apply {
            setCustomMaskingRules(listOf(rule))
            processCustomMaskingRules()
        }
    }

    /** root(nr-unmask) -> card -> text, with the mode showing application text. */
    private fun unmaskedRootOverCard(cardTag: String? = null, card: FrameLayout = box(cardTag)): Chain {
        val root = box("nr-unmask")
        val h = text()
        root.addView(card)
        card.addView(h)
        return Chain(root, card, card, card, h)
    }

    @Test
    fun containerMatchingServerTagRule_masksChildUnderInheritedUnmask() {
        serverMaskRule("tag", "pii-card")
        val t = unmaskedRootOverCard(cardTag = "pii-card")
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun containerMatchingLocalTagRule_masksChildUnderInheritedUnmask() {
        agentConfig.sessionReplayLocalConfiguration.addMaskViewTag("pii-card")
        val t = unmaskedRootOverCard(cardTag = "pii-card")
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun containerMatchingServerClassRule_masksChildUnderInheritedUnmask() {
        serverMaskRule("class", FrameLayout::class.java.name)
        val t = unmaskedRootOverCard()
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun containerMatchingLocalClassRule_masksChildUnderInheritedUnmask() {
        agentConfig.sessionReplayLocalConfiguration.addMaskViewClass(FrameLayout::class.java.name)
        val t = unmaskedRootOverCard()
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun containerWhoseSuperclassMatchesClassRule_masksChild() {
        class Card(c: Context) : FrameLayout(c)
        agentConfig.sessionReplayLocalConfiguration.addMaskViewClass(FrameLayout::class.java.name)
        val t = unmaskedRootOverCard(card = Card(context))
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun containerMatchingMaskRule_masksChildWithoutAnyUnmaskAncestor() {
        agentConfig.sessionReplayLocalConfiguration.addMaskViewTag("pii-card")
        val t = chain(pTag = "pii-card")
        assertEquals("******", deepestLabel(run(t.root)))
    }

    @Test
    fun containerNotMatchingAnyRule_stillPassesUnmaskDown() {
        agentConfig.sessionReplayLocalConfiguration.addMaskViewTag("pii-card")
        val t = unmaskedRootOverCard(cardTag = "other-card")
        assertEquals("secret", deepestLabel(run(t.root)))
    }
}
