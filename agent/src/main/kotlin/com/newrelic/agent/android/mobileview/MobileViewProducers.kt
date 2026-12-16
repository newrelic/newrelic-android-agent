/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview

import android.app.Application
import android.os.Handler
import android.os.Looper

import com.newrelic.agent.android.logging.AgentLog
import com.newrelic.agent.android.logging.AgentLogManager

import java.util.concurrent.atomic.AtomicBoolean

import kotlin.jvm.JvmStatic

/**
 * Starts and stops the automatic Mobile Views producers, as SessionReplay does for its own
 * lifecycle callbacks: initialized once, only while the feature is enabled, and undone by
 * [deInitialize]. The Fragment and Compose producers hang off the Activity callbacks registered
 * here, so this is the one registration.
 */
object MobileViewProducers {
    private val log: AgentLog = AgentLogManager.getAgentLog()

    private val isInitialized = AtomicBoolean(false)

    @Volatile
    private var application: Application? = null

    @Volatile
    private var activityCallbacks: MobileViewActivityLifecycleCallbacks? = null

    @JvmStatic
    fun isInitialized(): Boolean = isInitialized.get()

    @JvmStatic
    fun initialize(application: Application) {
        if (!isInitialized.compareAndSet(false, true)) {
            log.debug("Mobile Views producers already initialized; skipping duplicate init")
            return
        }

        try {
            // A screen leaving hands over to whatever shows next. Deferring the screen beneath to
            // the end of the current main-thread pass lets that next screen appear first.
            val mainHandler = Handler(Looper.getMainLooper())
            MobileViewContext.getInstance().setDeferredExecutor { task -> mainHandler.post(task) }

            this.application = application
            activityCallbacks = MobileViewActivityLifecycleCallbacks()
            registerCallbacks()
        } catch (e: Exception) {
            isInitialized.set(false)
            log.error("Unable to start the Mobile Views producers", e)
        }
    }

    /**
     * Stops reporting screens. Visits already open are left in the [MobileViewContext], which the
     * manual API shares, so this does not clear it.
     */
    @JvmStatic
    fun deInitialize() {
        if (!isInitialized.compareAndSet(true, false)) {
            return
        }

        try {
            unregisterCallbacks()
        } catch (e: Exception) {
            log.error("Unable to stop the Mobile Views producers", e)
        } finally {
            activityCallbacks = null
            application = null
        }
    }

    private fun registerCallbacks() {
        application?.registerActivityLifecycleCallbacks(activityCallbacks)
    }

    private fun unregisterCallbacks() {
        application?.unregisterActivityLifecycleCallbacks(activityCallbacks)
    }
}
