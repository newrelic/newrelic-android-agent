/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android;

import static com.newrelic.agent.android.analytics.AnalyticsAttribute.ACTION_TYPE_ATTRIBUTE;
import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.res.Resources;

import com.newrelic.agent.android.analytics.AnalyticsAttribute;
import com.newrelic.agent.android.analytics.AnalyticsControllerImpl;
import com.newrelic.agent.android.analytics.AnalyticsEvent;
import com.newrelic.agent.android.analytics.AnalyticsEventCategory;
import com.newrelic.agent.android.analytics.AnalyticsEventStore;
import com.newrelic.agent.android.analytics.EventManager;
import com.newrelic.agent.android.background.ApplicationStateEvent;
import com.newrelic.agent.android.background.ApplicationStateMonitor;
import com.newrelic.agent.android.distributedtracing.UserActionType;
import com.newrelic.agent.android.harvest.ApplicationInformation;
import com.newrelic.agent.android.harvest.ConnectInformation;
import com.newrelic.agent.android.harvest.DeviceInformation;
import com.newrelic.agent.android.harvest.EnvironmentInformation;
import com.newrelic.agent.android.harvest.Harvest;
import com.newrelic.agent.android.harvest.HarvestAdapter;
import com.newrelic.agent.android.harvest.HarvestTimer;
import com.newrelic.agent.android.harvest.Harvester;
import com.newrelic.agent.android.harvest.MachineMeasurements;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.logging.ConsoleAgentLog;
import com.newrelic.agent.android.logging.DefaultAgentLog;
import com.newrelic.agent.android.logging.ForwardingAgentLog;
import com.newrelic.agent.android.logging.LogLevel;
import com.newrelic.agent.android.logging.LogReportingConfiguration;
import com.newrelic.agent.android.metric.Metric;
import com.newrelic.agent.android.metric.MetricNames;
import com.newrelic.agent.android.metric.MetricStore;
import com.newrelic.agent.android.sessionReplay.SessionReplay;
import com.newrelic.agent.android.sessionReplay.SessionReplayConfiguration;
import com.newrelic.agent.android.stats.StatsEngine;
import com.newrelic.agent.android.test.mock.Providers;
import com.newrelic.agent.android.tracing.TraceMachine;

import com.newrelic.agent.android.sample.Sampler;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Ignore;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.robolectric.RobolectricTestRunner;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
public class AndroidAgentImplTest {

    private final static String ENABLED_APP_TOKEN_PROD = "AA9a2d52a0ed09d8ca54e6317d9c92074f2e9b307b";

    private SpyContext spyContext;
    private AndroidAgentImpl agentImpl;
    private AgentConfiguration agentConfig;
    private final int duration = 1000;
    private AnalyticsEventStore eventStore;

    @BeforeClass
    public static void classSetUp() throws Exception {
        AgentLogManager.setAgentLog(new ConsoleAgentLog());
    }

    @Before
    public void setUp() throws Exception {
        Sampler.setMemoryInfoProvider(memoryInfo -> memoryInfo.dalvikPss = SpyContext.APP_MEMORY);
        spyContext = new SpyContext();
        agentConfig = new AgentConfiguration();
        agentConfig.setApplicationToken(ENABLED_APP_TOKEN_PROD);
    }

    @Before
    public void setUpAgent() throws Exception {
        agentImpl = new AndroidAgentImpl(spyContext.getContext(), agentConfig);
        Agent.setImpl(agentImpl);

        ApplicationInformation appInfo = Providers.provideApplicationInformation();
        DeviceInformation devInfo = Providers.provideDeviceInformation();

        // By default, SavedState is created as clone's of the app's ConnectInformation
        SavedState savedState = spy(agentImpl.getSavedState());
        ConnectInformation savedConnInfo = new ConnectInformation(appInfo, devInfo);
        when(savedState.getConnectionToken()).thenReturn(String.valueOf(agentConfig.getApplicationToken().hashCode()));
        when(savedState.getConnectInformation()).thenReturn(savedConnInfo);
        agentImpl.setSavedState(savedState);
        agentImpl.getSavedState().clear();
    }

