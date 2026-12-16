/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview

import android.app.Activity
import android.content.Context

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager

import com.newrelic.agent.android.FeatureFlag
import com.newrelic.agent.android.logging.AgentLog
import com.newrelic.agent.android.logging.AgentLogManager

import java.util.Collections
import java.util.WeakHashMap

import kotlin.jvm.JvmStatic

/**
 * The automatic producer for Fragments: one visit per `onFragmentResumed` to `onFragmentPaused`
 * span, reported to [MobileViewContext]. One instance is registered per host Activity instance, with
 * recursion into child fragment managers. Inert unless [FeatureFlag.AutomaticMobileViews] is on.
 */
internal class MobileViewFragmentLifecycleCallbacks(
    private val hostActivity: Activity
) : FragmentManager.FragmentLifecycleCallbacks() {

    private val visitIds: MutableMap<Fragment, String> = Collections.synchronizedMap(WeakHashMap())
    private val constructionStartNs: MutableMap<Fragment, Long> = Collections.synchronizedMap(WeakHashMap())
    private val resumedBefore: MutableMap<Fragment, Boolean> = Collections.synchronizedMap(WeakHashMap())

    // The earliest observable moment of a Fragment's construction.
    override fun onFragmentPreAttached(fm: FragmentManager, fragment: Fragment, context: Context) {
        constructionStartNs[fragment] = System.nanoTime()
    }

    override fun onFragmentResumed(fm: FragmentManager, fragment: Fragment) {
        val startNs = constructionStartNs.remove(fragment)
        val wasResumed = resumedBefore.put(fragment, true) != null

        if (!FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews)) {
            return
        }

        try {
            // A resume with the previous visit still held means its pause was never seen: end it as
            // a departure so this resume opens a fresh visit instead of stranding the old one.
            visitIds.remove(fragment)?.let {
                MobileViewContext.getInstance().onViewDisappeared(it, ViewDeparture.LEAVING)
            }

            val className = fragment.javaClass.name
            // A NavHostFragment is a container; a Fragment without a view is not on screen.
            if (MobileViewFragmentSupport.isNavHostFragment(fragment)
                || ViewExclusions.isExcluded(className)
                || fragment.view == null
            ) {
                return
            }

            val context = MobileViewContext.getInstance()

            val adopted = configChangeVisits.adopt(configChangeKey(fragment), context)
            if (adopted != null) {
                visitIds[fragment] = adopted
                return
            }

            val appearance = ViewAppearance.builder(ViewNames.viewNameOf(fragment.javaClass))
                .viewClass(className)
                .uiFramework(UiFramework.AndroidFragment)
            if (startNs != null) {
                appearance.loadStartNanos(startNs)
            } else if (wasResumed) {
                appearance.loadTimeUnavailableReason(LoadTimeUnavailableReason.notRebuilt)
            }

            context.onViewAppeared(appearance.build())?.let { visitIds[fragment] = it }
        } catch (e: Exception) {
            log.error("MobileViewFragmentLifecycleCallbacks.onFragmentResumed: ", e)
        }
    }

    override fun onFragmentPaused(fm: FragmentManager, fragment: Fragment) {
        // Not gated on the flag: a Fragment that holds a visit was reported while the flag was on.
        val visitId = visitIds.remove(fragment) ?: return

        try {
            if (hostActivity.isChangingConfigurations) {
                configChangeVisits.handOver(configChangeKey(fragment), visitId)
                return
            }
            MobileViewContext.getInstance().onViewDisappeared(visitId, ViewDeparture.LEAVING)
        } catch (e: Exception) {
            log.error("MobileViewFragmentLifecycleCallbacks.onFragmentPaused: ", e)
        }
    }

    override fun onFragmentDestroyed(fm: FragmentManager, fragment: Fragment) {
        constructionStartNs.remove(fragment)
        resumedBefore.remove(fragment)
    }

    private fun configChangeKey(fragment: Fragment): String =
        hostActivity.taskId.toString() + ":" + fragment.javaClass.name

    companion object {
        private val log: AgentLog = AgentLogManager.getAgentLog()

        // Static, not per instance: a NEW callbacks instance is registered on each recreated host
        // Activity, and the entry the dying instance leaves must be visible to it. Keyed by task
        // (stable across the recreation) and class.
        private val configChangeVisits = ConfigChangeVisits()

        /** Clears the config-change hand-off. Test use only. */
        @JvmStatic
        fun clearConfigChangeVisitsForTest() {
            configChangeVisits.clear()
        }
    }
}
