/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.newrelic.agent.android.background.ApplicationStateMonitor
import com.newrelic.agent.android.harvest.HarvestConfiguration
import com.newrelic.agent.android.sessionReplay.SessionReplay
import com.newrelic.agent.android.sessionReplay.SessionReplayConfigListener
import com.newrelic.agent.android.sessionReplay.SessionReplayConfigListenerTestSupport
import com.newrelic.agent.android.sessionReplay.SessionReplayConfiguration
import com.newrelic.agent.android.sessionReplay.SessionReplayMode
import com.newrelic.agent.android.sessionReplay.SessionResetListener
import com.newrelic.agent.android.stats.StatsEngine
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidAgentImplSessionReplayConfigListenerTest {

    private lateinit var spyContext: SpyContext
    private lateinit var agentConfiguration: AgentConfiguration
    private var agent: AndroidAgentImpl? = null
    private val calls = mutableListOf<Map<String, Any>>()
    private val listener = SessionReplayConfigListener { configuration -> calls.add(configuration) }
    private val offShape = mapOf<String, Any>("enabled" to false, "recordingMode" to "off")
    private var exitReportingWasEnabled = false
    private var wasStarted = false
    private var sharedApplicationToken: String? = null
    private val sharedSessionReplayConfiguration = SessionReplayConfiguration()

    @Before
    fun setUp() {
        Agent.setImpl(null)
        StatsEngine.reset()
        SessionReplayConfigListenerTestSupport.reset()
        spyContext = SpyContext()
        agentConfiguration = AgentConfiguration().apply {
            applicationToken = "ab20dfe5-96d2-4c6d-b975-3fe9d8778dfc"
        }
        // keeps onHarvestConnected() from reading the app's exit reasons, which this test doesn't need
        exitReportingWasEnabled = FeatureFlag.featureEnabled(FeatureFlag.ApplicationExitReporting)
        FeatureFlag.disableFeature(FeatureFlag.ApplicationExitReporting)
        wasStarted = NewRelic.started
        sharedApplicationToken = AgentConfiguration.getInstance().applicationToken
        sharedSessionReplayConfiguration.setConfiguration(AgentConfiguration.getInstance().sessionReplayConfiguration)
    }

    @After
    fun tearDown() {
        // stop(false) skips the final harvest that stop() would run against the collector
        agent?.stop(false)
        Agent.setImpl(null)
        SessionReplay.deInitialize()
        AgentConfiguration.getInstance().sessionReplayConfiguration.setConfiguration(sharedSessionReplayConfiguration)
        AgentConfiguration.getInstance().sessionReplayConfiguration.isEnabled = false
        AgentConfiguration.getInstance().applicationToken = sharedApplicationToken
        NewRelic.started = wasStarted
        SessionReplayConfigListenerTestSupport.reset()
        if (exitReportingWasEnabled) FeatureFlag.enableFeature(FeatureFlag.ApplicationExitReporting)
        StatsEngine.reset()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun modes() = calls.map { it["recordingMode"] }

    /** Saves a Session Replay configuration the way an earlier connect would have. */
    private fun saveSessionReplayConfiguration(configure: SessionReplayConfiguration.() -> Unit) {
        val harvestConfiguration = HarvestConfiguration.getDefaultHarvestConfiguration()
        harvestConfiguration.remote_configuration.sessionReplayConfiguration.configure()
        SavedState(spyContext.context).saveHarvestConfiguration(harvestConfiguration)
    }

    /**
     * What Agent.start() does, minus Harvest.start(). A live harvest timer would connect on its
     * own thread and publish at arbitrary points, so the tests call the harvest callbacks by hand.
     */
    private fun startAgent(): AndroidAgentImpl {
        val impl = AndroidAgentImpl(spyContext.context, agentConfiguration)
        agent = impl
        Agent.setImpl(impl)
        impl.initialize()
        return impl
    }

    /** Starts the agent, then forgets what boot reported so a test only sees its own trigger. */
    private fun startedAgent(): AndroidAgentImpl {
        val impl = startAgent()
        SessionReplay.addConfigListener(listener)
        idle()
        calls.clear()
        return impl
    }

    private fun savedConfiguration(impl: AndroidAgentImpl): SessionReplayConfiguration =
        impl.savedState.harvestConfiguration.remote_configuration.sessionReplayConfiguration

    /** A sampling rate of 0 makes the session sample to OFF, so no recorder has to start. */
    private fun SessionReplayConfiguration.sampleToOff() {
        isEnabled = true
        samplingRate = 0.0
        errorSamplingRate = 0.0
    }

    private fun SessionReplayConfiguration.sampleToFull() {
        isEnabled = true
        samplingRate = 100.0
        errorSamplingRate = 100.0
    }

    /** Applies a saved configuration that samples every session to FULL, then forgets the notification. */
    private fun AndroidAgentImpl.configureToSampleFull() {
        savedConfiguration(this).sampleToFull()
        onHarvestConfigurationChanged()
        idle()
        calls.clear()
    }

    private fun restartSessionInTheBackground(impl: AndroidAgentImpl) {
        val original = ApplicationStateMonitor.getInstance()
        ApplicationStateMonitor.setInstance(object : ApplicationStateMonitor() {
            init {
                foregrounded.set(false)
            }
        })
        try {
            impl.onSessionRestarted()
            idle()
        } finally {
            ApplicationStateMonitor.setInstance(original)
        }
    }

    @Test
    fun aSavedConfigurationIsReportedAtBootToAListenerRegisteredBeforeStart() {
        saveSessionReplayConfiguration { sampleToOff() }
        SessionReplay.addConfigListener(listener)

        startAgent()
        idle()

        assertEquals(listOf("off"), modes())
        assertEquals(true, calls[0]["enabled"])
        assertEquals(
            setOf(
                "enabled", "mode", "recordingMode", "maskApplicationText", "maskUserInputText",
                "maskAllImages", "maskAllUserTouches",
            ),
            calls[0].keys
        )
    }

    @Test
    fun aSavedConfigurationIsReplayedToAListenerRegisteredAfterStart() {
        saveSessionReplayConfiguration { sampleToOff() }
        startAgent()
        idle()

        SessionReplay.addConfigListener(listener)
        idle()

        assertEquals(listOf("off"), modes())
        assertEquals(true, calls[0]["enabled"])
    }

    @Test
    fun aSavedDisabledConfigurationIsReportedAtBoot() {
        saveSessionReplayConfiguration { isEnabled = false }
        SessionReplay.addConfigListener(listener)

        startAgent()
        idle()

        assertEquals(listOf("off"), modes())
        assertEquals(offShape, calls[0])
    }

    @Test
    fun noSavedConfigurationMeansNothingIsReportedAtBoot() {
        SessionReplay.addConfigListener(listener)

        startAgent()
        idle()

        assertTrue(calls.isEmpty())
    }

    @Test
    fun harvestConnectReportsADisabledConfiguration() {
        val impl = startedAgent()
        savedConfiguration(impl).setMaskAllImages(false) // what the connect response resolved
        assertFalse(savedConfiguration(impl).isEnabled)

        impl.onHarvestConnected()
        idle()

        assertEquals(listOf(offShape), calls)
        assertNull("a disabled configuration does not initialize session replay", SessionReplay.getCurrentMode())
    }

    @Test
    fun harvestConnectReportsTheConfigurationAfterItWasUpdated() {
        val impl = startedAgent()
        assertFalse(agentConfiguration.sessionReplayConfiguration.isEnabled)
        savedConfiguration(impl).apply {
            sampleToOff()
            setMaskAllImages(false) // what the connect response resolved
        }

        impl.onHarvestConnected()
        idle()

        // the agent configuration was disabled before the connect, so enabled == true can only
        // come from the configuration updateConfiguration produced
        assertEquals(listOf("off"), modes())
        assertEquals(true, calls[0]["enabled"])
        assertEquals("must be the configuration after updateConfiguration ran", false, calls[0]["maskAllImages"])
    }

    @Test
    fun aConfigurationChangeIsReported() {
        val impl = startedAgent()
        savedConfiguration(impl).apply {
            sampleToOff()
            setMaskAllUserTouches(true)
        }

        impl.onHarvestConfigurationChanged()
        idle()

        assertEquals(listOf("off"), modes())
        assertEquals(true, calls[0]["maskAllUserTouches"])
    }

    @Test
    fun aNewSessionReportsItsSamplingResult() {
        val impl = startedAgent()
        savedConfiguration(impl).sampleToOff()
        impl.onHarvestConfigurationChanged() // applies it to the agent configuration
        idle()
        calls.clear()

        impl.onSessionRestarted()
        idle()

        assertEquals(listOf("off"), modes())
        assertEquals(true, calls[0]["enabled"])
    }

    @Test
    fun aNewSessionIsReportedEvenWhenSessionReplayIsDisabled() {
        val impl = startedAgent()

        impl.onSessionRestarted()
        idle()

        assertEquals(listOf("off"), modes())
        assertEquals(offShape, calls[0])
    }

    @Test
    fun aNewSessionStartedInTheForegroundReportsTheSampledMode() {
        val impl = startedAgent()
        impl.configureToSampleFull()

        impl.onSessionRestarted()
        idle()

        assertEquals(listOf("full"), modes())
        assertEquals(true, calls[0]["enabled"])
    }

    @Test
    fun aNewSessionStartedInTheBackgroundIsReportedAsOff() {
        val impl = startedAgent()
        impl.configureToSampleFull()

        restartSessionInTheBackground(impl)

        assertEquals("the recorder was skipped, so nothing is recording", listOf("off"), modes())
    }

    private fun startRecording(mode: SessionReplayMode) {
        val configuration = AgentConfiguration.getInstance()
        configuration.sessionReplayConfiguration.isEnabled = true
        val application = ApplicationProvider.getApplicationContext<Application>()
        SessionReplay.initialize(application, Handler(Looper.getMainLooper()), configuration, mode)
    }

    @Test
    fun pausingThroughTheAgentNotifiesOnceAndPausingAgainDoesNot() {
        startedAgent()
        startRecording(SessionReplayMode.FULL)

        assertTrue(AndroidAgentImpl.pauseReplay())
        assertFalse(AndroidAgentImpl.pauseReplay())
        idle()

        assertEquals(listOf("off"), modes())
    }

    @Test
    fun recordingFromErrorModeNotifiesFullOnce() {
        startedAgent()
        startRecording(SessionReplayMode.ERROR)

        assertTrue(AndroidAgentImpl.recordReplay())
        idle()

        assertEquals(listOf("full"), modes())
    }

    @Test
    fun recordingWhenAlreadyFullDoesNotNotify() {
        startedAgent()
        startRecording(SessionReplayMode.FULL)

        assertTrue(AndroidAgentImpl.recordReplay())
        idle()

        assertTrue(calls.isEmpty())
    }

    @Test
    fun recordingWhileDisabledDoesNotNotify() {
        startedAgent()

        assertFalse(AndroidAgentImpl.recordReplay())
        idle()

        assertTrue(calls.isEmpty())
    }

    @Test
    fun recordingFromOffNotifiesFullOnce() {
        startedAgent()
        startRecording(SessionReplayMode.OFF)

        assertTrue(AndroidAgentImpl.recordReplay())
        idle()

        assertEquals(listOf("full"), modes())
    }

    @Test
    fun recordingFromABackgroundSkippedSessionReportsWhatIsActuallyRecording() {
        // The process's only session was background-skipped, so no mode manager was ever created.
        val impl = startedAgent()
        impl.configureToSampleFull()
        restartSessionInTheBackground(impl)
        calls.clear()
        AgentConfiguration.getInstance().sessionReplayConfiguration.isEnabled = true

        val started = AndroidAgentImpl.recordReplay()
        idle()

        // Documents the known gap; expected to change if the gap is closed.
        assertFalse("observed: recordReplay() fails without a mode manager", started)
        assertTrue("observed: a failed recordReplay() does not notify", calls.isEmpty())
    }

    @Test
    fun recordingAfterABackgroundSkippedSessionThatFollowedAForegroundOneReportsOff() {
        val impl = startedAgent()
        impl.configureToSampleFull()
        impl.onSessionRestarted() // a foreground session leaves the mode manager singleton behind
        restartSessionInTheBackground(impl)
        calls.clear()
        AgentConfiguration.getInstance().sessionReplayConfiguration.isEnabled = true

        val started = AndroidAgentImpl.recordReplay()
        idle()

        // Documents the known gap; expected to change if the gap is closed.
        assertTrue("observed: recordReplay() reports success", started)
        assertEquals("observed: reported as off, since SessionReplay.initialize() never ran", listOf("off"), modes())
    }

    @Test
    fun disablingTheConfigurationWhileRecordingReportsOffAlthoughTheModeManagerStillHoldsAMode() {
        val impl = startedAgent()
        impl.configureToSampleFull()
        startRecording(SessionReplayMode.FULL)
        idle()
        calls.clear()
        savedConfiguration(impl).isEnabled = false // a later harvest disables replay

        impl.onHarvestConfigurationChanged()
        idle()
        assertEquals(listOf(offShape), calls)
        assertNotNull("nothing resets the mode when replay is disabled", SessionReplay.getCurrentMode())

        impl.onSessionRestarted()
        idle()
        assertEquals(listOf(offShape, offShape), calls)
        assertNotNull("a disabled configuration does not deinitialize either", SessionReplay.getCurrentMode())
    }

    @Test
    fun disablingTheConfigurationWhileRecordingThenConnectingReportsOff() {
        val impl = startedAgent()
        impl.configureToSampleFull()
        startRecording(SessionReplayMode.FULL)
        idle()
        calls.clear()
        savedConfiguration(impl).isEnabled = false // what the connect response resolved

        impl.onHarvestConnected()
        idle()

        assertEquals(listOf(offShape), calls)
        assertNotNull("nothing resets the mode when replay is disabled", SessionReplay.getCurrentMode())
    }

    /**
     * NewRelic.start() builds the agent on the shared AgentConfiguration, which is what
     * NewRelic.getSessionReplayConfiguration() reads, so these tests do the same.
     */
    private fun startedAgentOnTheSharedConfiguration(): AndroidAgentImpl {
        agentConfiguration = AgentConfiguration.getInstance().apply {
            applicationToken = "ab20dfe5-96d2-4c6d-b975-3fe9d8778dfc"
        }
        val impl = startedAgent()
        NewRelic.started = true
        return impl
    }

    @Test
    fun theGetterAgreesWithTheLastNotificationWhileRecording() {
        val impl = startedAgentOnTheSharedConfiguration()
        impl.configureToSampleFull()
        startRecording(SessionReplayMode.FULL)
        savedConfiguration(impl).setMaskAllUserTouches(true)

        impl.onHarvestConfigurationChanged()
        idle()

        assertEquals("full", calls.last()["recordingMode"])
        assertEquals(true, calls.last()["maskAllUserTouches"])
        assertEquals(calls.last(), NewRelic.getSessionReplayConfiguration())
    }

    @Test
    fun theGetterAgreesWithTheLastNotificationOnceDisabled() {
        val impl = startedAgentOnTheSharedConfiguration()
        impl.configureToSampleFull()
        startRecording(SessionReplayMode.FULL)
        savedConfiguration(impl).isEnabled = false

        impl.onHarvestConfigurationChanged()
        idle()

        assertEquals(offShape, calls.last())
        assertEquals(calls.last(), NewRelic.getSessionReplayConfiguration())
    }

    // ---- session reset (NR-645454) ----

    private val resets = mutableListOf<Pair<String, Map<String, Any>>>()
    private val order = mutableListOf<String>()
    private val resetListener = SessionResetListener { sessionId, configuration ->
        resets.add(sessionId to configuration)
        order.add("reset")
    }
    private val orderedConfigListener = SessionReplayConfigListener { order.add("config") }

    /** The session id the notifier reads is the shared AgentConfiguration's, so the agent must use it. */
    private fun useTheSharedConfiguration() {
        agentConfiguration = AgentConfiguration.getInstance().apply {
            applicationToken = "ab20dfe5-96d2-4c6d-b975-3fe9d8778dfc"
        }
    }

    /** Starts the agent on the shared configuration with both listener kinds, then forgets what boot reported. */
    private fun startedAgentListeningForResets(): AndroidAgentImpl {
        useTheSharedConfiguration()
        val impl = startedAgent()
        NewRelic.started = true
        SessionReplay.addSessionResetListener(resetListener)
        SessionReplay.addConfigListener(orderedConfigListener)
        idle()
        resets.clear()
        order.clear()
        return impl
    }

    @Test
    fun theFirstConfigurationOfASessionAnnouncesTheSessionBeforeIt() {
        val impl = startedAgentListeningForResets()

        impl.onHarvestConnected() // the connect response resolves replay as disabled
        idle()

        assertEquals(listOf("reset", "config"), order)
        assertEquals(1, resets.size)
        assertEquals(agentConfiguration.sessionID, resets[0].first)
        assertEquals(offShape, resets[0].second)
    }

    @Test
    fun aReconnectInTheSameSessionDoesNotAnnounceAgain() {
        val impl = startedAgentListeningForResets()
        impl.onHarvestConnected()
        idle()
        order.clear()

        impl.onHarvestConnected()
        impl.onHarvestConfigurationChanged()
        idle()

        assertEquals("the session was announced once", 1, resets.size)
        assertEquals(listOf("config", "config"), order)
    }

    @Test
    fun theFourHourLimitAndSetUserIdAnnounceTheNewSession() {
        // both end in Harvest.notifySessionRestarted(), which calls onSessionRestarted() after the new id exists
        val impl = startedAgentListeningForResets()
        impl.onHarvestConnected()
        idle()
        val firstSession = agentConfiguration.sessionID

        agentConfiguration.provideSessionId()
        impl.onSessionRestarted()
        idle()

        assertEquals(2, resets.size)
        assertEquals(firstSession, resets[0].first)
        assertNotEquals(firstSession, resets[1].first)
        assertEquals(agentConfiguration.sessionID, resets[1].first)
        assertEquals(listOf("reset", "config", "reset", "config"), order)
    }

    @Test
    fun aNewSessionWhoseRecorderIsSkippedInTheBackgroundAnnouncesTheOffConfiguration() {
        val impl = startedAgentListeningForResets()
        impl.configureToSampleFull() // announces the first session
        resets.clear()
        order.clear()

        agentConfiguration.provideSessionId()
        restartSessionInTheBackground(impl)

        assertEquals(1, resets.size)
        assertEquals(agentConfiguration.sessionID, resets[0].first)
        assertEquals("off", resets[0].second["recordingMode"])
        assertEquals(listOf("reset", "config"), order)
    }

    @Test
    fun aSavedConfigurationAnnouncesTheSessionAtBoot() {
        saveSessionReplayConfiguration { sampleToOff() }
        useTheSharedConfiguration()
        SessionReplay.addSessionResetListener(resetListener)
        SessionReplay.addConfigListener(orderedConfigListener)

        startAgent()
        idle()

        assertEquals(listOf("reset", "config"), order)
        assertEquals(agentConfiguration.sessionID, resets[0].first)
        assertEquals("off", resets[0].second["recordingMode"])
    }

    @Test
    fun returningFromTheBackgroundIntoANewSessionAnnouncesIt() {
        saveSessionReplayConfiguration { sampleToOff() }
        useTheSharedConfiguration()
        SessionReplay.addSessionResetListener(resetListener)
        val impl = startAgent()
        idle()
        val firstSession = resets.single().first

        // what the foreground does: stop() when the app left, then start(), which initializes again
        impl.stop(false)
        impl.initialize()
        idle()

        assertEquals(2, resets.size)
        assertEquals(firstSession, resets[0].first)
        assertNotEquals(firstSession, resets[1].first)
        assertEquals(agentConfiguration.sessionID, resets[1].first)
    }

    @Test
    fun aThrowingResetListenerDoesNotBreakTheAgentOrTheOtherListeners() {
        SessionReplay.addSessionResetListener(SessionResetListener { _, _ -> throw IllegalStateException("listener bug") })
        val impl = startedAgentListeningForResets()

        impl.onHarvestConnected()
        idle() // must not throw

        assertEquals(1, resets.size)
        assertEquals(listOf("reset", "config"), order)
    }

    @Test
    fun theResetConfigurationEqualsTheGetterAfterTheNewSessionIsSampled() {
        val impl = startedAgentListeningForResets()
        impl.configureToSampleFull()
        resets.clear()

        agentConfiguration.provideSessionId()
        impl.onSessionRestarted()
        idle()

        assertEquals(NewRelic.getSessionReplayConfiguration(), resets.single().second)
        assertEquals("full", resets.single().second["recordingMode"])
    }
}