    @After
    public void tearDown() throws Exception {
        Sampler.resetMemoryInfoProvider();
        Agent.stop();
        Agent.setBuildId(null);
        FeatureFlag.disableFeature(FeatureFlag.BackgroundReporting);
        setForegrounded(true);
    }

    @Test
    public void testUpdateSavedConnectInformation() throws Exception {
        agentStart();

        final ConnectInformation newConnectInformation = new ConnectInformation(
                agentImpl.getApplicationInformation(), agentImpl.getDeviceInformation());
        Assert.assertTrue("New connection info should be equal",
                newConnectInformation.equals(agentImpl.getSavedState().getConnectInformation()));
        Assert.assertFalse("Equal connectionInfo should not update config", agentImpl.updateSavedConnectInformation());
    }

    @Test
    public void testUpdateSavedConnectAppInformation() throws Exception {
        agentStart();
        agentImpl.getApplicationInformation().setAppVersion("1.2");
        Assert.assertFalse("New app info should not be equal",
                agentImpl.getSavedState().getConnectInformation().getApplicationInformation().equals(agentImpl.getDeviceInformation()));
        Assert.assertTrue("Should update connection info on app info change", agentImpl.updateSavedConnectInformation());
    }

    @Test
    public void testUpdateSavedConnectDeviceInformation() throws Exception {
        agentStart();

        agentImpl.getDeviceInformation().setDeviceId("newid");
        Assert.assertFalse("New device info should not be equal",
                agentImpl.getSavedState().getConnectInformation().getDeviceInformation().equals(agentImpl.getDeviceInformation()));
        Assert.assertTrue("Should update connection info on device info change", agentImpl.updateSavedConnectInformation());
    }

    @Test
    public void testBuildIdResolvedFromGeneratedResource() throws Exception {
        Context contextSpy = spyContext.getContext();
        Resources resourcesSpy = spy(contextSpy.getResources());
        // Evaluate this ahead of the stubbing calls below - calling a method on the contextSpy
        // mock as an inline argument while resourcesSpy's stub is mid-setup confuses Mockito's
        // stubbing tracker (UnfinishedStubbingException, hint #3: "stubbing the behaviour of
        // another mock inside before 'thenReturn' instruction is completed").
        String packageName = contextSpy.getPackageName();

        doReturn(resourcesSpy).when(contextSpy).getResources();
        doReturn(4242).when(resourcesSpy).getIdentifier("com_newrelic_android_buildId", "string", packageName);
        doReturn("resource-provided-build-id").when(resourcesSpy).getString(4242);

        new AndroidAgentImpl(contextSpy, agentConfig);

        Assert.assertEquals("resource-provided-build-id", Agent.getBuildId());
    }

    @Test
    public void testBuildIdFallsBackWhenResourceMissing() throws Exception {
        // spyContext's real Robolectric resources have no matching entry, so getIdentifier()
        // returns 0 and Agent.setBuildId() is never called - Agent.getBuildId() falls back to
        // its existing NewRelicConfig reflection path (which finds nothing on this module's
        // test classpath and returns "").
        new AndroidAgentImpl(spyContext.getContext(), agentConfig);

        Assert.assertEquals("", Agent.getBuildId());
    }

    @Test
    public void testShouldGenerateValidSessionDuration() throws Exception {
        class TestHarvestListener extends HarvestAdapter {
            public Metric sessionDurationMetric;

            @Override
            public void onHarvestBefore() {
                // Force StatsEngine to produce its Metrics, which should contain Session/Duration.
                StatsEngine.get().onHarvest();

                // StatsEngine queues its metrics. Run the queue to ensure they have been processed.
                TaskQueue.synchronousDequeue();

                MachineMeasurements metrics = Harvest.getInstance().getHarvestData().getMetrics();
                MetricStore store = metrics.getMetrics();
                sessionDurationMetric = store.get("Session/Duration");
            }
        }

        TestHarvestListener harvestListener = new TestHarvestListener();

        agentStart();
        Thread.sleep(duration);
        Harvest.addHarvestListener(harvestListener);
        Agent.stop();

        Assert.assertNotNull("Should contain duration metric", harvestListener.sessionDurationMetric);
        Assert.assertNotEquals("Duration should be non-zero", 0, harvestListener.sessionDurationMetric.getTotal(), 0);
    }

