package com.newrelic.agent.android.instrumentation

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import com.newrelic.agent.android.AgentConfiguration
import com.newrelic.agent.android.analytics.AnalyticsControllerImpl
import com.newrelic.agent.android.logging.AgentLogManager
import com.newrelic.agent.android.mobileview.ComposeNavigationMobileViews
import com.newrelic.agent.android.sessionReplay.SessionReplay
import  kotlin.collections.Map
/**
 * Adds a New Relic navigation listener to a NavHostController to track navigation events.
 * 
 * This extension function attaches a destination change listener to the NavHostController
 * that automatically records navigation routes as breadcrumbs and triggers full snapshots
 * in Session Replay when navigation occurs.
 *
 * @receiver The NavHostController to which the navigation listener will be attached
 * @return The same NavHostController instance with the New Relic navigation listener attached
 */
@Composable
fun NavHostController.withNewRelicNavigationListener(): NavHostController {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalContext.current.findActivity()
    DisposableEffect(lifecycle, this) {
        // Everything Mobile Views does here goes through one object, which does nothing while the
        // Automatic flag is off.
        val mobileViews = ComposeNavigationMobileViews(activity)
        val observer = MeasureNavigationObserver(
            this@withNewRelicNavigationListener,
            mobileViews,
        )
        lifecycle.addObserver(observer)

        // Registered when the effect attaches, which runs synchronously inside the Activity's
        // onCreate and so before its first onResume: that is what lets the Activity producer see
        // this Activity as a navigation container and not report it as a screen of its own.
        try {
            mobileViews.attach()
        } catch (e: Exception) {
            AgentLogManager.getAgentLog().error("withNewRelicNavigationListener: ", e)
        }

        onDispose {
            observer.dispose()
            lifecycle.removeObserver(observer)
            try {
                mobileViews.detach()
            } catch (e: Exception) {
                AgentLogManager.getAgentLog().error("withNewRelicNavigationListener: ", e)
            }
        }
    }
    return this
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private class MeasureNavigationObserver(
    private val navController: NavController,
    // One Mobile Views visit per destination of this NavHost.
    private val mobileViews: ComposeNavigationMobileViews,
) : LifecycleEventObserver {

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        if (event == Lifecycle.Event.ON_RESUME) {
            navController.addOnDestinationChangedListener(destinationChangedListener)
        } else if (event == Lifecycle.Event.ON_PAUSE) {
            navController.removeOnDestinationChangedListener(destinationChangedListener)
            // The Activity producer ignores this container, so this ends the current destination.
            mobileViews.onHostPaused()
        }
    }

    fun dispose() {
        navController.removeOnDestinationChangedListener(destinationChangedListener)
        mobileViews.onHostPaused()
    }

    private val destinationChangedListener =
        NavController.OnDestinationChangedListener { controller, _, _ ->
            controller.currentDestination?.route?.let { to ->
                if (AgentConfiguration.getInstance().sessionReplayConfiguration.isSessionReplayEnabled) {
                    SessionReplay.setTakeFullSnapshot(true)
                }
                val attributes = mapOf("event_type" to "navigation")

                AnalyticsControllerImpl.getInstance().recordBreadcrumb("screen_name: $to", attributes)

                mobileViews.onDestinationChanged(to)
            }
        }
}
