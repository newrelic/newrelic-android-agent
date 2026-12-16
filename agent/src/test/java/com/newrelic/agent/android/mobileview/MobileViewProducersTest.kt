/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ApplicationProvider

import com.newrelic.agent.android.AgentConfiguration
import com.newrelic.agent.android.FeatureFlag
import com.newrelic.agent.android.NewRelic
import com.newrelic.agent.android.NullAgentImpl
import com.newrelic.agent.android.analytics.AnalyticsAttribute
import com.newrelic.agent.android.analytics.AnalyticsControllerImpl
import com.newrelic.agent.android.analytics.AnalyticsEvent
import com.newrelic.agent.android.logging.AgentLogManager
import com.newrelic.agent.android.logging.ConsoleAgentLog
import com.newrelic.agent.android.analytics.AnalyticsAttributeStore

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The automatic producers (Activity, Fragment, Compose) driven through the real view context. */
@RunWith(RobolectricTestRunner::class)
class MobileViewProducersTest {

    class ScreenA : FragmentActivity()
    class ScreenB : FragmentActivity()

    class Home : Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
            TextView(requireContext())
    }

    class Detail : Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
            TextView(requireContext())
    }

    private class NoAttributeStore : AnalyticsAttributeStore {
        override fun store(attribute: AnalyticsAttribute): Boolean = true
        override fun fetchAll(): List<AnalyticsAttribute> = ArrayList()
        override fun count(): Int = 0
        override fun clear() {}
        override fun delete(attribute: AnalyticsAttribute) {}
        override fun getRootPath(): String? = ""
    }

    /** No view: a logic-only Fragment, never on screen. */
    class Headless : Fragment()

    private lateinit var application: Application
    private lateinit var callbacks: MobileViewActivityLifecycleCallbacks
    private lateinit var controller: AnalyticsControllerImpl
    private val context = MobileViewContext.getInstance()

    @Before
    fun setUp() {
        AgentLogManager.setAgentLog(ConsoleAgentLog())
        val config = AgentConfiguration()
        config.enableAnalyticsEvents = true
        config.analyticsAttributeStore = NoAttributeStore()
        controller = AnalyticsControllerImpl.getInstance()
        AnalyticsControllerImpl.initialize(config, NullAgentImpl())
        controller.eventManager.empty()

        FeatureFlag.enableFeature(FeatureFlag.AutomaticMobileViews)
        context.reset()
        // As in the agent: a screen leaving hands over to whatever shows next, on the main thread.
        val handler = Handler(Looper.getMainLooper())
        context.setDeferredExecutor { task -> handler.post(task) }
        MobileViewFragmentLifecycleCallbacks.clearConfigChangeVisitsForTest()

        application = ApplicationProvider.getApplicationContext()
        callbacks = MobileViewActivityLifecycleCallbacks()
        application.registerActivityLifecycleCallbacks(callbacks)
    }

    @After
    fun tearDown() {
        application.unregisterActivityLifecycleCallbacks(callbacks)
        FeatureFlag.resetFeatures()
        context.reset()
        AnalyticsControllerImpl.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun timings(): List<AnalyticsEvent> =
        controller.eventManager.queuedEvents.filter { it.eventType == AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW_TIMING }

    private fun views(): List<AnalyticsEvent> =
        controller.eventManager.queuedEvents.filter { it.eventType == AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW }

    private fun AnalyticsEvent.attr(name: String): AnalyticsAttribute? = attributeSet.firstOrNull { it.name == name }
    private fun AnalyticsEvent.str(name: String): String? = attr(name)?.stringValue
    private fun AnalyticsEvent.num(name: String): Double? = attr(name)?.doubleValue

    private fun AnalyticsEvent.name() = str("viewName")

    private fun resumed(clazz: Class<out FragmentActivity>) =
        Robolectric.buildActivity(clazz).create().start().resume()

    // ---- Activity -------------------------------------------------------------------------------

    @Test
    fun anActivityVisitIsOneEventAtPauseWithItsLoadTime() {
        val activity = resumed(ScreenA::class.java)
        assertTrue("Nothing is emitted while the screen is visible", views().isEmpty())

        activity.pause()

        val events = views()
        assertEquals(1, events.size)
        val e = events[0]
        assertEquals("ScreenA", e.name())
        assertEquals(ScreenA::class.java.name, e.str("viewClass"))
        assertEquals("AndroidActivity", e.str("uiFramework"))
        assertNotNull(e.str("viewInstanceId"))
        assertNotNull("Construction to first resume was observed", e.num("loadTimeMs"))
        assertNull(e.attr("loadTimeUnavailableReason"))
        assertNotNull(e.num("timeVisibleMs"))
        assertNull("The first screen has no referrer", e.attr("previousView"))
    }

    @Test
    fun anActivityConstructionSendsTheBaselineTimingAtResumeAndMarksShareItsOrigin() {
        val a = resumed(ScreenA::class.java)

        val baseline = timings().single()
        assertEquals("timeToInitialDisplay", baseline.str("timingName"))
        assertEquals("ScreenA", baseline.name())
        assertNotNull(baseline.num("durationMs"))

        assertTrue(NewRelic.markViewTiming(NewRelic.TIME_TO_FULL_DISPLAY))
        val mark = timings().first { it.str("timingName") == "timeToFullDisplay" }
        assertEquals(baseline.str("viewInstanceId"), mark.str("viewInstanceId"))
        assertTrue("The mark encloses the baseline", mark.num("durationMs")!! >= baseline.num("durationMs")!!)

        a.pause()
        idle()
        assertEquals("The visit's event carries the same load time as its baseline",
            baseline.num("durationMs"), views().single().num("loadTimeMs"))
    }

    @Test
    fun resumingAnActivityWithoutRebuildingingItSendsNoBaseline() {
        val a = resumed(ScreenA::class.java)
        a.pause()
        a.resume()

        assertEquals("Only the construction has a baseline", 1, timings().size)
    }

    @Test
    fun aMarkAfterTheScreenIsPausedFailsBecauseNoVisitIsOpen() {
        val a = resumed(ScreenA::class.java)
        a.pause()
        idle()
        context.onAppBackgrounded()

        assertFalse(NewRelic.markViewTiming("x"))
    }

    @Test
    fun resumingTheSameActivityAgainIsANewVisitWithoutALoadTime() {
        val controllerA = resumed(ScreenA::class.java)
        controllerA.pause()
        controllerA.resume()
        controllerA.pause()

        val events = views()
        assertEquals("Every resume to pause pair is a visit", 2, events.size)
        assertNotEquals(events[0].str("viewInstanceId"), events[1].str("viewInstanceId"))
        assertNull(events[1].attr("loadTimeMs"))
        assertEquals("notRebuilt", events[1].str("loadTimeUnavailableReason"))
        assertNull("The same screen is not its own previousView", events[1].attr("previousView"))
    }

    @Test
    fun navigatingBetweenActivitiesBuildsTheReferrerChain() {
        val a = resumed(ScreenA::class.java)
        a.pause()
        val b = resumed(ScreenB::class.java)
        b.pause()

        val events = views()
        assertEquals(2, events.size)
        assertEquals("ScreenA", events[0].name())
        assertEquals("ScreenB", events[1].name())
        assertEquals("ScreenA", events[1].str("previousView"))
        assertEquals(events[0].str("viewInstanceId"), events[1].str("previousViewInstanceId"))
    }

    @Test
    fun nothingIsReportedAndTheContextIsUntouchedWhenTheFlagIsOff() {
        FeatureFlag.disableFeature(FeatureFlag.AutomaticMobileViews)

        val a = resumed(ScreenA::class.java)
        a.pause()

        assertTrue(views().isEmpty())
        assertNull("Goal 5: the producer never called the view subsystem", context.referrer.currentView)
    }

    @Test
    fun aRotationKeepsOneVisitAcrossTheRecreatedActivity() {
        val a = resumed(ScreenA::class.java)
        val landscape = Configuration(a.get().resources.configuration)
        landscape.orientation = Configuration.ORIENTATION_LANDSCAPE
        a.configurationChange(landscape)
        idle()

        assertTrue("A rotation is not navigation, so nothing has ended", views().isEmpty())
        assertEquals("ScreenA", context.referrer.currentView)
        assertTrue(context.isCurrentVisitOpen)

        // The recreated Activity carries the visit on: leaving ends it once, with the load time
        // measured from the original construction
        a.pause()
        idle()
        val events = views()
        assertEquals("One visit across the rotation", 1, events.size)
        assertNotNull(events[0].num("loadTimeMs"))
    }

    @Test
    fun aFragmentSurvivesItsHostRotatingAsOneVisit() {
        val a = resumed(ScreenA::class.java)
        a.get().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, Home(), "home").commitNow()
        idle()

        val landscape = Configuration(a.get().resources.configuration)
        landscape.orientation = Configuration.ORIENTATION_LANDSCAPE
        a.configurationChange(landscape)
        idle()

        assertTrue("Neither the host nor its fragment ended: a rotation is not navigation", views().isEmpty())
        assertEquals("Home", context.referrer.currentView)

        a.pause()
        idle()
        assertEquals("Each visit is reported once across the rotation",
            listOf("Home", "ScreenA"), views().map { it.name()!! }.sorted())
    }

    @Test
    fun twoFragmentsOfTheSameClassBothSurviveTheirHostRotating() {
        val a = resumed(ScreenA::class.java)
        a.get().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, Home(), "first")
            .add(android.R.id.content, Home(), "second").commitNow()
        idle()

        val landscape = Configuration(a.get().resources.configuration)
        landscape.orientation = Configuration.ORIENTATION_LANDSCAPE
        a.configurationChange(landscape)
        idle()

        assertTrue("A rotation ends nothing", views().isEmpty())

        a.pause()
        idle()
        assertEquals("Both Home visits are reported once each, with the host's",
            listOf("Home", "Home", "ScreenA"), views().map { it.name()!! }.sorted())

        // A visit nobody adopted or ended would still be open, and the background flush reports it.
        context.onAppBackgrounded()
        assertEquals("No visit was left stranded by the rotation", 3, views().size)
    }

    @Test
    fun aFlagTurnedOffMidVisitStillLetsTheVisitEnd() {
        val a = resumed(ScreenA::class.java)
        FeatureFlag.enableFeature(FeatureFlag.ManualMobileViews)
        FeatureFlag.disableFeature(FeatureFlag.AutomaticMobileViews)

        a.pause()

        assertEquals("A visit that was reported ends even after the flag changed", 1, views().size)
    }

    // ---- Stale visits ---------------------------------------------------------------------------

    @Test
    fun anActivityResumedAgainWithoutItsPauseEndsTheStaleVisitAndOpensAFreshOne() {
        val a = resumed(ScreenA::class.java)
        // The pause callback is never delivered (an override that skips super).
        callbacks.onActivityResumed(a.get())
        idle()

        assertEquals("The stale visit is reported, not stranded", 1, views().size)
        assertTrue("and the screen is open again", context.isCurrentVisitOpen())

        a.pause()
        idle()
        val events = views()
        assertEquals(2, events.size)
        assertNotEquals(events[0].str("viewInstanceId"), events[1].str("viewInstanceId"))
        assertNull("A screen is not its own referrer", events[1].attr("previousView"))
    }

    @Test
    fun aFragmentResumedAgainWithoutItsPauseEndsTheStaleVisit() {
        val a = resumed(ScreenA::class.java)
        val fm = a.get().supportFragmentManager
        val home = Home()
        fm.beginTransaction().add(android.R.id.content, home, "home").commitNow()
        val fragmentCallbacks = MobileViewFragmentLifecycleCallbacks(a.get())
        fragmentCallbacks.onFragmentResumed(fm, home)
        fragmentCallbacks.onFragmentResumed(fm, home)
        idle()

        assertEquals("One Home visit was open from the real callbacks; the stale one is reported",
            1, views().count { it.name() == "Home" })
    }

    // ---- Registration ---------------------------------------------------------------------------

    @Test
    fun initializingTheProducersTwiceStillReportsEachScreenOnce() {
        // The test's own callbacks would double the count, so only the producers' registration counts.
        application.unregisterActivityLifecycleCallbacks(callbacks)
        try {
            MobileViewProducers.initialize(application)
            MobileViewProducers.initialize(application)
            assertTrue(MobileViewProducers.isInitialized())

            val a = resumed(ScreenA::class.java)
            a.pause()
            idle()

            assertEquals("A repeat initialize does nothing", 1, views().size)
            assertEquals(1, timings().size)
        } finally {
            MobileViewProducers.deInitialize()
        }
    }

    @Test
    fun deInitializingStopsReportingAndTheProducersCanStartAgain() {
        application.unregisterActivityLifecycleCallbacks(callbacks)
        try {
            MobileViewProducers.initialize(application)
            MobileViewProducers.deInitialize()
            assertFalse(MobileViewProducers.isInitialized())

            resumed(ScreenA::class.java).pause()
            idle()
            assertTrue("Nothing is reported once stopped", views().isEmpty())

            MobileViewProducers.initialize(application)
            resumed(ScreenB::class.java).pause()
            idle()
            assertEquals("ScreenB", views().single().name())
        } finally {
            MobileViewProducers.deInitialize()
        }
    }

    @Test
    fun anActivityCreatedBeforeTheFlagTurnedOnHasItsFragmentsTrackedFromItsNextResume() {
        FeatureFlag.disableFeature(FeatureFlag.AutomaticMobileViews)
        val a = resumed(ScreenA::class.java)
        a.pause()
        assertTrue("Nothing is reported while the flag is off", views().isEmpty())

        FeatureFlag.enableFeature(FeatureFlag.AutomaticMobileViews)
        a.resume()
        a.get().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, Home(), "home").commitNow()

        assertEquals("The Fragment is tracked although the Activity was created with the flag off",
            "Home", context.referrer.currentView)
        a.pause()
        idle()
        assertTrue(views().any { it.name() == "Home" })
    }

    @Test
    fun resumingAnActivityRepeatedlyRegistersItsFragmentsOnlyOnce() {
        val a = resumed(ScreenA::class.java)
        a.pause()
        a.resume()
        a.pause()
        a.resume()
        a.get().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, Home(), "home").commitNow()
        a.get().supportFragmentManager.beginTransaction()
            .remove(a.get().supportFragmentManager.findFragmentByTag("home")!!).commitNow()
        idle()

        assertEquals("One Fragment visit, not one per registration", 1, views().count { it.name() == "Home" })
    }

    // ---- Fragment -------------------------------------------------------------------------------

    @Test
    fun aFragmentIsAVisitOfItsOwnAndOverlapsItsHostActivity() {
        val a = resumed(ScreenA::class.java)
        val activity = a.get()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, Home(), "home").commitNow()

        assertTrue(views().isEmpty())
        assertEquals("Home", context.referrer.currentView)
        assertEquals("ScreenA", context.referrer.previousView)

        activity.supportFragmentManager.beginTransaction()
            .remove(activity.supportFragmentManager.findFragmentByTag("home")!!).commitNow()
        idle()
        a.pause()

        val events = views()
        assertEquals(2, events.size)
        val home = events.first { it.name() == "Home" }
        assertEquals("AndroidFragment", home.str("uiFramework"))
        assertEquals(Home::class.java.name, home.str("viewClass"))
        assertEquals("ScreenA", home.str("previousView"))
        assertNotNull("Built and resumed inside the host, so its load is observed", home.num("loadTimeMs"))

        val host = events.first { it.name() == "ScreenA" }
        assertNull(host.attr("previousView"))
    }

    @Test
    fun replacingAFragmentEndsTheOldVisitAndStartsTheNext() {
        val a = resumed(ScreenA::class.java)
        val fm = a.get().supportFragmentManager
        fm.beginTransaction().add(android.R.id.content, Home(), "home").commitNow()
        fm.beginTransaction().replace(android.R.id.content, Detail(), "detail").commitNow()
        idle()
        fm.beginTransaction().remove(fm.findFragmentByTag("detail")!!).commitNow()
        idle()

        val events = views()
        val names = events.map { it.name() }
        assertEquals(listOf("Home", "Detail"), names)
        assertEquals("The replacing fragment follows the replaced one, not their host", "Home", events[1].str("previousView"))
        assertEquals(events[0].str("viewInstanceId"), events[1].str("previousViewInstanceId"))
        assertEquals("With nothing shown next, the host is the screen again", "ScreenA", context.referrer.currentView)
        assertEquals("Detail", context.referrer.previousView)
    }

    @Test
    fun aFragmentWithoutAViewIsNotAScreen() {
        val a = resumed(ScreenA::class.java)
        val fm = a.get().supportFragmentManager
        fm.beginTransaction().add(Headless(), "headless").commitNow()
        fm.beginTransaction().remove(fm.findFragmentByTag("headless")!!).commitNow()
        a.pause()

        assertEquals(listOf("ScreenA"), views().map { it.name() })
    }

    @Test
    fun anActivityHostingANavHostFragmentIsAContainerAndIsNotReported() {
        val b = Robolectric.buildActivity(ScreenB::class.java).create()
        b.get().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, NavHostFragment(), "nav").commitNow()
        b.start().resume()
        b.pause()
        b.resume()
        b.pause()
        idle()

        assertTrue("Neither the container host nor the NavHostFragment is a screen", views().isEmpty())
        assertNull(context.referrer.currentView)
    }

    @Test
    fun anActivityRegisteredAsAComposeNavHostIsAContainerAndIsNotReported() {
        val b = Robolectric.buildActivity(ScreenB::class.java).create()
        ComposeNavHostRegistry.getInstance().register(b.get())
        b.start().resume()
        b.pause()
        ComposeNavHostRegistry.getInstance().unregister(b.get())
        idle()

        assertTrue(views().isEmpty())
    }

    // ---- Compose --------------------------------------------------------------------------------

    // A tracker whose "next frame" is under the test's control.
    private class Frames {
        val pending = ArrayDeque<Runnable>()
        fun tracker() = ComposeNavigationViewTracker(afterNextFrame = { pending.add(it) })
        fun draw() {
            while (pending.isNotEmpty()) pending.removeFirst().run()
        }
    }

    @Test
    fun composeDestinationsAreVisitsAndTheRouteIsThePattern() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("home")
        frames.draw()
        tracker.onDestinationChanged("user/{id}")
        frames.draw()
        tracker.onHostPaused()

        val events = views()
        assertEquals(listOf("home", "user/{id}"), events.map { it.name() })
        assertEquals("Compose", events[0].str("uiFramework"))
        assertEquals("home", events[0].str("viewClass"))
        assertEquals("home", events[1].str("previousView"))
    }

    @Test
    fun aComposeVisitIsOpenedOnlyOnceTheFirstFrameIsDrawn() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("home")

        assertNull("Not on screen until its frame is drawn", context.referrer.currentView)
        frames.draw()
        assertEquals("home", context.referrer.currentView)
        tracker.onHostPaused()
    }

    @Test
    fun aComposeDestinationReportsTheTimeFromTheChangeToTheDrawnFrame() {
        val frames = Frames()
        val tracker = frames.tracker()
        // Both ends use the monotonic clock, so the load time is a real, non-negative value.
        tracker.onDestinationChanged("home")
        frames.draw()
        tracker.onHostPaused()

        val e = views().single()
        assertNotNull(e.num("loadTimeMs"))
        assertTrue(e.num("loadTimeMs")!! >= 0)
        assertNull(e.attr("loadTimeUnavailableReason"))
    }

    @Test
    fun aComposeDestinationGetsABaselineTimeToInitialDisplay() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("home")
        frames.draw()
        tracker.onHostPaused()

        val baseline = timings().filter { it.str("timingName") == "timeToInitialDisplay" }
        assertEquals(1, baseline.size)
        assertEquals(views().single().str("viewInstanceId"), baseline[0].str("viewInstanceId"))
    }

    @Test
    fun aDestinationReplacedBeforeItsFrameIsNeverReported() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("a")
        tracker.onDestinationChanged("b")
        frames.draw()
        tracker.onHostPaused()

        assertEquals(listOf("b"), views().map { it.name() })
    }

    @Test
    fun aDestinationWhoseHostPausedBeforeItsFrameIsNeverReported() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("home")
        tracker.onHostPaused()
        frames.draw()

        assertTrue(views().isEmpty())
        assertNull(context.referrer.currentView)
    }

    @Test
    fun theSameDestinationReportedAgainBeforeItsFrameIsNotQueuedTwice() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("home")
        tracker.onDestinationChanged("home")

        assertEquals(1, frames.pending.size)
        frames.draw()
        tracker.onHostPaused()
        assertEquals(1, views().size)
    }

    @Test
    fun composeReportingTheCurrentDestinationAgainIsTheSameVisit() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("home")
        frames.draw()
        tracker.onDestinationChanged("home")
        frames.draw()
        tracker.onHostPaused()

        assertEquals(1, views().size)
    }

    @Test
    fun composeResumingOnTheSameDestinationIsANewVisitThatWasNotRebuilt() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("home")
        frames.draw()
        tracker.onHostPaused()
        tracker.onDestinationChanged("home")
        tracker.onHostPaused()

        val events = views()
        assertEquals(2, events.size)
        assertNotEquals(events[0].str("viewInstanceId"), events[1].str("viewInstanceId"))
        assertNull("The same destination is not its own previousView", events[1].attr("previousView"))
        assertEquals("notRebuilt", events[1].str("loadTimeUnavailableReason"))
        assertNull(events[1].attr("loadTimeMs"))
        assertEquals("It opened at once, with no frame to wait for", 0, frames.pending.size)
    }

    @Test
    fun composeResumingOnADifferentDestinationIsRebuiltAndTimed() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("home")
        frames.draw()
        tracker.onHostPaused()
        tracker.onDestinationChanged("settings")
        frames.draw()
        tracker.onHostPaused()

        val settings = views().single { it.name() == "settings" }
        assertNotNull(settings.attr("loadTimeMs"))
    }

    @Test
    fun aSecondPauseDoesNotForgetWhichDestinationTheHostLeftOn() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("home")
        frames.draw()
        tracker.onHostPaused()
        tracker.onHostPaused()
        tracker.onDestinationChanged("home")
        tracker.onHostPaused()

        assertEquals("notRebuilt", views().last().str("loadTimeUnavailableReason"))
    }

    @Test
    fun aFlagTurnedOffWhileAFrameIsPendingOpensNothing() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged("home")
        FeatureFlag.disableFeature(FeatureFlag.AutomaticMobileViews)
        frames.draw()
        tracker.onHostPaused()

        assertTrue(views().isEmpty())
    }

    @Test
    fun composeIgnoresANullRouteAndIsInertWhenTheFlagIsOff() {
        val frames = Frames()
        val tracker = frames.tracker()
        tracker.onDestinationChanged(null)
        tracker.onDestinationChanged("")
        FeatureFlag.disableFeature(FeatureFlag.AutomaticMobileViews)
        tracker.onDestinationChanged("home")
        frames.draw()
        tracker.onHostPaused()

        assertTrue(views().isEmpty())
        assertTrue(frames.pending.isEmpty())
        assertNull(context.referrer.currentView)
    }

    // ---- Compose instrumentation gate (IDD Goal 5) -----------------------------------------------

    private class Lookups {
        var trackers = 0
        var registries = 0
        val registry: ComposeNavHostRegistry = ComposeNavHostRegistry.getInstance()
        fun views(host: Any?, frames: Frames = Frames()) = ComposeNavigationMobileViews(
            host,
            newTracker = { trackers++; frames.tracker() },
            registry = { registries++; registry }
        )
    }

    @Test
    fun withTheFlagOffTheComposeInstrumentationDoesNotTouchTheViewSubsystem() {
        FeatureFlag.disableFeature(FeatureFlag.AutomaticMobileViews)
        FeatureFlag.disableFeature(FeatureFlag.ManualMobileViews)
        val lookups = Lookups()
        val host = Any()
        val views = lookups.views(host)

        views.attach()
        views.onDestinationChanged("home")
        views.onHostPaused()
        views.detach()

        assertEquals("No tracker was created", 0, lookups.trackers)
        assertEquals("The registry was not looked up", 0, lookups.registries)
        assertFalse(lookups.registry.isRegistered(host))
        assertTrue(views().isEmpty())
    }

    @Test
    fun withTheFlagOnTheComposeInstrumentationRegistersTheHostAndReportsDestinations() {
        val frames = Frames()
        val lookups = Lookups()
        val host = Any()
        val views = lookups.views(host, frames)

        views.attach()
        assertTrue(lookups.registry.isRegistered(host))

        views.onDestinationChanged("home")
        views.onDestinationChanged("settings")
        frames.draw()
        views.onHostPaused()
        views.detach()

        assertFalse(lookups.registry.isRegistered(host))
        assertEquals("One tracker, created on first use", 1, lookups.trackers)
        assertEquals(listOf("settings"), views().map { it.name() })
    }

    @Test
    fun aFlagTurnedOffAfterTheHostAttachedStillLetsItEndItsVisitAndUnregister() {
        val frames = Frames()
        val lookups = Lookups()
        val host = Any()
        val views = lookups.views(host, frames)
        views.attach()
        views.onDestinationChanged("home")
        frames.draw()

        // Manual stays on so the facade still accepts events: this isolates the Automatic gate.
        FeatureFlag.enableFeature(FeatureFlag.ManualMobileViews)
        FeatureFlag.disableFeature(FeatureFlag.AutomaticMobileViews)
        views.onDestinationChanged("settings")
        views.onHostPaused()
        views.detach()

        assertEquals("The visit reported while the flag was on is ended", listOf("home"), views().map { it.name() })
        assertFalse("It unregisters what it registered", lookups.registry.isRegistered(host))
        assertEquals("Nothing new was started while the flag was off", 1, lookups.trackers)
    }

    @Test
    fun aHostThatCouldNotBeFoundIsNeverRegistered() {
        val lookups = Lookups()
        lookups.views(null).attach()

        assertEquals(0, lookups.registries)
    }

    // ---- All together ---------------------------------------------------------------------------

    @Test
    fun activityFragmentManualAndComposeShareOneUnbrokenReferrerChain() {
        FeatureFlag.enableFeature(FeatureFlag.ManualMobileViews)

        // Activity A hosting a Fragment, which is then replaced
        val a = resumed(ScreenA::class.java)
        val fm = a.get().supportFragmentManager
        fm.beginTransaction().add(android.R.id.content, Home(), "home").commitNow()
        fm.beginTransaction().replace(android.R.id.content, Detail(), "detail").commitNow()
        a.pause()

        // The customer names a screen manually, then a Compose destination appears
        assertTrue(NewRelic.setCurrentView("Checkout", null, "Manual", null))
        val frames = Frames()
        val compose = frames.tracker()
        compose.onDestinationChanged("settings")
        frames.draw()
        compose.onHostPaused()

        // Another Activity, then the app leaves and returns while it is up: the Activity pauses and
        // resumes itself, and the agent hooks run in between
        val b = resumed(ScreenB::class.java)
        b.pause()
        context.onAppBackgrounded()
        context.onAppForegrounded()
        b.resume()
        b.pause()
        idle()

        val events = views()
        val byId = events.associateBy { it.str("viewInstanceId") }

        // Every referrer instance id points at a visit that really was sent: the chain is joinable
        events.forEach { e ->
            val previousId = e.str("previousViewInstanceId")
            if (previousId != null) {
                assertNotNull("${e.name()} names a visit nobody sent", byId[previousId])
                assertEquals(byId[previousId]!!.name(), e.str("previousView"))
            }
        }

        // Each visit is reported exactly once
        assertEquals(events.size, byId.size)

        // The expected screens, each once or as many times as it was visited
        val names = events.map { it.name() }
        assertTrue(names.containsAll(listOf("ScreenA", "Home", "Detail", "Checkout", "settings", "ScreenB")))
        assertEquals("A screen spanning a background cycle reports two visits",
            2, names.count { it == "ScreenB" })

        // The visit after the background has no load time
        val screenB = events.filter { it.name() == "ScreenB" }
        assertNotNull(screenB.firstOrNull { it.attr("loadTimeMs") != null })
        assertNotNull(screenB.firstOrNull { it.attr("loadTimeUnavailableReason") != null })
    }
}