    @Test
    public void testShouldGenerateMetricsOnUpgrade() throws Exception {
        class TestHarvestListener extends HarvestAdapter {
            public Metric metric;

            @Override
            public void onHarvestBefore() {
                StatsEngine.get().onHarvest();
                TaskQueue.synchronousDequeue();
                MachineMeasurements metrics = Harvest.getInstance().getHarvestData().getMetrics();
                MetricStore store = metrics.getMetrics();
                metric = store.get(MetricNames.MOBILE_APP_UPGRADE);
            }
        }

        TestHarvestListener harvestListener = new TestHarvestListener();

        agentImpl.getApplicationInformation().setAppVersion("2.0");
        agentImpl.getApplicationInformation().setVersionCode(agentImpl.getApplicationInformation().getVersionCode() + 1);

        agentStart();
        Harvest.addHarvestListener(harvestListener);
        Assert.assertTrue("Should update Connection info on app version change", agentImpl.updateSavedConnectInformation());
        Thread.sleep(duration);
        Agent.stop();

        // Check that the upgrade metric exists
        Assert.assertNotNull("Should contain app upgrade metric", harvestListener.metric);
        Assert.assertNotNull("Should contain upgradeFrom attribute",
                AnalyticsControllerImpl.getInstance().getAttribute(AnalyticsAttribute.APP_UPGRADE_ATTRIBUTE));

        // Next, check that the 'upgradeFrom' attribute has been created and is the correct value
        Assert.assertFalse("Should contain upgradeFrom attribute",
                AnalyticsControllerImpl.getInstance().getAttribute(AnalyticsAttribute.APP_UPGRADE_ATTRIBUTE).getStringValue().isEmpty());
    }

    @Test
    @SuppressWarnings("deprecation")
    public void shouldNotPermitAnalyticsIfAgentNotRunning() throws Exception {
        Map<String, Object> attrs = new HashMap<String, Object>();
        attrs.put("string", "String");
        attrs.put("float", 99f);
        attrs.put("boolean", false);

        Assert.assertFalse("Should not allow analytics before agent is running", NewRelic.setAttribute("DeviceId", -1));

        agentStart();
        Thread.sleep(duration);
        Agent.stop();

        Assert.assertFalse("Should not allow setAttribute(String) calls when agent is not running", NewRelic.setAttribute("attrString", "value"));
        Assert.assertFalse("Should not allow setAttribute(float) calls when agent is not running", NewRelic.setAttribute("attrFloat", 1.0f));
        Assert.assertFalse("Should not allow setAttribute(boolean) calls when agent is not running", NewRelic.setAttribute("attrBoolean", true));
        Assert.assertFalse("Should not allow incrementAttribute calls when agent is not running", NewRelic.incrementAttribute("attrIncr"));
        Assert.assertFalse("Should not allow incrementAttribute(float) calls when agent is not running", NewRelic.incrementAttribute("attrIncrFloat", -1.0f));
        Assert.assertFalse("Should not allow removeAttribute() calls when agent is not running", NewRelic.removeAttribute("attr"));
        Assert.assertFalse("Should not allow removeAllAttributes() calls when agent is not running", NewRelic.removeAllAttributes());
    }

    @Test
    public void shouldGenerateNewSessionIdWhenAgentStarted() throws Exception {
        String sessionId = agentConfig.getSessionID();
        Assert.assertNotNull("Should provide default session ID", sessionId);

        agentStart();
        Assert.assertNotEquals("Agent start should provide new session ID", sessionId, agentConfig.getSessionID());
        Agent.stop();

        sessionId = agentConfig.getSessionID();
        agentStart();
        Assert.assertNotEquals("Agent start should provide new session ID", sessionId, agentConfig.getSessionID());
        Agent.stop();
    }

