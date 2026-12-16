/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview

import android.app.Activity

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager

import com.newrelic.agent.android.logging.AgentLog
import com.newrelic.agent.android.logging.AgentLogManager

/**
 * The only place the Activity producer touches AndroidX Fragment types. Fragment is optional in the
 * host app, so nothing here runs until [available] has confirmed it is on the classpath: touching a
 * missing class would throw an Error that no `catch (Exception)` stops.
 */
internal object MobileViewFragmentSupport {
    private val log: AgentLog = AgentLogManager.getAgentLog()

    private const val NAV_HOST_FRAGMENT = "androidx.navigation.fragment.NavHostFragment"

    private val available: Boolean by lazy {
        try {
            Class.forName("androidx.fragment.app.FragmentActivity")
            true
        } catch (e: Throwable) {
            false
        }
    }

    /** Starts tracking the Fragments of [activity], including nested ones. */
    fun register(activity: Activity) {
        if (!available) {
            return
        }
        try {
            if (activity is FragmentActivity) {
                activity.supportFragmentManager
                    .registerFragmentLifecycleCallbacks(MobileViewFragmentLifecycleCallbacks(activity), true)
            }
        } catch (e: Throwable) {
            log.error("MobileViewFragmentSupport.register: ", e)
        }
    }

    /** @return true if [activity] hosts a NavHostFragment, at any depth */
    fun hostsNavHostFragment(activity: Activity): Boolean {
        if (!available) {
            return false
        }
        return try {
            activity is FragmentActivity && containsNavHostFragment(activity.supportFragmentManager)
        } catch (e: Throwable) {
            log.error("MobileViewFragmentSupport.hostsNavHostFragment: ", e)
            false
        }
    }

    // Recurses into child fragment managers: the Fragment producer registers recursively, so it
    // fires for a NavHostFragment's destinations however deeply that host is nested.
    private fun containsNavHostFragment(fragmentManager: FragmentManager): Boolean {
        for (fragment: Fragment in fragmentManager.fragments) {
            if (isNavHostFragment(fragment) || containsNavHostFragment(fragment.childFragmentManager)) {
                return true
            }
        }
        return false
    }

    /**
     * Matched by class name up the superclass chain, so the agent needs no dependency on Fragment
     * navigation, which the host app may not have.
     */
    fun isNavHostFragment(fragment: Fragment): Boolean {
        var type: Class<*>? = fragment.javaClass
        while (type != null) {
            if (type.name == NAV_HOST_FRAGMENT) {
                return true
            }
            type = type.superclass
        }
        return false
    }
}
