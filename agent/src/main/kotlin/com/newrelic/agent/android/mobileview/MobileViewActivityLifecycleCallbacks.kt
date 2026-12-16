/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview

import android.app.Activity
import android.app.Application
import android.os.Bundle

import com.newrelic.agent.android.FeatureFlag
import com.newrelic.agent.android.logging.AgentLog
import com.newrelic.agent.android.logging.AgentLogManager

import java.util.Collections
import java.util.WeakHashMap

/**
 * The automatic producer for Activities. An Activity is visible between `onResume` and `onPause`,
 * and each such span is one visit reported to [MobileViewContext], which assigns its id, owns the
 * referrer and emits the single MobileView event when the visit ends.
 *
 * Inert unless [FeatureFlag.AutomaticMobileViews] is on.
 */
class MobileViewActivityLifecycleCallbacks : Application.ActivityLifecycleCallbacks {

    // Per Activity instance. Only touched on the main thread, but the maps are synchronized so a
    // lifecycle callback delivered elsewhere cannot corrupt them.
    private val visitIds: MutableMap<Activity, String> = Collections.synchronizedMap(WeakHashMap())
    private val constructionStartNs: MutableMap<Activity, Long> = Collections.synchronizedMap(WeakHashMap())
    private val resumedBefore: MutableMap<Activity, Boolean> = Collections.synchronizedMap(WeakHashMap())

    // Activities whose Fragments are already being tracked, so registering from both create and
    // resume (the latter covers an Activity created before the flag turned on) never doubles up.
    private val fragmentsRegistered: MutableSet<Activity> = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    )

    // A configuration change (rotation) destroys the Activity and builds a new instance in the same
    // task. It is not navigation, so the visit carries across: the dying instance leaves its visit
    // here, keyed by task and class, and the recreated one adopts it instead of starting another.
    private val configChangeVisits = ConfigChangeVisits()

    // API 29+: the earliest observable moment of this Activity's construction.
    override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
        constructionStartNs[activity] = System.nanoTime()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        // Before API 29 there is no pre-create callback; this is the closest.
        if (!constructionStartNs.containsKey(activity)) {
            constructionStartNs[activity] = System.nanoTime()
        }
        if (!FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews)) {
            return
        }
        registerFragments(activity)
    }

    private fun registerFragments(activity: Activity) {
        if (fragmentsRegistered.add(activity)) {
            MobileViewFragmentSupport.register(activity)
        }
    }

    override fun onActivityResumed(activity: Activity) {
        // Consumed whether or not the visit is reported: only this first resume is a construction.
        val startNs = constructionStartNs.remove(activity)
        val wasResumed = resumedBefore.put(activity, true) != null

        if (!FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews)) {
            return
        }

        try {
            registerFragments(activity)
            endStaleVisit(activity)

            val className = activity.javaClass.name
            if (ViewExclusions.isExcluded(className) || isNavHostContainer(activity)) {
                return
            }

            val context = MobileViewContext.getInstance()

            val adopted = configChangeVisits.adopt(configChangeKey(activity), context)
            if (adopted != null) {
                visitIds[activity] = adopted
                return
            }

            val appearance = ViewAppearance.builder(ViewNames.viewNameOf(activity.javaClass))
                .viewClass(className)
                .uiFramework(UiFramework.AndroidActivity)
            if (startNs != null) {
                appearance.loadStartNanos(startNs)
            } else if (wasResumed) {
                // Resumed again without being rebuilt: its identity was preserved.
                appearance.loadTimeUnavailableReason(LoadTimeUnavailableReason.notRebuilt)
            }

            context.onViewAppeared(appearance.build())?.let { visitIds[activity] = it }
        } catch (e: Exception) {
            log.error("MobileViewActivityLifecycleCallbacks.onActivityResumed: ", e)
        }
    }

    // A resume with the previous visit still held means its pause was never seen (an override that
    // does not call super). End it as a departure, so this resume opens a fresh visit rather than
    // overwriting the id and stranding the old visit with no event.
    private fun endStaleVisit(activity: Activity) {
        val stale = visitIds.remove(activity) ?: return
        MobileViewContext.getInstance().onViewDisappeared(stale, ViewDeparture.LEAVING)
    }

    override fun onActivityPaused(activity: Activity) {
        // Not gated on the flag: an Activity that holds a visit was reported while the flag was on,
        // and its visit must still end.
        val visitId = visitIds.remove(activity) ?: return

        try {
            if (activity.isChangingConfigurations) {
                configChangeVisits.handOver(configChangeKey(activity), visitId)
                return
            }
            MobileViewContext.getInstance().onViewDisappeared(visitId, ViewDeparture.LEAVING)
        } catch (e: Exception) {
            log.error("MobileViewActivityLifecycleCallbacks.onActivityPaused: ", e)
        }
    }

    override fun onActivityDestroyed(activity: Activity) {
        constructionStartNs.remove(activity)
        resumedBefore.remove(activity)
        fragmentsRegistered.remove(activity)
    }

    override fun onActivityStarted(activity: Activity) {}

    override fun onActivityStopped(activity: Activity) {}

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

    private fun configChangeKey(activity: Activity): String =
        activity.taskId.toString() + ":" + activity.javaClass.name

    /**
     * An Activity whose content is a NavHostFragment or a Compose NavHost is a container: the
     * Fragment or Compose producer reports its destinations, so reporting the host as well would
     * only add a redundant screen to the referrer chain.
     */
    private fun isNavHostContainer(activity: Activity): Boolean {
        if (ComposeNavHostRegistry.getInstance().isRegistered(activity)) {
            return true
        }
        return MobileViewFragmentSupport.hostsNavHostFragment(activity)
    }

    companion object {
        private val log: AgentLog = AgentLogManager.getAgentLog()
    }
}