    @Test
    public void shouldGenerateNewSessionIdUIVisibilityChanges() throws Exception {
        String sessionId = agentConfig.getSessionID();
        Assert.assertNotNull("Should provide default session ID", sessionId);

        ApplicationStateMonitor.getInstance().activityStopped();
        Thread.sleep(1000);
        Assert.assertTrue("Agent should be in background", ApplicationStateMonitor.isAppInBackground());

        ApplicationStateMonitor.getInstance().activityStarted();
        Thread.sleep(1000);
        Assert.assertFalse("Agent should be in foreground", ApplicationStateMonitor.isAppInBackground());

        Assert.assertNotEquals("Agent should provide new session ID when foregrounded", sessionId, agentConfig.getSessionID());
    }

    @Test
    public void doNotPreserveStateBetweenSessions() throws Exception {
        Agent.start();
        ApplicationStateMonitor.getInstance().activityStarted();
        Thread.sleep(1000);
        NewRelic.startInteraction("Interaction");
        Thread.sleep(3000);
        Assert.assertTrue("Activity History should contain 1 item", TraceMachine.getActivityHistory().size() == 1);
        Agent.start();
        Assert.assertFalse("Activity History should be empty", TraceMachine.getActivityHistory().size() > 0);
        Agent.stop();
    }

    @Test
    public void testEnvironmentInformation() throws Exception {
        EnvironmentInformation environmentInformation = agentImpl.getEnvironmentInformation();
        Assert.assertEquals(environmentInformation.getNetworkStatus(), agentImpl.getNetworkCarrier());
        Assert.assertEquals(environmentInformation.getNetworkWanType(), agentImpl.getNetworkWanType());
        Assert.assertTrue((environmentInformation.getDiskAvailable()[0] == 0) && (environmentInformation.getDiskAvailable()[1] == 0));
        Assert.assertEquals(environmentInformation.getMemoryUsage(), (int) (SpyContext.APP_MEMORY / 1024));
        Assert.assertEquals(environmentInformation.getOrientation(), 1);
    }

    @Test
    public void testEnvironmentInformationWithValidMemorySample() throws Exception {
        // Test the normal happy path where memory sampling works correctly
        com.newrelic.agent.android.sample.Sampler.init(spyContext.getContext());

        EnvironmentInformation environmentInformation = agentImpl.getEnvironmentInformation();

        Assert.assertNotNull("Environment information should not be null", environmentInformation);
        // Memory usage should be set to the actual sampled value (not 0)
        Assert.assertTrue("Memory usage should be greater than 0 when sample is valid",
                environmentInformation.getMemoryUsage() > 0);
        Assert.assertEquals("Memory usage should match expected value",
                (int) (SpyContext.APP_MEMORY / 1024), environmentInformation.getMemoryUsage());
    }

    @Test
    public void sampleMemoryAsyncReportsOnADaemonBackgroundThread() throws Exception {
        final CountDownLatch reported = new CountDownLatch(1);
        final AtomicReference<Thread> callbackThread = new AtomicReference<>();
        final AtomicReference<Double> reportedMb = new AtomicReference<>();

        agentImpl.sampleMemoryAsync(memoryUsageMb -> {
            callbackThread.set(Thread.currentThread());
            reportedMb.set(memoryUsageMb);
            reported.countDown();
        });

        Assert.assertTrue("Should report a sample", reported.await(2, TimeUnit.SECONDS));
        Assert.assertNotSame("Should not run on the calling thread", Thread.currentThread(), callbackThread.get());
        Assert.assertTrue("Should run on a daemon thread", callbackThread.get().isDaemon());
        Assert.assertEquals((double) (SpyContext.APP_MEMORY / 1024), reportedMb.get(), 0.0);
    }

    @Test
    public void sampleMemoryAsyncReusesOneThread() throws Exception {
        final CountDownLatch reported = new CountDownLatch(2);
        final Set<Thread> threads = Collections.synchronizedSet(new HashSet<Thread>());

        for (int i = 0; i < 2; i++) {
            agentImpl.sampleMemoryAsync(memoryUsageMb -> {
                threads.add(Thread.currentThread());
                reported.countDown();
            });
        }

        Assert.assertTrue("Should report both samples", reported.await(2, TimeUnit.SECONDS));
        Assert.assertEquals("Should not create a thread per call", 1, threads.size());
    }

