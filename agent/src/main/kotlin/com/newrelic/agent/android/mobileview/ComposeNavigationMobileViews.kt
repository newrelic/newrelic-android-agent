/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview

import com.newrelic.agent.android.FeatureFlag

/**
 * The Mobile Views side of the Compose navigation instrumentation, which the Gradle plugin injects
 * into every app that calls `rememberNavController`. It is the only thing that instrumentation
 * calls in the view subsystem, and it does nothing, and touches nothing, while
 * [FeatureFlag.AutomaticMobileViews] is off (IDD Goal 5): the tracker and the registry are not even
 * looked up. Plain Kotlin, so it can be tested without the Compose runtime.
 *
 * Gated on the Automatic flag alone because that is what the Activity producer and the tracker
 * honour: the registry exists only to keep the Activity producer from also reporting this host.
 */
internal class ComposeNavigationMobileViews(
    // The Activity that hosts the NavHost, or null when it could not be found.
    private val host: Any?,
    private val newTracker: () -> ComposeNavigationViewTracker = { ComposeNavigationViewTracker() },
    private val registry: () -> ComposeNavHostRegistry = { ComposeNavHostRegistry.getInstance() }
) {
    private var tracker: ComposeNavigationViewTracker? = null
    private var registered = false

    /** The NavHost attached. Marks the host as a container so the Activity producer skips it. */
    fun attach() {
        if (host == null || !enabled()) {
            return
        }
        registry().register(host)
        registered = true
    }

    /** The NavHost left the composition. Only undoes what [attach] did. */
    fun detach() {
        if (registered && host != null) {
            registry().unregister(host)
        }
        registered = false
    }

    /** The NavController reports a destination. */
    fun onDestinationChanged(route: String?) {
        if (!enabled()) {
            return
        }
        val current = tracker ?: newTracker().also { tracker = it }
        current.onDestinationChanged(route)
    }

    /**
     * The host stopped being visible. Not gated: a visit that is held was reported while the flag
     * was on, and a tracker exists only if one was.
     */
    fun onHostPaused() {
        tracker?.onHostPaused()
    }

    private fun enabled() = FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews)
}
