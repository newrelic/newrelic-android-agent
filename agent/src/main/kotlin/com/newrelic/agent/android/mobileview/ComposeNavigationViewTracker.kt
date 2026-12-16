/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview

import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import com.newrelic.agent.android.FeatureFlag
import com.newrelic.agent.android.logging.AgentLog
import com.newrelic.agent.android.logging.AgentLogManager

/**
 * The automatic producer for Jetpack Compose Navigation: one visit per destination, reported to
 * [MobileViewContext]. One instance per NavHostController, driven by the navigation observer in
 * `ComposeNavigationInstrumentation`. Free of Compose types, so it can be tested without the Compose
 * runtime. Inert unless [FeatureFlag.AutomaticMobileViews] is on.
 *
 * A route is the destination's pattern (for example `user/{id}`), never the resolved path.
 *
 * Load time (IDD 5.4 tiers Compose as Approximate): the destination change is when construction
 * starts, since the NavController has switched but the destination has not been composed. The
 * screen counts as appearing once the first frame after that change has been drawn, so the visit
 * opens then, with the change as its construction start. That frame includes the transition's
 * first frame but not its whole animation, which keeps the number comparable with Activity and
 * Fragment values and independent of animation settings.
 */
internal class ComposeNavigationViewTracker(
    private val context: MobileViewContext = MobileViewContext.getInstance(),
    // Runs the action on the main thread once the next frame has been drawn.
    private val afterNextFrame: (Runnable) -> Unit = ::runAfterNextFrame,
    private val nanoTime: () -> Long = System::nanoTime
) {
    private var currentRoute: String? = null
    private var currentVisitId: String? = null

    // The destination reported but not yet drawn. Its visit opens when that frame has been drawn.
    private var pendingRoute: String? = null

    // Bumped whenever a pending open must no longer happen: a later destination, or the host leaving.
    private var generation = 0

    // The destination that was showing when the host paused. When the host resumes and reports the
    // same destination, nothing was rebuilt.
    private var routeHeldAtPause: String? = null

    /** The NavController reports a destination: on navigation, and again when the listener re-attaches. */
    fun onDestinationChanged(route: String?) {
        if (route.isNullOrEmpty()) {
            return
        }
        if (!FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews)) {
            return
        }
        // Re-registering the listener on resume re-reports the current destination. That is the same
        // visit, not a new one.
        if (route == currentRoute || route == pendingRoute) {
            return
        }

        try {
            val resumedInPlace = route == routeHeldAtPause
            routeHeldAtPause = null
            endVisit()

            if (resumedInPlace) {
                // The host resumed on the destination it paused on: its identity was preserved.
                open(route, null)
                return
            }

            val loadStartNs = nanoTime()
            val token = ++generation
            pendingRoute = route
            afterNextFrame(Runnable {
                if (token == generation) {
                    pendingRoute = null
                    open(route, loadStartNs)
                }
            })
        } catch (e: Exception) {
            log.error("ComposeNavigationViewTracker.onDestinationChanged: ", e)
        }
    }

    /** The host stopped being visible, or the NavHost left the composition. */
    fun onHostPaused() {
        try {
            // Kept across a second pause (the host pausing, then leaving the composition).
            currentRoute?.let { routeHeldAtPause = it }
            endVisit()
        } catch (e: Exception) {
            log.error("ComposeNavigationViewTracker.onHostPaused: ", e)
        }
    }

    private fun open(route: String, loadStartNs: Long?) {
        // The flag may have turned off while the frame was pending.
        if (!FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews)) {
            return
        }
        val appearance = ViewAppearance.builder(route).uiFramework(UiFramework.Compose)
        if (loadStartNs != null) {
            appearance.loadStartNanos(loadStartNs)
        } else {
            appearance.loadTimeUnavailableReason(LoadTimeUnavailableReason.notRebuilt)
        }

        val visitId = context.onViewAppeared(appearance.build())
        // Remembered only once the context accepted it, so a later re-report is not skipped.
        if (visitId != null) {
            currentRoute = route
            currentVisitId = visitId
        }
    }

    // Not gated on the flag: a visit that is held was reported while the flag was on.
    private fun endVisit() {
        val visitId = currentVisitId
        // Cleared first: after a pause, the re-reported destination is a new visit. Bumping the
        // generation drops an open that was waiting for its frame.
        generation++
        pendingRoute = null
        currentRoute = null
        currentVisitId = null
        if (visitId != null) {
            context.onViewDisappeared(visitId, ViewDeparture.LEAVING)
        }
    }

    companion object {
        private val log: AgentLog = AgentLogManager.getAgentLog()

        // Choreographer runs the callback at the start of the next frame, before that frame is
        // laid out and drawn. Posting from inside it queues the action behind that frame's work.
        // Without a Looper on this thread there is no frame to wait for, so it runs at once.
        private fun runAfterNextFrame(action: Runnable) {
            try {
                val handler = Handler(Looper.getMainLooper())
                Choreographer.getInstance().postFrameCallback { handler.post(action) }
            } catch (e: Exception) {
                action.run()
            }
        }
    }
}