    @Test
    public void sampleMemoryAsyncSkipsTheCallbackWhenTheSampleIsInvalid() throws Exception {
        final AtomicInteger callbacks = new AtomicInteger();

        // The provider is read when the queued task runs, so wait for each task to have used its
        // provider before installing the next one.
        sampleWith(memoryInfo -> {
            throw new IllegalStateException("smaps unavailable");
        }, memoryUsageMb -> callbacks.incrementAndGet());

        sampleWith(memoryInfo -> memoryInfo.dalvikPss = -1, memoryUsageMb -> callbacks.incrementAndGet());

        // a valid sample queued behind them proves the earlier ones have finished
        final CountDownLatch reported = new CountDownLatch(1);
        Sampler.setMemoryInfoProvider(memoryInfo -> memoryInfo.dalvikPss = 2048);
        agentImpl.sampleMemoryAsync(memoryUsageMb -> {
            callbacks.incrementAndGet();
            reported.countDown();
        });

        Assert.assertTrue(reported.await(2, TimeUnit.SECONDS));
        Assert.assertEquals("Only the valid sample should be reported", 1, callbacks.get());
    }

    private void sampleWith(Sampler.MemoryInfoProvider provider, AgentImpl.MemorySampleCallback callback) throws InterruptedException {
        final CountDownLatch providerUsed = new CountDownLatch(1);

        Sampler.setMemoryInfoProvider(memoryInfo -> {
            providerUsed.countDown();
            provider.populateMemoryInfo(memoryInfo);
        });
        agentImpl.sampleMemoryAsync(callback);

        Assert.assertTrue("Should have taken a sample", providerUsed.await(2, TimeUnit.SECONDS));
    }

    @Test
    public void getEnvironmentInformationStaysBoundedWhenMemorySamplingHangs() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        Sampler.setMemoryInfoProvider(memoryInfo -> {
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        });

        try {
            final long start = System.nanoTime();
            final EnvironmentInformation environmentInformation = agentImpl.getEnvironmentInformation();
            final long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            Assert.assertEquals("Should report 0 when the sample times out", 0, environmentInformation.getMemoryUsage());
            Assert.assertTrue("Should give up after about 100 ms, took " + elapsedMs, elapsedMs < 1000);
        } finally {
            release.countDown();
        }
    }

    @Test
    public void applicationBackgrounded_withBackgroundReportingEnabled_doesNotStartSessionReplay() throws Exception {
        // NR-614098: a session that begins while the app is backgrounded can never capture a
        // frame (no resumed Activity, no window). The BackgroundReporting bootstrap must not set
        // hasReplay or spin up Session Replay for it.
        FeatureFlag.enableFeature(FeatureFlag.BackgroundReporting);
        enableSessionReplayDeterministically();

        agentStart();
        setForegrounded(false);

        agentImpl.applicationBackgrounded(new ApplicationStateEvent(ApplicationStateMonitor.getInstance()));

        Assert.assertNull("hasReplay must not be set for a background-only session",
                AnalyticsControllerImpl.getInstance().getAttribute(AnalyticsAttribute.SESSION_REPLAY_ENABLED));
        Assert.assertFalse("Session Replay must not be recording for a background-only session",
                SessionReplay.isReplayRecording());
    }

    @Test
    public void applicationForegrounded_afterBackgroundOnlySession_reinitializesSessionReplay() throws Exception {
        FeatureFlag.enableFeature(FeatureFlag.BackgroundReporting);
        enableSessionReplayDeterministically();

        agentStart();
        setForegrounded(false);
        agentImpl.applicationBackgrounded(new ApplicationStateEvent(ApplicationStateMonitor.getInstance()));

        setForegrounded(true);
        agentImpl.applicationForegrounded(new ApplicationStateEvent(ApplicationStateMonitor.getInstance()));

        Assert.assertNotNull("hasReplay must be set once the app returns to the foreground",
                AnalyticsControllerImpl.getInstance().getAttribute(AnalyticsAttribute.SESSION_REPLAY_ENABLED));
        Assert.assertTrue("Session Replay must resume recording once foregrounded",
                SessionReplay.isReplayRecording());
    }

    /**
     * Installs a Session Replay config that is enabled/100%-sampled and immune to being reset
     * back to defaults by a real (and, in this Robolectric env, always-failing) harvest-connect
     * attempt racing with the test on a background thread (AgentConfiguration.updateConfiguration
     * copies the harvest response's SessionReplayConfiguration over the live one in place).
     */
    private void enableSessionReplayDeterministically() {
        SessionReplayConfiguration srConfig = spy(agentConfig.getSessionReplayConfiguration());
        doNothing().when(srConfig).setConfiguration(any());
        srConfig.setEnabled(true);
        srConfig.setSamplingRate(100.0);
        agentConfig.setSessionReplayConfiguration(srConfig);
    }

    @Ignore
    @Test
    public void testCombinedAgentLifecycleGestures() throws Exception {
        eventStore = agentConfig.getEventStore();
        ApplicationStateMonitor.setInstance(new ApplicationStateMonitor());

        final ApplicationStateEvent e = new ApplicationStateEvent(ApplicationStateMonitor.getInstance());
        final AnalyticsControllerImpl analyticsController = AnalyticsControllerImpl.getInstance();

        agentImpl = new AndroidAgentImpl(spyContext.getContext(), agentConfig);
        Agent.setImpl(agentImpl);

        Harvest.setInstance(new Harvest() {
            @Override
            public HarvestTimer getHarvestTimer() {
                return new HarvestTimer(new Harvester()) {
                    @Override
                    public void start() {
                        super.start();
                    }
                };
            }
        });

        Collection<AnalyticsEvent> queuedEvents;
        EventManager eventManager = analyticsController.getEventManager();

        agentImpl.start();
        assertEquals("Should contain app launch user action event", eventManager.getEventsRecorded(), 1);
        queuedEvents = analyticsController.getEventManager().getQueuedEvents();
        Assert.assertNotNull("Should contain app launch event", getEventByActionType(queuedEvents, UserActionType.AppLaunch));

        // When the agent is backgrounded, a session event is created
        agentImpl.applicationBackgrounded(e);
        eventStore.clear();
        assertEquals("Should contain lifecycle user action events", eventManager.getEventsRecorded(), 3);
        queuedEvents = analyticsController.getEventManager().getQueuedEvents();
        Assert.assertNotNull("Should contain app background event", getEventByActionType(queuedEvents, UserActionType.AppBackground));
        Assert.assertNotNull("Should contain app background event", getSessionEvent(queuedEvents));

        agentImpl.applicationForegrounded(e);
        assertEquals("Should contain foreground user action events", eventManager.getEventsRecorded(), 1);
        queuedEvents = analyticsController.getEventManager().getQueuedEvents();
        Assert.assertNotNull("Should contain foreground (app launch) event", getEventByActionType(queuedEvents, UserActionType.AppLaunch));

        agentImpl.stop();
        assertEquals("Should contain lifecycle user action events", eventManager.getEventsRecorded(), 3);
        queuedEvents = analyticsController.getEventManager().getQueuedEvents();
        Assert.assertNotNull("Should contain app background event", getEventByActionType(queuedEvents, UserActionType.AppBackground));
    }


//    @Test
//    public void testCombinedAgentLifecycleGesturesWithBackGroundReporting() throws Exception {
//        eventStore = agentConfig.getEventStore();
//        ApplicationStateMonitor.setInstance(new ApplicationStateMonitor());
//
//        final ApplicationStateEvent e = new ApplicationStateEvent(ApplicationStateMonitor.getInstance());
//        final AnalyticsControllerImpl analyticsController = AnalyticsControllerImpl.getInstance();
//
//        agentImpl = new AndroidAgentImpl(spyContext.getContext(), agentConfig);
//        Agent.setImpl(agentImpl);
//
//        Harvest.setInstance(new Harvest() {
//            @Override
//            protected HarvestTimer getHarvestTimer() {
//                return new HarvestTimer(new Harvester()) {
//                    @Override
//                    public void start() {
//                        super.start();
//                    }
//                };
//            }
//        });
//
//        Collection<AnalyticsEvent> queuedEvents;
//        EventManager eventManager = analyticsController.getEventManager();
//
//        // turn the flag on
//        FeatureFlag.enableFeature(FeatureFlag.DistributedTracing);
//        FeatureFlag.enableFeature(FeatureFlag.BackgroundReporting);
//
//        agentImpl.start();
//        assertEquals("Should contain app launch user action event", eventManager.getEventsRecorded(), 1);
//        queuedEvents = analyticsController.getEventManager().getQueuedEvents();
//        Assert.assertNotNull("Should contain app launch event", getEventByActionType(queuedEvents, UserActionType.AppLaunch));
//
//        // When the agent is backgrounded, a session event is created
//        agentImpl.applicationBackgrounded(e);
//        eventStore.clear();
//        assertEquals("Should contain lifecycle user action events", eventManager.getEventsRecorded(), 1);
//        queuedEvents = analyticsController.getEventManager().getQueuedEvents();
//        Assert.assertNotNull("Should contain app AppLaunch event", getEventByActionType(queuedEvents, UserActionType.AppLaunch));
//
//        agentImpl.applicationForegrounded(e);
//        assertEquals("Should contain foreground user action events", eventManager.getEventsRecorded(), 2);
//        queuedEvents = analyticsController.getEventManager().getQueuedEvents();
//        Assert.assertNotNull("Should contain foreground (app launch) event", getEventByActionType(queuedEvents, UserActionType.AppLaunch));
//
//        agentImpl.stop();
//        assertEquals("Should contain lifecycle user action events", eventManager.getEventsRecorded(), 4);
//        queuedEvents = analyticsController.getEventManager().getQueuedEvents();
//        Assert.assertNotNull("Should contain app AppLaunch event", getEventByActionType(queuedEvents, UserActionType.AppLaunch));
//
//
//        // turn the flag back off
//        FeatureFlag.disableFeature(FeatureFlag.DistributedTracing);
//        eventManager.empty();
//        eventStore.clear();
//    }

    @Test
    public void getUUID() throws Exception {
        agentImpl.deviceInformation = null;
        String uuid = agentImpl.getUUID();
        Assert.assertFalse(uuid.isEmpty());

        agentImpl.deviceInformation = null;
        agentImpl.getSavedState().clear();
        agentConfig.setDeviceID("dead-beef-baad-f00d");
        uuid = agentImpl.getUUID();
        Assert.assertEquals(uuid, "dead-beef-baad-f00d");

        agentImpl.deviceInformation = null;
        agentImpl.getSavedState().clear();
        agentConfig.setDeviceID("");
        uuid = agentImpl.getUUID();
        Assert.assertEquals(AgentConfiguration.DEFAULT_DEVICE_UUID, uuid);

        agentImpl.getSavedState().clear();
        agentConfig.setDeviceID(null);
        uuid = agentImpl.getUUID();
        Assert.assertEquals(AgentConfiguration.DEFAULT_DEVICE_UUID, uuid);

        agentImpl.getSavedState().clear();
        agentConfig.setDeviceID("012345678901234567890123456789012345678901234567890123456789");
        uuid = agentImpl.getUUID();
        Assert.assertEquals(AgentConfiguration.DEVICE_UUID_MAX_LEN, uuid.length());
        Assert.assertTrue(StatsEngine.get().getStatsMap().containsKey(MetricNames.METRIC_UUID_TRUNCATED));
    }

    @Test
    public void testForwardingAgentLogging() throws AgentInitializationException {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        Assert.assertTrue(AgentLogManager.getAgentLog() instanceof DefaultAgentLog);

        agentConfig = Mockito.spy(agentConfig);

        LogReportingConfiguration loggingConfig = spy(agentConfig.getLogReportingConfiguration());
        Mockito.when(agentConfig.getLogReportingConfiguration()).thenReturn(loggingConfig);

        agentConfig.getLogReportingConfiguration().setLoggingEnabled(true);
        agentConfig.getLogReportingConfiguration().setLogLevel(LogLevel.INFO);
        agentImpl = new AndroidAgentImpl(spyContext.getContext(), agentConfig);
        DefaultAgentLog log = (DefaultAgentLog) AgentLogManager.getAgentLog();
        Assert.assertTrue(log.getInstance() instanceof ConsoleAgentLog);

        Mockito.when(loggingConfig.getLoggingEnabled()).thenReturn(true);
        Mockito.when(loggingConfig.isSampled()).thenReturn(true);
        agentConfig.getLogReportingConfiguration().setLogLevel(LogLevel.DEBUG);
        agentImpl = new AndroidAgentImpl(spyContext.getContext(), agentConfig);
        agentImpl.initialize();
        Assert.assertTrue(log.getInstance() instanceof ForwardingAgentLog);
    }


    @Test
    public void testShutdownHarvestIncludesFullSessionAttributes() throws Exception {
        agentStart();

        final AnalyticsControllerImpl analyticsController = AnalyticsControllerImpl.getInstance();
        final int systemAttrCountBeforeShutdown = analyticsController.getSystemAttributes().size();
        Assert.assertTrue("Agent should have system attributes after start", systemAttrCountBeforeShutdown > 1);

        final int[] systemAttrCountDuringHarvest = {-1};
        Harvest.addHarvestListener(new HarvestAdapter() {
            @Override
            public void onHarvestBefore() {
                systemAttrCountDuringHarvest[0] = analyticsController.getSystemAttributes().size();
            }
        });

        NewRelic.isShutdown = true;
        agentImpl.stop(true);
        NewRelic.isShutdown = false;

        Assert.assertTrue(
                "Shutdown harvest must include full session attributes, not just sessionDuration. Got: " + systemAttrCountDuringHarvest[0],
                systemAttrCountDuringHarvest[0] > 1);
    }

    @Test
    public void testShutdownHarvestFlushesBufferedEvents() throws Exception {
        agentStart();

        final AnalyticsControllerImpl analyticsController = AnalyticsControllerImpl.getInstance();
        final EventManager eventManager = analyticsController.getEventManager();

        // Buffer a custom event in the EventManager
        Map<String, Object> attrs = new HashMap<>();
        attrs.put("custom", "value");
        Assert.assertTrue("Custom event should be recorded",
                analyticsController.recordCustomEvent("CustomCategory", attrs));

        final int bufferedBeforeShutdown = eventManager.getQueuedEvents().size();
        Assert.assertTrue("EventManager should hold buffered events before shutdown",
                bufferedBeforeShutdown > 0);

        // Capture how many events remain in the buffer when the shutdown harvest begins.
        // clearExistingData() must NOT empty the buffer before harvestNow flushes it; otherwise
        // only session attributes are sent and the recorded events are silently dropped.
        final int[] bufferedDuringHarvest = {-1};
        Harvest.addHarvestListener(new HarvestAdapter() {
            @Override
            public void onHarvestBefore() {
                bufferedDuringHarvest[0] = eventManager.getQueuedEvents().size();
            }
        });

        NewRelic.isShutdown = true;
        agentImpl.stop(true);
        NewRelic.isShutdown = false;

        Assert.assertTrue(
                "Shutdown harvest must retain buffered events for flush, not drop them in clearExistingData(). Got: "
                        + bufferedDuringHarvest[0],
                bufferedDuringHarvest[0] >= bufferedBeforeShutdown);
    }

    private void agentStart() throws InterruptedException {
        Agent.start();
        Thread.sleep(1 * 500);
    }

    private static void setForegrounded(boolean foregrounded) throws Exception {
        Field f = ApplicationStateMonitor.class.getDeclaredField("foregrounded");
        f.setAccessible(true);
        ((AtomicBoolean) f.get(ApplicationStateMonitor.getInstance())).set(foregrounded);
    }

    private static AnalyticsEvent getEventByActionType(Collection<AnalyticsEvent> events, UserActionType actionType) {
        for (AnalyticsEvent event : events) {
            for (AnalyticsAttribute attr : event.getAttributeSet()) {
                if (attr.getName().equalsIgnoreCase(ACTION_TYPE_ATTRIBUTE) && attr.getStringValue().equalsIgnoreCase(actionType.name())) {
                    return event;
                }
            }
        }
        return null;
    }

    private static AnalyticsEvent getSessionEvent(Collection<AnalyticsEvent> events) {
        for (AnalyticsEvent event : events) {
            if (event.getCategory() == AnalyticsEventCategory.Session) {
                return event;
            }
        }
        return null;
    }

}
