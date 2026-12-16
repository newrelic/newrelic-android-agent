/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android;

import static com.newrelic.agent.android.NewRelic.agentConfiguration;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.newrelic.agent.android.agentdata.AgentDataReporter;
import com.newrelic.agent.android.analytics.AnalyticsAttribute;
import com.newrelic.agent.android.mobileview.MobileViewContext;
import com.newrelic.agent.android.analytics.AnalyticsAttributeStore;
import com.newrelic.agent.android.analytics.AnalyticsControllerImpl;
import com.newrelic.agent.android.analytics.AnalyticsEvent;
import com.newrelic.agent.android.analytics.AnalyticsEventCategory;
import com.newrelic.agent.android.analytics.EventListener;
import com.newrelic.agent.android.analytics.EventManager;
import com.newrelic.agent.android.analytics.EventManagerImpl;
import com.newrelic.agent.android.analytics.EventTransformAdapter;
import com.newrelic.agent.android.analytics.NetworkEventTransformer;
import com.newrelic.agent.android.analytics.NetworkRequestEvent;
import com.newrelic.agent.android.background.ApplicationStateEvent;
import com.newrelic.agent.android.background.ApplicationStateMonitor;
import com.newrelic.agent.android.distributedtracing.DistributedTracing;
import com.newrelic.agent.android.distributedtracing.TraceConfiguration;
import com.newrelic.agent.android.distributedtracing.TraceContext;
import com.newrelic.agent.android.distributedtracing.TraceListener;
import com.newrelic.agent.android.harvest.Harvest;
import com.newrelic.agent.android.harvest.HarvestData;
import com.newrelic.agent.android.harvest.HttpTransaction;
import com.newrelic.agent.android.harvest.HttpTransactions;
import com.newrelic.agent.android.logging.AgentLog;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.logging.ConsoleAgentLog;
import com.newrelic.agent.android.logging.LogLevel;
import com.newrelic.agent.android.logging.LogReporting;
import com.newrelic.agent.android.logging.RemoteLogger;
import com.newrelic.agent.android.measurement.consumer.CustomMetricMeasurementConsumer;
import com.newrelic.agent.android.metric.Metric;
import com.newrelic.agent.android.metric.MetricNames;
import com.newrelic.agent.android.metric.MetricUnit;
import com.newrelic.agent.android.payload.NullPayloadStore;
import com.newrelic.agent.android.payload.Payload;
import com.newrelic.agent.android.payload.PayloadController;
import com.newrelic.agent.android.rum.AppApplicationLifeCycle;
import com.newrelic.agent.android.stats.StatsEngine;
import com.newrelic.agent.android.test.mock.Providers;
import com.newrelic.agent.android.test.spy.AgentDataReporterSpy;
import com.newrelic.agent.android.tracing.Trace;
import com.newrelic.agent.android.tracing.TraceMachine;
import com.newrelic.agent.android.util.Constants;
import com.newrelic.agent.android.util.NetworkFailure;
import com.newrelic.agent.android.util.OfflineStorage;

import org.apache.http.HttpStatus;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
public class NewRelicTest {

    private NewRelic nrInstance;

    private static final String APP_TOKEN = "ab20dfe5-96d2-4c6d-b975-3fe9d8778dfc";
    private static final String APP_VERSION = "1.2.3.4";
    private static final String APP_BUILD = "1.001";
    private static final String APP_URL = "http://swear.net";
    private static final ApplicationFramework APP_FRAMEWORK = ApplicationFramework.ReactNative;
    private static final String APP_FRAMEWORK_VERSION = "9.8.7";
    private static final long ASYNC_VERIFY_TIMEOUT_MS = 2000L;

    private SpyContext spyContext;
    private AnalyticsControllerImpl analyticsController;
    private EventManager eventManager;

    @BeforeClass
    public static void classSetUp() {
        AgentLogManager.setAgentLog(new ConsoleAgentLog());
    }

    @Before
    public void removeFinalModifiers() {
        /** FIXME Field is no longer accessible in JDK 11
         Field field = Agent.class.getDeclaredField("MONO_INSTRUMENTATION_FLAG");
         field.setAccessible(true);
         Field modifiersField = Field.class.getDeclaredField("modifiers");
         modifiersField.setAccessible(true);
         modifiersField.setInt(field, field.getModifiers() & ~Modifier.FINAL);
         field.set(String.class, "YES");
         /* FIXME */
    }

    @Before
    public void setUp() {
        spyContext = new SpyContext();

        NewRelic.started = false;
        NewRelic.isShutdown = false;

        nrInstance = NewRelic.withApplicationToken(APP_TOKEN).withLogLevel(AgentLog.DEBUG);
        Assert.assertNotNull(nrInstance);

        NewRelic.enableFeature(FeatureFlag.HttpResponseBodyCapture);
        NewRelic.enableFeature(FeatureFlag.CrashReporting);
        NewRelic.enableFeature(FeatureFlag.AnalyticsEvents);
        NewRelic.enableFeature(FeatureFlag.InteractionTracing);
        NewRelic.enableFeature(FeatureFlag.DefaultInteractions);
    }

    @Before
    public void setupAnalyticsController() {
        AgentConfiguration agentConfig = new AgentConfiguration();
        agentConfig.setEnableAnalyticsEvents(true);
        agentConfig.setAnalyticsAttributeStore(new StubAnalyticsAttributeStore());

        analyticsController = AnalyticsControllerImpl.getInstance();
        AnalyticsControllerImpl.initialize(agentConfig, new NullAgentImpl());

        eventManager = analyticsController.getEventManager();
        eventManager.empty();
        eventManager.setEventListener((EventListener) eventManager);
    }

    @Before
    public void setUpHarvester() {
        TestHarvest testHarvest = new TestHarvest();
        TestHarvest.setInstance(testHarvest);
        TestHarvest.initialize(new AgentConfiguration());
        Measurements.initialize();
    }

    @Before
    public void setUpPayloadController() {
        agentConfiguration.setPayloadStore(new NullPayloadStore<Payload>());
        PayloadController.initialize(agentConfiguration);
    }

    @Before
    public void setupDistributedTracing() {
        DistributedTracing.getInstance().setConfiguration(new TraceConfiguration(Providers.provideHarvestConfiguration()));
    }

    @Before
    public void setupRemoteLogging() {
        NewRelic.disableFeature(FeatureFlag.LogReporting);

        LogReporting.setLogger(Mockito.spy(new RemoteLogger()));
        LogReporting.setLogLevel(LogLevel.DEBUG);

        agentConfiguration.getLogReportingConfiguration().setLogLevel(LogLevel.DEBUG);
        agentConfiguration.getLogReportingConfiguration().setLoggingEnabled(LogReporting.isRemoteLoggingEnabled());
    }

    @After
    public void tearDown() {
        NewRelic.disableFeature(FeatureFlag.ManualMobileViews);
        MobileViewContext.getInstance().reset();
        AnalyticsControllerImpl.shutdown();
        Measurements.shutdown();
        PayloadController.shutdown();
    }

    @Test
    public void testBuilder() {
        NewRelic instance = NewRelic.withApplicationToken(APP_TOKEN).
                usingCollectorAddress(APP_URL).
                usingCrashCollectorAddress(APP_URL).
                withLogLevel(AgentLog.DEBUG).
                withApplicationVersion(APP_VERSION).
                withApplicationBuild(APP_BUILD);

        Assert.assertEquals("Should set app token", APP_TOKEN, agentConfiguration.getApplicationToken());
        Assert.assertEquals("Should set crash collector address", APP_URL, agentConfiguration.getCrashCollectorHost());
        Assert.assertEquals("Should set crash collector address", APP_URL, agentConfiguration.getCrashCollectorHost());
        Assert.assertEquals("Should set debug agent logging", AgentLog.DEBUG, instance.logLevel);
        Assert.assertEquals("Should set app version", agentConfiguration.getCustomApplicationVersion(), APP_VERSION);
        Assert.assertEquals("Should set app build", agentConfiguration.getCustomBuildIdentifier(), APP_BUILD);
    }

    @Test
    public void testWithApplicationToken() {
        Assert.assertTrue("Should return NewRelic instance", nrInstance instanceof NewRelic);
        Assert.assertEquals("Should set app token", APP_TOKEN, agentConfiguration.getApplicationToken());
    }

    @Test
    public void testUsingCollectorAddress() {
        nrInstance.usingCollectorAddress(APP_URL);
        Assert.assertEquals("Should set collector address", APP_URL, agentConfiguration.getCollectorHost());
    }

    @Test
    public void testUsingCrashCollectorAddress() {
        nrInstance.usingCrashCollectorAddress(APP_URL);
        Assert.assertEquals("Should set crash collector address", APP_URL, agentConfiguration.getCrashCollectorHost());
    }

    @Test
    public void testWithLoggingEnabled() {
        nrInstance.withLoggingEnabled(false);
        Assert.assertFalse("Should disable logging", nrInstance.loggingEnabled);
    }

    @Test
    public void testWithLogLevel() {
        nrInstance.withLogLevel(AgentLog.AUDIT);
        Assert.assertEquals("Should set audit-level agent logging", AgentLog.AUDIT, nrInstance.logLevel);
    }

    @Test
    public void testDefaultFeatureFlag() {
        Assert.assertTrue("Should enable Http Response body capture", FeatureFlag.featureEnabled(FeatureFlag.HttpResponseBodyCapture));
        Assert.assertTrue("Should enable crash reporting", FeatureFlag.featureEnabled(FeatureFlag.CrashReporting));
        Assert.assertTrue("Should enable analytics events", FeatureFlag.featureEnabled(FeatureFlag.AnalyticsEvents));
        Assert.assertTrue("Should enable default interactions", FeatureFlag.featureEnabled(FeatureFlag.DefaultInteractions));
    }

    @Test
    public void testWithCrashReportingEnabled() {
        nrInstance.withCrashReportingEnabled(true);
        Assert.assertTrue("Should enable JIT crash reporting", FeatureFlag.featureEnabled(FeatureFlag.CrashReporting));
    }

    @Test
    public void testWithApplicationVersion() {
        nrInstance.withApplicationVersion(APP_VERSION);
        Assert.assertEquals("Should set app version", agentConfiguration.getCustomApplicationVersion(), APP_VERSION);
    }

    @Test
    public void testWithApplicationFramework() {
        nrInstance.withApplicationFramework(APP_FRAMEWORK, APP_FRAMEWORK_VERSION);
        Assert.assertEquals("Should set app framework", agentConfiguration.getApplicationFramework(), APP_FRAMEWORK);
        Assert.assertEquals("Should set app framework version", agentConfiguration.getApplicationFrameworkVersion(), APP_FRAMEWORK_VERSION);

        nrInstance.withApplicationFramework(APP_FRAMEWORK, null);
        Assert.assertEquals("Should set app framework", agentConfiguration.getApplicationFramework(), APP_FRAMEWORK);
        Assert.assertNull("Should allow optional framework version", agentConfiguration.getApplicationFrameworkVersion());

        nrInstance.withApplicationVersion("7.6.5");
        Assert.assertEquals("Should set app framework", agentConfiguration.getApplicationFramework(), APP_FRAMEWORK);
        Assert.assertNull("Should allow optional framework version", agentConfiguration.getApplicationFrameworkVersion());
    }

    @Test
    public void testWithLaunchActivityName() {
        nrInstance.withLaunchActivityName("TestActivity");
        Assert.assertEquals("TestActivity", agentConfiguration.getLaunchActivityClassName());
        Assert.assertEquals("TestActivity", AppApplicationLifeCycle.getAgentConfiguration().getLaunchActivityClassName());
    }

    @Test
    public void testEnableFeature() {
        NewRelic.enableFeature(FeatureFlag.CrashReporting);
        Assert.assertTrue("Should enable feature flag", FeatureFlag.featureEnabled(FeatureFlag.CrashReporting));
    }

    @Test
    public void testDisableFeature() {
        NewRelic.disableFeature(FeatureFlag.CrashReporting);
        Assert.assertFalse("Should disable feature flag", FeatureFlag.featureEnabled(FeatureFlag.CrashReporting));
    }

    // @Test
    public void testIsStarted() {
        Assert.assertFalse("Agent should not be started", NewRelic.isStarted());
        nrInstance.start(spyContext.getContext());
        Assert.assertTrue("Should start agent", NewRelic.isStarted());
    }

    @Test
    public void testShutdown() throws Exception {
        //Manually shutdown agent, as agent cannot be started
        NewRelic.isShutdown = true;
        Agent.getImpl().stop();

        //check all the harvestData
        HarvestData harvestData = Harvest.getInstance().getHarvestData();
        Assert.assertEquals(harvestData.getHttpTransactions().count(), 0);
        Assert.assertEquals(harvestData.getActivityTraces().count(), 0);
        Assert.assertEquals(harvestData.getAnalyticsEvents().size(), 0);
        Assert.assertEquals(harvestData.getAgentHealth().asJsonArray().size(), 0);
        Assert.assertEquals(harvestData.getDataToken().getAccountId(), 0);
        Assert.assertEquals(harvestData.getDataToken().getAgentId(), 0);
    }

    @Test
    public void testAgentStatesBetweenStartShutdown() throws Exception {
        //Manually stop agent
        NewRelic.started = false;
        NewRelic.shutdown();
        Assert.assertFalse(NewRelic.isShutdown);

        //Manually start agent, as cannot call NewRelic.start()
        NewRelic.started = true;
        NewRelic.shutdown();

        Assert.assertFalse(NewRelic.started);
        Assert.assertTrue(NewRelic.isShutdown);
    }

    @Test
    public void testHarvestBetweenForegroundBackground() throws Exception {
        //setup application foreground and background
        ApplicationStateEvent e = new ApplicationStateEvent(ApplicationStateMonitor.getInstance());
        AgentConfiguration agentConfig = new AgentConfiguration();
        agentConfig.setApplicationToken(APP_TOKEN);
        AndroidAgentImpl agentImpl = new AndroidAgentImpl(spyContext.getContext(), agentConfig);
        Agent.setImpl(agentImpl);

        //Manually start the Harvest
        NewRelic.started = true;
        Harvest.start();
        NewRelic.shutdown();

        agentImpl.start();
        agentImpl.applicationBackgrounded(e);
        agentImpl.applicationForegrounded(e);

        Harvest instance = Harvest.getInstance();
        Assert.assertNull(instance.getHarvestData());
        Assert.assertNull(instance.getHarvestConnection());

        //app goes to foreground/background after HarvestData is null
        agentImpl.applicationBackgrounded(e);
        agentImpl.applicationForegrounded(e);
    }

    /**
     * Needs PowerMock to test final/static classes:
     **/
    @Test
    public void testStartInteraction() throws Exception {
        String id = NewRelic.startInteraction("fuzzy");
        Assert.assertEquals("Should equal interaction name", "fuzzy", TraceMachine.getCurrentTrace().displayName);
        Assert.assertEquals("Interaction ID should be a Type-4 generated UUID", id, UUID.fromString(id).toString());
    }

    @Test
    public void testEndInteraction() {
        String id = NewRelic.startInteraction("fuzzy");
        Assert.assertTrue("Tracing should be active", TraceMachine.isTracingActive());
        NewRelic.endInteraction(id);
        Assert.assertFalse("Tracing should be inactive", TraceMachine.isTracingActive());
    }

    @Test
    public void testSetInteractionName() throws Exception {
        TraceMachine.startTracing("greasy");
        Trace trace = TraceMachine.getCurrentTrace();
        Assert.assertEquals("Should set interaction name", "Display greasy", trace.displayName);
        NewRelic.setInteractionName("fuzzy");
        Assert.assertEquals("Should set interaction name", "fuzzy", trace.displayName);
    }

    @Test
    public void testRecordMetric() {
        final String metricCategory = "Cheese";
        final MetricUnit metricUnit = MetricUnit.BYTES_PER_SECOND;

        TestCustomMetricMeasurementConsumer customConsumer = new TestCustomMetricMeasurementConsumer();
        Measurements.addMeasurementConsumer(customConsumer);

        NewRelic.recordMetric("Wensleydale", metricCategory);
        NewRelic.recordMetric("Gorgonzola", metricCategory, 4, 4f, 4f, metricUnit, metricUnit);

        HarvestData harvestData = TestHarvest.getInstance().getHarvestData();
        customConsumer.onHarvest();

        final List<Metric> metrics = harvestData.getMetrics().getMetrics().getAll();

        Assert.assertTrue("Should contain at least 2 metrics", 2 <= metrics.size());
        Assert.assertNotNull("Should find cheddar", findMetricByName(metrics, "Wensleydale"));
        Assert.assertNotNull("Should find mold", findMetricByName(metrics, "Gorgonzola"));

        try {
            NewRelic.recordMetric(null, metricCategory);
            Assert.fail("Should throw on null metric name");
        } catch (IllegalArgumentException e) {
        }

        try {
            NewRelic.recordMetric(metricCategory, null);
            Assert.fail("Should throw on null metric category");
        } catch (IllegalArgumentException e) {
        }

    }

    @Test
    @SuppressWarnings("deprecation")
    public void testNoticeHttpTransaction() {
        Map<String, String> map = new HashMap<String, String>();

        HarvestData harvestData = TestHarvest.getInstance().getHarvestData();
        HttpTransactions transactions = harvestData.getHttpTransactions();
        long now = System.currentTimeMillis();
        long later = now + 1000;

        NewRelic.noticeHttpTransaction(APP_URL, "GET", HttpStatus.SC_CREATED, now, later, 100, 200, "Created");
        NewRelic.noticeHttpTransaction(APP_URL, "GET", HttpStatus.SC_ACCEPTED, now, later, 100, 200, "Accepted", map);
        NewRelic.noticeHttpTransaction(APP_URL, "PUT", HttpStatus.SC_NO_CONTENT, now, later, 100, 200, "No content", map, "appData");
        NewRelic.noticeHttpTransaction(APP_URL, "GET", HttpStatus.SC_MOVED_TEMPORARILY, now, later, 100, 200, "Moved temporarily", map, provideUrlConnection());

        TaskQueue.synchronousDequeue();
        Assert.assertEquals("Should contain 4 transaction", 4, transactions.count());
    }

    @Test
    @SuppressWarnings("deprecation")
    public void testNoticeNetworkFailure() {
        long now = System.currentTimeMillis();
        long later = now + 1000;

        NewRelic.noticeNetworkFailure(APP_URL, now, later, NetworkFailure.exceptionToNetworkFailure(new RuntimeException("networkFailure")));
        TaskQueue.synchronousDequeue();
        HarvestData harvestData = TestHarvest.getInstance().getHarvestData();
        HttpTransactions transactions = harvestData.getHttpTransactions();

        Assert.assertEquals("Should contain 1 transaction", 1, transactions.count());
    }

    @Test
    @SuppressWarnings("deprecation")
    public void testNoticeHttpTransactionWithDistributedTracing() {
        Map<String, String> map = new HashMap<String, String>();
        HarvestData harvestData = TestHarvest.getInstance().getHarvestData();
        HttpTransactions transactions = harvestData.getHttpTransactions();
        long now = System.currentTimeMillis();
        long later = now + 1000;
        Map<String, String> attributes = new HashMap<String, String>() {{
            put("url", "");
            put("statusCode", "0");
        }};
        TraceContext traceContext = NewRelic.noticeDistributedTrace(attributes);
        Map<String, Object> traceAttributes = traceContext.asTraceAttributes();

        NewRelic.enableFeature(FeatureFlag.DistributedTracing);

        NewRelic.noticeHttpTransaction(APP_URL, "GET", HttpStatus.SC_CREATED, now, later, 100, 200, "Created");
        NewRelic.noticeHttpTransaction(APP_URL, "GET", HttpStatus.SC_ACCEPTED, now, later, 100, 200, "Accepted", map);
        NewRelic.noticeHttpTransaction(APP_URL, "GET", HttpStatus.SC_NO_CONTENT, now, later, 100, 200, "No content", map, "appData");
        NewRelic.noticeHttpTransaction(APP_URL, "GET", HttpStatus.SC_MOVED_TEMPORARILY, now, later, 100, 200, "Moved temporarily", map, provideUrlConnection());
        TaskQueue.synchronousDequeue();

        Assert.assertEquals("Should contain 4 transaction", 4, transactions.count());
        for (HttpTransaction txn : transactions.getHttpTransactions()) {
            Assert.assertNull(txn.getTraceContext());
        }

        Assert.assertEquals("Should contain 4 network request events", 4, eventManager.size());
        for (AnalyticsEvent event : eventManager.getQueuedEvents()) {
            Assert.assertEquals("Should contain NetworkRequestEvent", "MobileRequest", event.getEventType());
            Assert.assertNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_ID_ATTRIBUTE));
            Assert.assertNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_GUID_ATTRIBUTE));
            Assert.assertNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_TRACE_ID_ATTRIBUTE));
        }

        eventManager.empty();
        harvestData.reset();

        // Status codes >= 400 (SC_BAD_REQUEST) should also record an HttpError
        NewRelic.noticeHttpTransaction(APP_URL, "GET", HttpStatus.SC_INTERNAL_SERVER_ERROR, now, later, 100, 200, "Not found", map, "appData");
        TaskQueue.synchronousDequeue();

        Assert.assertEquals("Should record error request event", 1, eventManager.size());

        for (AnalyticsEvent event : eventManager.getQueuedEvents()) {
            Assert.assertEquals("Should contain NetworkErrorEvent", "MobileRequestError", event.getEventType());
            Assert.assertNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_ID_ATTRIBUTE));
            Assert.assertNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_GUID_ATTRIBUTE));
            Assert.assertNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_TRACE_ID_ATTRIBUTE));
        }

        eventManager.empty();
        harvestData.reset();

        // Request *with* TraceContext provided
        NewRelic.noticeHttpTransaction(APP_URL, "GET", HttpStatus.SC_NO_CONTENT, now, later, 100, 200, "No content", map, "appData", traceAttributes);
        TaskQueue.synchronousDequeue();

        Assert.assertEquals("Should contain 1 transaction", 1, transactions.count());
        Assert.assertEquals("Should contain 3 trace Attributes", 3, traceAttributes.size());
        for (HttpTransaction txn : transactions.getHttpTransactions()) {
            Assert.assertEquals(traceContext.asTraceAttributes().get(DistributedTracing.NR_ID_ATTRIBUTE), traceAttributes.get(DistributedTracing.NR_ID_ATTRIBUTE));
            Assert.assertEquals(traceContext.asTraceAttributes().get(DistributedTracing.NR_GUID_ATTRIBUTE), traceAttributes.get(DistributedTracing.NR_GUID_ATTRIBUTE));
            Assert.assertEquals(traceContext.asTraceAttributes().get(DistributedTracing.NR_TRACE_ID_ATTRIBUTE), traceAttributes.get(DistributedTracing.NR_TRACE_ID_ATTRIBUTE));
        }

        for (AnalyticsEvent event : eventManager.getQueuedEvents()) {
            Assert.assertEquals("Should contain NetworkErrorEvent", "MobileRequest", event.getEventType());
            Assert.assertNotNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_ID_ATTRIBUTE));
            Assert.assertNotNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_GUID_ATTRIBUTE));
            Assert.assertNotNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_TRACE_ID_ATTRIBUTE));
        }

        eventManager.empty();
        harvestData.reset();

        // Status codes >= 400 (SC_BAD_REQUEST) should also record an HttpError
        NewRelic.noticeHttpTransaction(APP_URL, "GET", HttpStatus.SC_INTERNAL_SERVER_ERROR, now, later, 100, 200, "Not found", map, "appData", traceAttributes);
        TaskQueue.synchronousDequeue();

        Assert.assertEquals("Should record error request event", 1, eventManager.size());

        for (AnalyticsEvent event : eventManager.getQueuedEvents()) {
            Assert.assertEquals("Should contain NetworkErrorEvent", "MobileRequestError", event.getEventType());
            Assert.assertNotNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_ID_ATTRIBUTE));
            Assert.assertNotNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_GUID_ATTRIBUTE));
            Assert.assertNotNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_TRACE_ID_ATTRIBUTE));
        }

        NewRelic.disableFeature(FeatureFlag.DistributedTracing);
    }

    @Test
    @SuppressWarnings("deprecation")
    public void testNoticeNetworkFailureWithDistributedTracing() {
        long now = System.currentTimeMillis();
        long later = now + 1000;
        TraceContext traceContext = NewRelic.noticeDistributedTrace(null);
        Map<String, Object> traceAttributes = traceContext.asTraceAttributes();
        NewRelic.enableFeature(FeatureFlag.DistributedTracing);

        NewRelic.noticeNetworkFailure(APP_URL, "get", now, later, NetworkFailure.exceptionToNetworkFailure(new RuntimeException("networkFailure")), "", traceAttributes);
        TaskQueue.synchronousDequeue();

        HarvestData harvestData = TestHarvest.getInstance().getHarvestData();
        HttpTransactions transactions = harvestData.getHttpTransactions();

        Assert.assertEquals("Should contain 1 transaction", 1, transactions.count());

        Assert.assertEquals("Should contain 1 MobileRequestError event", 1, eventManager.size());
        Assert.assertEquals("Should contain 3 trace Attributes", 3, traceAttributes.size());
        for (HttpTransaction txn : transactions.getHttpTransactions()) {
            Assert.assertEquals(traceContext.asTraceAttributes().get(DistributedTracing.NR_ID_ATTRIBUTE), traceAttributes.get(DistributedTracing.NR_ID_ATTRIBUTE));
            Assert.assertEquals(traceContext.asTraceAttributes().get(DistributedTracing.NR_GUID_ATTRIBUTE), traceAttributes.get(DistributedTracing.NR_GUID_ATTRIBUTE));
            Assert.assertEquals(traceContext.asTraceAttributes().get(DistributedTracing.NR_TRACE_ID_ATTRIBUTE), traceAttributes.get(DistributedTracing.NR_TRACE_ID_ATTRIBUTE));
        }

        for (AnalyticsEvent event : eventManager.getQueuedEvents()) {
            Assert.assertEquals("Should contain NetworkErrorEvent", "MobileRequestError", event.getEventType());
            Assert.assertNotNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_ID_ATTRIBUTE));
            Assert.assertNotNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_GUID_ATTRIBUTE));
            Assert.assertNotNull(getAttributeByName(event.getAttributeSet(), DistributedTracing.NR_TRACE_ID_ATTRIBUTE));
        }

        NewRelic.disableFeature(FeatureFlag.DistributedTracing);
    }

    @Test
    public void noticeHttpTransactionFromAttributes() {
        final long tNow = System.currentTimeMillis();
        final long tLater = tNow + 1000;

        NewRelic.noticeHttpTransaction(new HashMap<String, Object>() {{
            put("url", APP_URL);
            put("httpMethod", "get");
            put("statusCode", String.valueOf(HttpStatus.SC_CREATED));
            put("startTimeMs", String.valueOf(tNow));
            put("endTimeMs", String.valueOf(tLater));
            put("bytesSent", String.valueOf("requestBody".length()));
            put("bytesReceived", String.valueOf("responseBody".length()));
            put("responseBody", "responseBody");
            put("appData", "appData");
            put("carrierType", Agent.getActiveNetworkCarrier());
            put("wanType", Agent.getActiveNetworkWanType());
        }});

        TaskQueue.synchronousDequeue();
        HarvestData harvestData = TestHarvest.getInstance().getHarvestData();
        HttpTransactions transactions = harvestData.getHttpTransactions();

        Assert.assertEquals("Should contain 1 transaction", 1, transactions.count());

        HttpTransaction transaction = transactions.getHttpTransactions().iterator().next();
        Assert.assertEquals("Should contain url", APP_URL, transaction.getUrl());
        Assert.assertEquals("Should contain method", "get", transaction.getHttpMethod());
        Assert.assertEquals("Should contain status code", HttpStatus.SC_CREATED, transaction.getStatusCode());
        Assert.assertEquals("Should contain request time", 1.0, transaction.getTotalTime(), 0f);
        Assert.assertEquals("Should contain bytes send", "requestBody".length(), transaction.getBytesSent());
        Assert.assertEquals("Should contain bytes received", "responseBody".length(), transaction.getBytesReceived());
        Assert.assertEquals("Should contain response body", "responseBody", transaction.getResponseBody());
        Assert.assertEquals("Should contain app data body", "appData", transaction.getAppData());
        Assert.assertEquals("Should contain carrier type", Agent.getActiveNetworkCarrier(), transaction.getCarrier());
        Assert.assertEquals("Should contain wan type", Agent.getActiveNetworkWanType(), transaction.getWanType());
    }

    @Test
    public void noticeNetworkFailureFromAttributes() {
        final long tNow = System.currentTimeMillis();
        final long tLater = tNow + 1000;
        final NetworkFailure failure = NetworkFailure.exceptionToNetworkFailure(new MalformedURLException("networkFailure"));

        NewRelic.noticeNetworkFailure(new HashMap<String, Object>() {{
            put("url", APP_URL);
            put("httpMethod", "get");
            put("errorCode", String.valueOf(failure.getErrorCode()));
            put("startTimeMs", String.valueOf(tNow));
            put("endTimeMs", String.valueOf(tLater));
            put("message", failure.toString());
        }});

        TaskQueue.synchronousDequeue();
        HarvestData harvestData = TestHarvest.getInstance().getHarvestData();
        HttpTransactions transactions = harvestData.getHttpTransactions();

        Assert.assertEquals("Should contain 1 transaction", 1, transactions.count());
    }

    @Test
    public void testCrashNow() {
        try {
            NewRelic.crashNow();
            Assert.fail("crashNow should throw RuntimeException");
        } catch (RuntimeException e) {
            Assert.assertTrue("Should contain NR courtesy", e.getMessage().toLowerCase().contains("courtesy"));
        }

        try {
            NewRelic.crashNow("Kapow!");
            Assert.fail("crashNow should throw RuntimeException");
        } catch (RuntimeException e) {
            Assert.assertTrue("Should contain use text", e.getMessage().toLowerCase().contains("kapow!"));
        }
    }

    @Test
    public void testSetAttribute() {
        NewRelic.setAttribute("name", "value");
        Set<AnalyticsAttribute> attributes = analyticsController.getUserAttributes();
        AnalyticsAttribute attribute = attributes.iterator().next();
        Assert.assertEquals("Should contain name attribute", "name", attribute.getName());
        Assert.assertEquals("Should contain attribute value", "value", attribute.getStringValue());
    }

    @Test
    public void testIncrementAttribute() {
        NewRelic.setAttribute("name", 1f);
        NewRelic.incrementAttribute("name");
        NewRelic.incrementAttribute("name");
        AnalyticsAttribute attribute = analyticsController.getUserAttributes().iterator().next();
        Assert.assertEquals("Should increment attribute to 3", 3d, attribute.getDoubleValue(), 0f);

        NewRelic.incrementAttribute("name", 2f);
        attribute = analyticsController.getUserAttributes().iterator().next();
        Assert.assertEquals("Should increment attribute to 5", 5d, attribute.getDoubleValue(), 0f);

        NewRelic.incrementAttribute("name", -5f);
        attribute = analyticsController.getUserAttributes().iterator().next();
        Assert.assertEquals("Should increment attribute to 0", 0d, attribute.getDoubleValue(), 0f);
    }

    @Test
    public void testRemoveAttribute() {
        NewRelic.setAttribute("name", 1f);
        Assert.assertEquals("Should contain 1 attribute", 1, analyticsController.getUserAttributes().size());
        NewRelic.removeAttribute("name");
        Assert.assertEquals("Should contain 0 attribute", 0, analyticsController.getUserAttributes().size());
    }

    @Test
    public void testRemoveAllAttributes() {
        NewRelic.setAttribute("attr1", 1);
        NewRelic.setAttribute("attr2", 2);
        Assert.assertEquals("Should contain 2 attribute", 2, analyticsController.getUserAttributes().size());
        NewRelic.removeAllAttributes();
        Assert.assertEquals("Should contain 0 attribute", 0, analyticsController.getUserAttributes().size());
    }

    @Test
    @SuppressWarnings("deprecation")
    public void testRecordEvent() {
        final Map<String, Object> attributeMap = new HashMap<String, Object>();
        final String eventName = "Question";
        final String attrName = "MeaningOfEverything";

        attributeMap.put(attrName, 42);

        EventManager eventMgr = analyticsController.getEventManager();
        Collection<AnalyticsEvent> events = eventMgr.getQueuedEvents();
        Assert.assertEquals("Should record 0 event", 0, eventMgr.getEventsRecorded());

        if (events.iterator().hasNext()) {
            AnalyticsEvent event = events.iterator().next();
            Assert.assertEquals("Should set event name", eventName, event.getName());
            Assert.assertEquals("Should set event category", AnalyticsEventCategory.Custom, event.getCategory());

            boolean bFound = false;
            for (AnalyticsAttribute a : event.getAttributeSet()) {
                if (a.getName() == attrName) {
                    bFound = true;
                    break;
                }
            }
            Assert.assertTrue("Should find attribute", bFound);
        }
    }

    @Test
    public void testSetMaxEventPoolSize() {
        NewRelic.setMaxEventPoolSize(11);

        Assert.assertTrue("Should call StatsEngine with SUPPORTABILITY_API_EVENT_POOL_SIZE", StatsEngine.notice().getStatsMap().containsKey(MetricNames.SUPPORTABILITY_API_EVENT_POOL_SIZE));
        Assert.assertEquals("Should set max buffer time", EventManagerImpl.DEFAULT_MIN_EVENT_BUFFER_SIZE, analyticsController.getMaxEventPoolSize());
    }

    @Test
    public void testSetMaxEventBufferTime() {
        NewRelic.setMaxEventBufferTime(13);

        Assert.assertTrue("Should call StatsEngine with SUPPORTABILITY_API_EVENT_BUFFER_SIZE", StatsEngine.notice().getStatsMap().containsKey(MetricNames.SUPPORTABILITY_API_EVENT_BUFFER_SIZE));
        Assert.assertEquals("Should set max buffer time", EventManagerImpl.DEFAULT_MIN_EVENT_BUFFER_TIME, analyticsController.getMaxEventBufferTime());
    }

    @Test
    public void testCurrentSessionId() {
        String sessionId = NewRelic.currentSessionId();
        Assert.assertNotNull("Should return non-null session ID", sessionId);
        Assert.assertEquals("Should be a Type-4 generated UUID", sessionId, UUID.fromString(sessionId).toString());
    }

    @Test
    public void testSetUserId() {
        // When USER_ID_ATTRIBUTE is `empty` or `null`
        AnalyticsAttribute attr = AnalyticsControllerImpl.getInstance().getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE);
        Assert.assertTrue("Should not set null user ID", NewRelic.setUserId(null));
        Assert.assertTrue("Should not set empty user ID", NewRelic.setUserId(""));
        Assert.assertNull("Should NOT contain a 'userId' attr", attr);

        // When USER_ID_ATTRIBUTE has a value.
        Assert.assertTrue("Should set valid user ID", NewRelic.setUserId("validUserId"));
        AnalyticsAttribute attr2 = AnalyticsControllerImpl.getInstance().getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE);
        Assert.assertEquals("Should contain 'userId' attr", AnalyticsAttribute.USER_ID_ATTRIBUTE, attr2.getName());
        Assert.assertEquals("Should contain 'userId' value", "validUserId", attr2.getStringValue());
    }

    @Test
    public void testSetUserIdSetsAttributeWhenNoPriorUserId() {
        // Regression: setUserId was a no-op on a fresh launch when the previous
        // session never set USER_ID_ATTRIBUTE. The attribute must be created
        // on the first call.
        Assert.assertNull("Precondition: no prior userId attribute",
                analyticsController.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE));

        Assert.assertTrue("Should set valid user ID on fresh launch",
                NewRelic.setUserId("firstLaunchUser"));

        AnalyticsAttribute attr = analyticsController.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE);
        Assert.assertNotNull("USER_ID_ATTRIBUTE should be created on first set", attr);
        Assert.assertEquals(AnalyticsAttribute.USER_ID_ATTRIBUTE, attr.getName());
        Assert.assertEquals("firstLaunchUser", attr.getStringValue());
    }

    @Test
    public void testSetUserIdNullIsNoOpWhenNoPriorUserId() {
        Assert.assertNull("Precondition: no prior userId attribute",
                analyticsController.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE));

        Assert.assertTrue(NewRelic.setUserId(null));

        Assert.assertNull("Null userId must not create an attribute",
                analyticsController.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE));
    }

    @Test
    public void testSetUserIdEmptyIsNoOpWhenNoPriorUserId() {
        Assert.assertNull("Precondition: no prior userId attribute",
                analyticsController.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE));

        Assert.assertTrue(NewRelic.setUserId(""));

        Assert.assertNull("Empty userId must not create an attribute",
                analyticsController.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE));
    }

    @Test
    public void testSetUserIdDoesNotRestartSessionWhenNoPriorUserId() {
        // First-time set should create the attribute WITHOUT rotating the session
        // or queuing a session-restart event. Session rotation is reserved for
        // changing an existing userId (covered by testSetUserIdWithSessionRestart).
        Harvest.start();
        try {
            String preSessionId = NewRelic.currentSessionId();
            Assert.assertNull(analyticsController.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE));
            eventManager.empty();

            Assert.assertTrue(NewRelic.setUserId("firstLaunchUser"));

            Assert.assertEquals("Session ID must not rotate on first userId set",
                    preSessionId, NewRelic.currentSessionId());
            boolean hasSessionEvent = eventManager.getQueuedEvents().stream()
                    .anyMatch(e -> e.getCategory().equals(AnalyticsEventCategory.Session));
            Assert.assertFalse("First userId set must not queue a session event", hasSessionEvent);
        } finally {
            Harvest.stop();
        }
    }

    @Test
    public void testSetUserIdWithSessionRestart() {
        String preSessionId = NewRelic.currentSessionId();

        Harvest.start();
        Assert.assertTrue("Should set valid user ID", NewRelic.setUserId("preUserId"));

        AnalyticsAttribute attr = analyticsController.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE);
        Assert.assertEquals("Should contain 'userId' attr", AnalyticsAttribute.USER_ID_ATTRIBUTE, attr.getName());
        Assert.assertEquals("Should contain 'userId' value", "preUserId", attr.getStringValue());

        NewRelic.setUserId(UUID.randomUUID().toString());
        Assert.assertEquals("Should contain updated 'userId' attr", AnalyticsAttribute.USER_ID_ATTRIBUTE, attr.getName());
        Assert.assertNotEquals("Should contain updated 'userId' value", "validUserId", attr.getStringValue());

        Assert.assertTrue(analyticsController.getEventManager().isTransmitRequired());
        Harvest.harvestNow(true, true);
        Assert.assertNotEquals("Should generate a new session", preSessionId, NewRelic.currentSessionId());
        Assert.assertEquals("Should match system attribute", analyticsController.getAttribute(AnalyticsAttribute.SESSION_ID_ATTRIBUTE).getStringValue(),
                NewRelic.currentSessionId());

        AnalyticsEvent sessionEvent = eventManager.getQueuedEvents().stream()
                .filter(analyticsEvent -> analyticsEvent.getCategory().equals(AnalyticsEventCategory.Session))
                .findAny()
                .get();
        Assert.assertNotNull("Should create session event", sessionEvent);

        String metric = StatsEngine.get().getStatsMap().keySet().stream()
                .filter(stringMetricEntry -> stringMetricEntry.equals("Session/Duration"))
                .findFirst()
                .get();
        Assert.assertNotNull("Should create session duration metric", metric);

        Harvest.stop();
    }

    @Test
    public void testSetUserIdWithSessionRestartAbuse() throws InterruptedException {
        Harvest.start();
        Assert.assertTrue("Should set valid user ID", NewRelic.setUserId(UUID.randomUUID().toString()));

        AnalyticsAttribute attr = analyticsController.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE);
        Assert.assertEquals("Should contain 'userId' attr", AnalyticsAttribute.USER_ID_ATTRIBUTE, attr.getName());

        NewRelic.setUserId(UUID.randomUUID().toString());
        Assert.assertTrue(analyticsController.getEventManager().isTransmitRequired());

        String sessionId = NewRelic.currentSessionId();
        for (AnalyticsEvent event : AnalyticsControllerImpl.getInstance().getEventManager().getQueuedEvents()) {
            Assert.assertEquals(event.getCategory(), AnalyticsEventCategory.Session);
        }

        Thread.sleep(1000);
        analyticsController.getEventManager().empty();
        NewRelic.setUserId(UUID.randomUUID().toString());
        NewRelic.recordBreadcrumb("Test BreadCrumb");
        Assert.assertNotEquals(sessionId, NewRelic.currentSessionId());

        sessionId = NewRelic.currentSessionId();

        Assert.assertEquals(2, analyticsController.getEventManager().size());

        analyticsController.getEventManager().empty();

        Thread.sleep(500);
        NewRelic.setUserId(UUID.randomUUID().toString());
        Assert.assertNotEquals(sessionId, NewRelic.currentSessionId());
        sessionId = NewRelic.currentSessionId();
        Thread.sleep(1500);

        NewRelic.setUserId(UUID.randomUUID().toString());
        Assert.assertNotEquals(sessionId, NewRelic.currentSessionId());

        NewRelic.setUserId(UUID.randomUUID().toString());

        Assert.assertEquals(3, analyticsController.getEventManager().size());
        Harvest.stop();
    }

    @Test
    public void testSetUserIdHarvestOnMainThread() throws InterruptedException {
        Harvest.start();
        Assert.assertTrue("Should set valid user ID", NewRelic.setUserId(UUID.randomUUID().toString()));

        AnalyticsAttribute attr = analyticsController.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE);
        Assert.assertEquals("Should contain 'userId' attr", AnalyticsAttribute.USER_ID_ATTRIBUTE, attr.getName());

        Harvest.stop();
    }

    @Test
    public void testRecordCustomEvent() {
        String eventType = "MyCustomType";
        Map<String, Object> map = new HashMap<String, Object>();
        map.put(AnalyticsAttribute.SESSION_ID_ATTRIBUTE, "1");

        Assert.assertTrue("A custom event should be recorded",
                NewRelic.recordCustomEvent(eventType, map));
    }

    @Test
    public void testRecordCustomEventWithBadData() {
        String eventType = "MyCustomType";
        Map<String, Object> map = new HashMap<>();
        Map<String, Object> nullMap = null;
        Collection<?> badCollection = new HashSet<Object>();

        Assert.assertTrue("Should create an event with a null map",
                NewRelic.recordCustomEvent(eventType, nullMap));

        map.put(AnalyticsAttribute.CARRIER_ATTRIBUTE, badCollection);
        Assert.assertTrue("Should create event, but filter out attributes that are not a string, float or boolean",
                NewRelic.recordCustomEvent(eventType, map));
    }

    @Test
    public void testRecordCustomEventTypeName() {
        Map<String, Object> map = new HashMap<>();

        Assert.assertTrue("Should create an event with a valid event type name",
                NewRelic.recordCustomEvent("M y C ú s t ó m T y p é : 987 _ _ ", map));

        Assert.assertFalse("Cannot create an event with an invalid event type name",
                NewRelic.recordCustomEvent("M y C ú s t ó m T y p e : @ # $ % ...", map));

        Assert.assertFalse("MobileBreadcrumb is a reserved Event Type",
                NewRelic.recordCustomEvent("MobileBreadcrumb", map));
    }

    @Test
    public void testRecordBreadCrumbWithAttributes() {
        Map<String, Object> breadMap = new HashMap<>();
        breadMap.put("Foo", "bar");
        Collection<?> badCollection = new HashSet<Object>();

        Assert.assertTrue("MobileBreadcrumb event should be recorded", NewRelic.recordBreadcrumb("Name.foo", breadMap));

        breadMap.put(AnalyticsAttribute.MEM_USAGE_MB_ATTRIBUTE, 1);
        breadMap.put(AnalyticsAttribute.CARRIER_ATTRIBUTE, badCollection);
        Assert.assertTrue("Should create event, but filter out attributes that are not a string or float",
                NewRelic.recordBreadcrumb("Foo.bar", breadMap));
    }

    @Test
    public void testHandledException() {
        AgentDataReporter agentDataReporter = AgentDataReporterSpy.initialize(agentConfiguration);
        Assert.assertTrue("Should queue exception for delivery", NewRelic.recordHandledException(new Exception("testException")));
        // storeAndReportAgentData now runs on PayloadController's IO executor (NR-589852), not the calling thread.
        verify(agentDataReporter, Mockito.timeout(ASYNC_VERIFY_TIMEOUT_MS)).storeAndReportAgentData(any(Payload.class));
    }

    @Test
    public void testHandledExceptionWithAttributes() {
        AgentDataReporter agentDataReporter = AgentDataReporterSpy.initialize(agentConfiguration);

        HashMap<String, Object> exceptionAttributes = new HashMap<>();
        exceptionAttributes.put("module", "junit");
        exceptionAttributes.put("fakedException", true);
        exceptionAttributes.put("numberOfDaysSinceNewJSFramework", 0);
        Assert.assertTrue("Should queue exception with attributes for delivery", NewRelic.recordHandledException(new Exception("testException"), exceptionAttributes));
        // storeAndReportAgentData now runs on PayloadController's IO executor (NR-589852), not the calling thread.
        verify(agentDataReporter, Mockito.timeout(ASYNC_VERIFY_TIMEOUT_MS).times(1)).storeAndReportAgentData(any(Payload.class));

        // verify null attribute set also
        Assert.assertTrue("Should queue exception with null attributes for delivery", NewRelic.recordHandledException(new Exception("testException"), null));
        verify(agentDataReporter, Mockito.timeout(ASYNC_VERIFY_TIMEOUT_MS).times(2)).storeAndReportAgentData(any(Payload.class));
    }

    @Test
    public void testHandledExceptionTriggersSessionReplayWhenEnabled() {
        // When SR is enabled and the exception is accepted, the SR error path must
        // run (samplingOverride flips to true via activateLoggingForSessionReplay()).
        AgentDataReporterSpy.initialize(agentConfiguration);
        boolean originalSrEnabled = agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled();
        try {
            primeSessionReplayObservability(true);

            Assert.assertTrue("Should queue exception for delivery when SR is enabled",
                    NewRelic.recordHandledException(new Exception("testException")));
            Assert.assertTrue("Accepted exception must activate SR error path when SR is enabled",
                    agentConfiguration.getLogReportingConfiguration().isSamplingOverridden());
        } finally {
            agentConfiguration.getSessionReplayConfiguration().setEnabled(originalSrEnabled);
            agentConfiguration.getLogReportingConfiguration().setSamplingOverride(false);
        }
    }

    @Test
    public void testHandledExceptionDoesNotTriggerSessionReplayWhenDisabled() {
        AgentDataReporterSpy.initialize(agentConfiguration);
        boolean originalSrEnabled = agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled();
        try {
            primeSessionReplayObservability(false);

            Assert.assertTrue("Should queue exception for delivery when SR is disabled",
                    NewRelic.recordHandledException(new Exception("testException")));
            Assert.assertFalse("Accepted exception must NOT activate SR error path when SR is disabled",
                    agentConfiguration.getLogReportingConfiguration().isSamplingOverridden());
        } finally {
            agentConfiguration.getSessionReplayConfiguration().setEnabled(originalSrEnabled);
            agentConfiguration.getLogReportingConfiguration().setSamplingOverride(false);
        }
    }

    @Test
    public void testHandledExceptionDoesNotTriggerSessionReplayWhenRejected() {
        // When both HandledExceptions and NativeReporting are off, sendAgentData()
        // returns false. The SR error path must NOT run for a rejected exception
        // even when SR is enabled.
        AgentDataReporterSpy.initialize(agentConfiguration);
        boolean originalSrEnabled = agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled();
        boolean originalHandled = FeatureFlag.featureEnabled(FeatureFlag.HandledExceptions);
        boolean originalNative = FeatureFlag.featureEnabled(FeatureFlag.NativeReporting);
        try {
            primeSessionReplayObservability(true);
            NewRelic.disableFeature(FeatureFlag.HandledExceptions);
            NewRelic.disableFeature(FeatureFlag.NativeReporting);

            Assert.assertFalse("recordHandledException should be a no-op when HandledExceptions and NativeReporting are both disabled",
                    NewRelic.recordHandledException(new Exception("testException")));
            Assert.assertFalse("Rejected exception must NOT activate SR error path",
                    agentConfiguration.getLogReportingConfiguration().isSamplingOverridden());
        } finally {
            if (originalHandled) {
                NewRelic.enableFeature(FeatureFlag.HandledExceptions);
            }
            if (originalNative) {
                NewRelic.enableFeature(FeatureFlag.NativeReporting);
            }
            agentConfiguration.getSessionReplayConfiguration().setEnabled(originalSrEnabled);
            agentConfiguration.getLogReportingConfiguration().setSamplingOverride(false);
        }
    }

    @Test
    public void testRecordJavaScriptError() {
        Assert.assertTrue("JSError feature should be enabled by default",
                FeatureFlag.featureEnabled(FeatureFlag.JSError));

        Assert.assertTrue("Should queue JS error for delivery",
                NewRelic.recordJavaScriptError("TypeError", "boom", "stack", false, null));
    }

    @Test
    public void testRecordJavaScriptErrorWithAttributes() {
        HashMap<String, Object> attributes = new HashMap<>();
        attributes.put("module", "junit");
        attributes.put("fakedError", true);

        Assert.assertTrue("Should queue JS error with attributes for delivery",
                NewRelic.recordJavaScriptError("TypeError", "boom", "stack", true, attributes));

        // verify null attribute set also
        Assert.assertTrue("Should queue JS error with null attributes for delivery",
                NewRelic.recordJavaScriptError("TypeError", "boom", "stack", false, null));
    }

    @Test
    public void testRecordJavaScriptErrorFeatureDisabled() {
        boolean originalSrEnabled = agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled();
        try {
            primeSessionReplayObservability(true);
            NewRelic.disableFeature(FeatureFlag.JSError);

            Assert.assertFalse("recordJavaScriptError should be a no-op when JSError feature is disabled",
                    NewRelic.recordJavaScriptError("TypeError", "boom", "stack", false, null));
            Assert.assertFalse("Rejected JS error must NOT activate SR error path when feature is disabled",
                    agentConfiguration.getLogReportingConfiguration().isSamplingOverridden());
        } finally {
            NewRelic.enableFeature(FeatureFlag.JSError);
            agentConfiguration.getSessionReplayConfiguration().setEnabled(originalSrEnabled);
            agentConfiguration.getLogReportingConfiguration().setSamplingOverride(false);
        }
    }

    @Test
    public void testRecordJavaScriptErrorRejectsInvalidName() {
        boolean originalSrEnabled = agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled();
        try {
            primeSessionReplayObservability(true);

            Assert.assertFalse("Null error name must be rejected",
                    NewRelic.recordJavaScriptError(null, "boom", "stack", false, null));
            Assert.assertFalse("Rejected null-name JS error must NOT activate SR error path",
                    agentConfiguration.getLogReportingConfiguration().isSamplingOverridden());

            Assert.assertFalse("Empty error name must be rejected",
                    NewRelic.recordJavaScriptError("", "boom", "stack", false, null));
            Assert.assertFalse("Rejected empty-name JS error must NOT activate SR error path",
                    agentConfiguration.getLogReportingConfiguration().isSamplingOverridden());
        } finally {
            agentConfiguration.getSessionReplayConfiguration().setEnabled(originalSrEnabled);
            agentConfiguration.getLogReportingConfiguration().setSamplingOverride(false);
        }
    }

    @Test
    public void testRecordJavaScriptErrorTriggersSessionReplayWhenEnabled() {
        // Mirrors the recordHandledException SessionReplay trigger pattern (NR-547254):
        // when SR is enabled, a JS error must invoke the SR error path so error-mode
        // sessions flush their buffer and sampled-start sessions evaluate the error
        // sampling rate. The SR path must be safe to invoke even when SR runtime
        // components are not initialized in this unit-test environment.
        // We observe the SR-trigger side effect via LogReportingConfiguration's
        // samplingOverride flag, which AndroidAgentImpl.activateLoggingForSessionReplay()
        // flips to true on the SR error path.
        boolean originalSrEnabled = agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled();
        try {
            primeSessionReplayObservability(true);

            Assert.assertTrue("Should queue JS error for delivery when SR is enabled",
                    NewRelic.recordJavaScriptError("TypeError", "boom", "stack", false, null));
            Assert.assertTrue("Accepted JS error must activate SR error path when SR is enabled",
                    agentConfiguration.getLogReportingConfiguration().isSamplingOverridden());
        } finally {
            agentConfiguration.getSessionReplayConfiguration().setEnabled(originalSrEnabled);
            agentConfiguration.getLogReportingConfiguration().setSamplingOverride(false);
        }
    }

    @Test
    public void testRecordJavaScriptErrorDoesNotTriggerSessionReplayWhenDisabled() {
        boolean originalSrEnabled = agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled();
        try {
            primeSessionReplayObservability(false);

            Assert.assertTrue("Should queue JS error for delivery when SR is disabled",
                    NewRelic.recordJavaScriptError("TypeError", "boom", "stack", false, null));
            Assert.assertFalse("Accepted JS error must NOT activate SR error path when SR is disabled",
                    agentConfiguration.getLogReportingConfiguration().isSamplingOverridden());
        } finally {
            agentConfiguration.getSessionReplayConfiguration().setEnabled(originalSrEnabled);
            agentConfiguration.getLogReportingConfiguration().setSamplingOverride(false);
        }
    }

    /**
     * Prepare LogReporting + SessionReplay state so the SR error path is observable
     * via {@link com.newrelic.agent.android.logging.LogReportingConfiguration#isSamplingOverridden()}.
     * AndroidAgentImpl.activateLoggingForSessionReplay() only flips samplingOverride
     * when LogReporting is enabled and the level is not NONE.
     */
    private void primeSessionReplayObservability(boolean srEnabled) {
        agentConfiguration.getSessionReplayConfiguration().setEnabled(srEnabled);
        agentConfiguration.getLogReportingConfiguration().setLoggingEnabled(true);
        agentConfiguration.getLogReportingConfiguration().setLogLevel(LogLevel.DEBUG);
        agentConfiguration.getLogReportingConfiguration().setSamplingOverride(false);
    }

    private List<AnalyticsEvent> mobileViewEvents() {
        List<AnalyticsEvent> views = new ArrayList<>();
        for (AnalyticsEvent event : eventManager.getQueuedEvents()) {
            if (AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW.equals(event.getEventType())) {
                views.add(event);
            }
        }
        return views;
    }

    private static String viewAttr(AnalyticsEvent event, String name) {
        for (AnalyticsAttribute attribute : event.getAttributeSet()) {
            if (attribute.getName().equals(name)) {
                return attribute.getStringValue();
            }
        }
        return null;
    }

    @Test
    public void testSetCurrentViewIsRejectedWhenTheManualFlagIsOff() {
        NewRelic.disableFeature(FeatureFlag.ManualMobileViews);
        MobileViewContext.getInstance().reset();

        Assert.assertFalse(NewRelic.setCurrentView("Home", null, null, null));
        Assert.assertNull(MobileViewContext.getInstance().getReferrer().getCurrentView());
    }

    @Test
    public void testSetCurrentViewIsRejectedForAnEmptyName() {
        NewRelic.enableFeature(FeatureFlag.ManualMobileViews);
        MobileViewContext.getInstance().reset();

        Assert.assertFalse(NewRelic.setCurrentView(null, null, null, null));
        Assert.assertFalse(NewRelic.setCurrentView("", null, null, null));
        Assert.assertNull(MobileViewContext.getInstance().getReferrer().getCurrentView());
    }

    @Test
    public void testSetCurrentViewEmitsTheOutgoingViewWithItsDwell() {
        NewRelic.enableFeature(FeatureFlag.ManualMobileViews);
        MobileViewContext.getInstance().reset();
        eventManager.empty();

        Map<String, Object> custom = new HashMap<>();
        custom.put("plan", "gold");
        custom.put("viewName", "Spoofed");

        Assert.assertTrue(NewRelic.setCurrentView("Home", "com.app.HomeScreen", "Compose", custom));
        Assert.assertTrue("The new view records nothing until it is replaced", mobileViewEvents().isEmpty());
        Assert.assertTrue(NewRelic.setCurrentView("Detail", null, null, null));

        List<AnalyticsEvent> events = mobileViewEvents();
        Assert.assertEquals(1, events.size());
        AnalyticsEvent home = events.get(0);
        Assert.assertEquals("Home", viewAttr(home, AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE));
        Assert.assertEquals("com.app.HomeScreen", viewAttr(home, AnalyticsAttribute.MOBILE_VIEW_CLASS_ATTRIBUTE));
        Assert.assertEquals("Compose", viewAttr(home, AnalyticsAttribute.MOBILE_VIEW_UI_FRAMEWORK_ATTRIBUTE));
        Assert.assertEquals("gold", viewAttr(home, "plan"));
        Assert.assertNotNull(viewAttr(home, AnalyticsAttribute.MOBILE_VIEW_INSTANCE_ID_ATTRIBUTE));
        Assert.assertNotNull(viewAttr(home, AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_UNAVAILABLE_REASON_ATTRIBUTE));
    }

    @Test
    public void testSetCurrentViewDefaultsAndUnknownFramework() {
        NewRelic.enableFeature(FeatureFlag.ManualMobileViews);
        MobileViewContext.getInstance().reset();
        eventManager.empty();

        Assert.assertTrue(NewRelic.setCurrentView("A", "", "", null));
        Assert.assertTrue(NewRelic.setCurrentView("B", null, "NotAFramework", null));
        Assert.assertTrue(NewRelic.setCurrentView("C", null, null, null));

        List<AnalyticsEvent> events = mobileViewEvents();
        Assert.assertEquals(2, events.size());
        Assert.assertEquals("An empty viewClass reports the name", "A", viewAttr(events.get(0), AnalyticsAttribute.MOBILE_VIEW_CLASS_ATTRIBUTE));
        Assert.assertEquals("An empty uiFramework reports Manual", "Manual", viewAttr(events.get(0), AnalyticsAttribute.MOBILE_VIEW_UI_FRAMEWORK_ATTRIBUTE));
        Assert.assertEquals("An unknown uiFramework reports Manual", "Manual", viewAttr(events.get(1), AnalyticsAttribute.MOBILE_VIEW_UI_FRAMEWORK_ATTRIBUTE));
    }

    @Test
    public void testBeginViewLoadGivesTheNextManualViewALoadTime() {
        NewRelic.enableFeature(FeatureFlag.ManualMobileViews);
        MobileViewContext.getInstance().reset();
        eventManager.empty();

        NewRelic.beginViewLoad();
        Assert.assertTrue(NewRelic.setCurrentView("Home", null, null, null));
        Assert.assertTrue(NewRelic.setCurrentView("Detail", null, null, null));

        AnalyticsEvent home = mobileViewEvents().get(0);
        boolean hasLoadTime = false;
        for (AnalyticsAttribute attribute : home.getAttributeSet()) {
            hasLoadTime |= attribute.getName().equals(AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_MS_ATTRIBUTE);
        }
        Assert.assertTrue("The declared load start gives the view a loadTimeMs", hasLoadTime);
        Assert.assertNull(viewAttr(home, AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_UNAVAILABLE_REASON_ATTRIBUTE));
    }

    @Test
    public void testBeginViewLoadIsIgnoredWhenTheManualFlagIsOff() {
        NewRelic.disableFeature(FeatureFlag.ManualMobileViews);
        MobileViewContext.getInstance().reset();
        NewRelic.beginViewLoad();

        NewRelic.enableFeature(FeatureFlag.ManualMobileViews);
        eventManager.empty();
        NewRelic.setCurrentView("Home", null, null, null);
        NewRelic.setCurrentView("Detail", null, null, null);

        Assert.assertEquals("noLoadStartDeclared",
                viewAttr(mobileViewEvents().get(0), AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_UNAVAILABLE_REASON_ATTRIBUTE));
    }

    private List<AnalyticsEvent> viewTimings() {
        List<AnalyticsEvent> timings = new ArrayList<>();
        for (AnalyticsEvent event : eventManager.getQueuedEvents()) {
            if (AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW_TIMING.equals(event.getEventType())) {
                timings.add(event);
            }
        }
        return timings;
    }

    @Test
    public void testViewTimingIsRejectedWhenBothMobileViewsFlagsAreOff() {
        NewRelic.disableFeature(FeatureFlag.ManualMobileViews);
        NewRelic.disableFeature(FeatureFlag.AutomaticMobileViews);
        MobileViewContext.getInstance().reset();
        eventManager.empty();

        Assert.assertFalse(NewRelic.markViewTiming(NewRelic.TIME_TO_FULL_DISPLAY));
        Assert.assertFalse(NewRelic.recordViewTiming(NewRelic.TIME_TO_FULL_DISPLAY, 10));
        Assert.assertTrue(viewTimings().isEmpty());
    }

    @Test
    public void testMarkViewTimingNeedsACurrentViewAndRecordViewTimingDoesNot() {
        NewRelic.enableFeature(FeatureFlag.ManualMobileViews);
        MobileViewContext.getInstance().reset();
        eventManager.empty();

        Assert.assertFalse("No zero point, so a mark fails", NewRelic.markViewTiming(NewRelic.TIME_TO_FULL_DISPLAY));
        Assert.assertTrue("The caller supplied the value", NewRelic.recordViewTiming("prefetch", 120));

        AnalyticsEvent recorded = viewTimings().get(0);
        Assert.assertEquals("prefetch", viewAttr(recorded, AnalyticsAttribute.MOBILE_VIEW_TIMING_NAME_ATTRIBUTE));
        Assert.assertNull("Unattributed", viewAttr(recorded, AnalyticsAttribute.MOBILE_VIEW_INSTANCE_ID_ATTRIBUTE));
    }

    @Test
    public void testMarkViewTimingAgainstTheCurrentManualView() {
        NewRelic.enableFeature(FeatureFlag.ManualMobileViews);
        MobileViewContext.getInstance().reset();
        eventManager.empty();

        Assert.assertTrue(NewRelic.setCurrentView("Home", null, null, null));
        Assert.assertTrue(NewRelic.markViewTiming(NewRelic.TIME_TO_INTERACTIVE));

        AnalyticsEvent mark = viewTimings().get(0);
        Assert.assertEquals("timeToInteractive", viewAttr(mark, AnalyticsAttribute.MOBILE_VIEW_TIMING_NAME_ATTRIBUTE));
        Assert.assertEquals("Home", viewAttr(mark, AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE));
        Assert.assertNotNull(viewAttr(mark, AnalyticsAttribute.MOBILE_VIEW_INSTANCE_ID_ATTRIBUTE));
    }

    @Test
    public void testViewTimingRejectsTheReservedNameBadNamesAndBadDurations() {
        NewRelic.enableFeature(FeatureFlag.ManualMobileViews);
        MobileViewContext.getInstance().reset();
        eventManager.empty();
        NewRelic.setCurrentView("Home", null, null, null);

        Assert.assertFalse(NewRelic.markViewTiming("timeToInitialDisplay"));
        Assert.assertFalse(NewRelic.recordViewTiming("timeToInitialDisplay", 5));
        Assert.assertFalse(NewRelic.recordViewTiming("", 5));
        Assert.assertFalse(NewRelic.recordViewTiming("x", Double.NaN));
        Assert.assertFalse(NewRelic.recordViewTiming("x", -1));
        Assert.assertFalse(NewRelic.recordViewTiming("x", 600001));
        Assert.assertTrue(viewTimings().isEmpty());
    }

    @Test
    public void testViewTimingStandardNamesAreTheSameStringOnEveryAgent() {
        Assert.assertEquals("timeToFullDisplay", NewRelic.TIME_TO_FULL_DISPLAY);
        Assert.assertEquals("timeToInteractive", NewRelic.TIME_TO_INTERACTIVE);
    }

    @Test
    public void testRecordBreadCrumb() {
        Assert.assertTrue("MobileBreadcrumb event should be recorded", NewRelic.recordBreadcrumb("Name.foo"));
    }

    @Test
    public void testRecordNamedCustomEventType() {
        Map<String, Object> map = new HashMap<String, Object>();
        final String testName = "KrazyUnicódeEvént";
        Assert.assertTrue("Should create an event with a valid event type and name",
                NewRelic.recordCustomEvent("M y C ú s t ó m T y p é : 987 _ _ ", testName, map));

        Collection<AnalyticsEvent> events = eventManager.getQueuedEvents();
        AnalyticsEvent event = events.iterator().next();
        Assert.assertEquals(testName, event.getName());
        Assert.assertTrue(event.getAttributeSet().contains(new AnalyticsAttribute(AnalyticsAttribute.EVENT_NAME_ATTRIBUTE, testName)));
    }

    @Test
    public void testDistributedTraceListener() {
        final String visitedAttr = "visited";
        final TraceListener listener = new TraceListener() {
            @Override
            public void onTraceCreated(Map<String, String> requestContext) {
                requestContext.put(visitedAttr, String.valueOf(true));
            }

            @Override
            public void onSpanCreated(Map<String, String> requestContext) {
            }
        };

        TraceContext traceContext;
        FeatureFlag.disableFeature(FeatureFlag.DistributedTracing);
        nrInstance.withDistributedTraceListener(listener);
        traceContext = DistributedTracing.getInstance().startTrace(Providers.provideTransactionState());
        Assert.assertFalse(Boolean.valueOf(traceContext.getRequestContext().get(visitedAttr)));

        FeatureFlag.enableFeature(FeatureFlag.DistributedTracing);
        nrInstance.withDistributedTraceListener(null);
        traceContext = DistributedTracing.getInstance().startTrace(Providers.provideTransactionState());
        Assert.assertFalse(Boolean.valueOf(traceContext.getRequestContext().get(visitedAttr)));

        nrInstance.withDistributedTraceListener(listener);
        traceContext = DistributedTracing.getInstance().startTrace(Providers.provideTransactionState());
        Assert.assertTrue(Boolean.valueOf(traceContext.getRequestContext().get(visitedAttr)));
    }

    @Test
    public void testSetEventListener() throws Exception {
        final AtomicInteger eventsAdded = new AtomicInteger(0);
        final EventListener listener = new EventTransformAdapter() {
            @Override
            public boolean onEventAdded(AnalyticsEvent eventToBeAdded) {
                eventsAdded.incrementAndGet();
                return false;
            }
        };

        NewRelic.setEventListener(listener);
        NewRelic.recordCustomEvent("custom1", "custom", null);
        NewRelic.recordCustomEvent("custom2", "custom", null);
        NewRelic.recordCustomEvent("custom3", "custom", null);

        Assert.assertEquals(3, eventsAdded.get());
    }

    @Test
    public void testSetEventListenerAcrossAppLifecycle() throws Exception {
        final AtomicInteger managerStarted = new AtomicInteger(0);
        final AtomicInteger managerStopped = new AtomicInteger(0);
        final EventListener listener = new EventTransformAdapter() {
            @Override
            public void onStart(EventManager eventManager) {
                super.onStart(eventManager);
                managerStarted.incrementAndGet();
            }

            @Override
            public void onShutdown() {
                super.onShutdown();
                managerStopped.incrementAndGet();
            }
        };

        NewRelic.setEventListener(listener);
        Assert.assertEquals(managerStarted.get(), 0);
        Assert.assertEquals(listener, ((EventManagerImpl) eventManager).getListener());

        // b/g
        eventManager.shutdown();
        Assert.assertEquals(0, managerStarted.get());
        Assert.assertEquals(1, managerStopped.get());
        Assert.assertEquals(listener, ((EventManagerImpl) eventManager).getListener());

        // f/g
        eventManager.initialize(agentConfiguration);
        Assert.assertEquals(1, managerStarted.get());
        Assert.assertEquals(listener, ((EventManagerImpl) eventManager).getListener());

        // b/g
        eventManager.shutdown();
        Assert.assertEquals(2, managerStopped.get());
        Assert.assertEquals(listener, ((EventManagerImpl) eventManager).getListener());
    }

    @Test
    public void testEventTransformer() {
        HashMap<String, String> transforms = new HashMap<String, String>() {{
            put(/*pattern:*/ "^http(s{0,1}):\\/\\/(http).*/(\\d)\\d*", /*replace:*/ "https://httpbin.org/status/418");
        }};
        NetworkEventTransformer transformer = new NetworkEventTransformer(transforms);
        NewRelic.setEventListener(transformer);

        NetworkRequestEvent event = NetworkRequestEvent.createNetworkEvent(Providers.provideHttpTransaction());
        Assert.assertEquals("http://httpstat.us/200",
                getAttributeByName(event.getAttributeSet(), AnalyticsAttribute.REQUEST_URL_ATTRIBUTE).getStringValue());

        EventManager eventMgr = analyticsController.getEventManager();
        eventMgr.addEvent(event);

        Collection<AnalyticsEvent> events = eventMgr.getQueuedEvents();
        Collection<AnalyticsAttribute> attrs = events.iterator().next().getAttributeSet();
        Assert.assertEquals("https://httpbin.org/status/418",
                getAttributeByName(attrs, AnalyticsAttribute.REQUEST_URL_ATTRIBUTE).getStringValue());
    }

    @Test
    public void testWithDeviceID() {
        File f = spyContext.getContext().getFilesDir();
        nrInstance.withDeviceID("baad-f00d");
        Assert.assertEquals("Should set custom device ID", "baad-f00d", agentConfiguration.getDeviceID());

        nrInstance.withDeviceID("baad-f00d.baad-f00d.baad-f00d.baad-f00d.baad-f00d.baad-f00d.baad-f00d.baad-f00d.baad-f00d.");
        Assert.assertEquals("Should trim custom device ID", 40, agentConfiguration.getDeviceID().length());
        Assert.assertTrue(StatsEngine.get().getStatsMap().containsKey(MetricNames.METRIC_UUID_TRUNCATED));

        nrInstance.withDeviceID(null);
        Assert.assertEquals("Should trim custom device ID to a single space", AgentConfiguration.DEFAULT_DEVICE_UUID, agentConfiguration.getDeviceID());

        nrInstance.withDeviceID("       rightAligned");
        Assert.assertEquals("Should trim custom device ID", "rightAligned", agentConfiguration.getDeviceID());

        nrInstance.withDeviceID("       centerAligned      ");
        Assert.assertEquals("Should trim custom device ID", "centerAligned", agentConfiguration.getDeviceID());

        nrInstance.withDeviceID("             ");
        Assert.assertEquals("Should trim custom device ID to a single space", AgentConfiguration.DEFAULT_DEVICE_UUID, agentConfiguration.getDeviceID());
    }

    @Test
    public void testLogReportingFeature() throws InterruptedException {
        Assert.assertFalse("Remote logging is disabled by default", FeatureFlag.featureEnabled(FeatureFlag.LogReporting));

        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        Assert.assertTrue("LogReporting disabled by default", FeatureFlag.featureEnabled(FeatureFlag.LogReporting));

        // for testing:
        Assert.assertFalse("Remote logging is enabled by default", agentConfiguration.getLogReportingConfiguration().getLoggingEnabled());
        Assert.assertEquals("Remote logging level is DEBUG", LogLevel.DEBUG, agentConfiguration.getLogReportingConfiguration().getLogLevel());

        nrInstance.withLoggingEnabled(true)
                .withLogLevel(AgentLog.DEBUG)
                .start(spyContext.getContext());

        Thread.sleep(3000);

        Assert.assertFalse("Remote logging is not enabled", agentConfiguration.getLogReportingConfiguration().getLoggingEnabled());
        Assert.assertEquals("Remote logging level is updated", LogLevel.DEBUG, agentConfiguration.getLogReportingConfiguration().getLogLevel());
    }

    @Test
    public void testLogError() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        nrInstance.start(spyContext.getContext());
        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        LogReporting.setLogger(Mockito.spy(LogReporting.getLogger()));
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        final String msg = "error message";
        NewRelic.logError(msg);
        verify(remoteLogger, times(1)).log(LogLevel.ERROR, msg);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.ERROR, msg, null, null);

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.ERROR.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertTrue(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testLogWarning() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        nrInstance.start(spyContext.getContext());
        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        LogReporting.setLogger(Mockito.spy(LogReporting.getLogger()));
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        final String msg = "warning message";
        NewRelic.logWarning(msg);
        verify(remoteLogger, times(1)).log(LogLevel.WARN, msg);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.WARN, msg, null, null);

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.WARN.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertTrue(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testLogInfo() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        nrInstance.start(spyContext.getContext());
        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        LogReporting.setLogger(Mockito.spy(LogReporting.getLogger()));
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        final String msg = "info message";
        NewRelic.logInfo(msg);
        verify(remoteLogger, times(1)).log(LogLevel.INFO, msg);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.INFO, msg, null, null);

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.INFO.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertTrue(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testLogVerbose() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        nrInstance.start(spyContext.getContext());
        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        LogReporting.setLogger(Mockito.spy(LogReporting.getLogger()));
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        final String msg = "verbose message";
        NewRelic.logVerbose(msg);
        verify(remoteLogger, times(1)).log(LogLevel.VERBOSE, msg);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.VERBOSE, msg, null, null);

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.VERBOSE.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertTrue(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testLogDebug() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        nrInstance.start(spyContext.getContext());
        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        LogReporting.setLogger(Mockito.spy(LogReporting.getLogger()));
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        final String msg = "debug message";
        NewRelic.logDebug(msg);
        verify(remoteLogger, times(1)).log(LogLevel.DEBUG, msg);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.DEBUG, msg, null, null);

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.DEBUG.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertTrue(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testLog() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        nrInstance.start(spyContext.getContext());

        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        LogReporting.setLogger(Mockito.spy(LogReporting.getLogger()));
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        final String msg = "debug log message";
        NewRelic.log(LogLevel.DEBUG, msg);
        verify(remoteLogger, times(1)).log(LogLevel.DEBUG, msg);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.DEBUG, msg, null, null);

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.DEBUG.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertTrue(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testLogThrowable() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        nrInstance.start(spyContext.getContext());

        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        LogReporting.setLogger(Mockito.spy(LogReporting.getLogger()));
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        final String msg = "An info log message with throwable";
        Throwable throwable = new RuntimeException(msg);
        NewRelic.logThrowable(LogLevel.INFO, msg, throwable);
        verify(remoteLogger, times(1)).logThrowable(LogLevel.INFO, msg, throwable);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.INFO, msg, throwable, null);

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "logThrowable/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.INFO.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertTrue(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testLogAttributes() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        nrInstance.start(spyContext.getContext());

        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        LogReporting.setLogger(Mockito.spy(LogReporting.getLogger()));
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        // Gson will not serialize anonymous maps
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("level", "WARN");
        attributes.put("message", "A stern WARNing");
        attributes.put("cheddar", "wensleydale");

        NewRelic.logAttributes(attributes);
        verify(remoteLogger, times(1)).logAttributes(attributes);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(any(LogLevel.class), anyString(), nullable(Throwable.class), anyMap());

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "logAttributes/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.WARN.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertTrue(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testLogAll() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);

        // Gson will not serialize anonymous maps
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("level", "dEbUg");
        attributes.put("message", "Debug log message attributes with throwable");
        attributes.put("cheddar", "stilton");

        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        final String msg = (String) attributes.get("message");
        Throwable throwable = new RuntimeException(msg);
        NewRelic.logAll(throwable, attributes);
        verify(remoteLogger, times(1)).logAll(throwable, attributes);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(any(LogLevel.class), anyString(), any(Throwable.class), anyMap());

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "logAll/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.DEBUG.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertTrue(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testLogWithRemoteLoggingDisabled() {
        FeatureFlag.disableFeature(FeatureFlag.LogReporting);
        nrInstance.start(spyContext.getContext());

        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        RemoteLogger remoteLogger = Mockito.spy((RemoteLogger) LogReporting.getLogger());

        AgentLog agentLogger = Mockito.spy(AgentLogManager.getAgentLog());
        AgentLogManager.setAgentLog(agentLogger);

        final String msg = "error log message";
        NewRelic.log(LogLevel.ERROR, msg);
        verify(remoteLogger, never()).log(LogLevel.ERROR, msg);
        verify(remoteLogger, never()).appendToWorkingLogfile(LogLevel.ERROR, msg, null, null);

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.DEBUG.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertFalse(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testLogWithLoggingDisabled() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        nrInstance.start(spyContext.getContext());

        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        LogReporting.setLogger(Mockito.spy(LogReporting.getLogger()));
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        AgentLog agentLogger = Mockito.spy(AgentLogManager.getAgentLog());
        AgentLogManager.setAgentLog(agentLogger);

        // disable remote logging
        LogReporting.setLogLevel(LogLevel.NONE);

        final String msg = "error log message";
        NewRelic.log(LogLevel.ERROR, msg);
        verify(agentLogger, never()).error(msg);
        verify(remoteLogger, never()).log(LogLevel.ERROR, msg);
        verify(remoteLogger, never()).appendToWorkingLogfile(LogLevel.ERROR, msg, null, null);

        final String metricName = MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.DEBUG.name())
                .replace("<framework>/<frameworkVersion>/", "");

        Assert.assertFalse(StatsEngine.notice().getStatsMap().containsKey(metricName));
    }

    @Test
    public void testRemoteLoggingBeforeAgentStart() {
        // Gson will not serialize anonymous maps
        final Map<String, Object> attrs = new HashMap<String, Object>();

        attrs.put("level", "DEBUG");
        attrs.put("message", "This is a debug message");

        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);

        // call API prior to starting the agent
        NewRelic.logAll(new RuntimeException("LogReporting stopped"), attrs);

        // start the agent w/LogReporting enabled
        nrInstance.start(spyContext.getContext());

        // call API after starting the agent
        NewRelic.logAll(new RuntimeException("LogReporting started"), attrs);
    }

    @Test
    public void testToggleRemoteLogging() {
        FeatureFlag.enableFeature(FeatureFlag.LogReporting);

        nrInstance.start(spyContext.getContext());
        Assert.assertTrue(LogReporting.getLogger() instanceof RemoteLogger);
        Assert.assertTrue("LogReporting is enabled", LogReporting.isRemoteLoggingEnabled());

        FeatureFlag.disableFeature(FeatureFlag.LogReporting);
        Assert.assertFalse(LogReporting.isRemoteLoggingEnabled());

        FeatureFlag.enableFeature(FeatureFlag.LogReporting);
        Assert.assertTrue("LogReporting enabled by feature flag", LogReporting.isRemoteLoggingEnabled());

        LogReporting.setLogLevel(LogLevel.NONE);
        Assert.assertFalse(LogReporting.isRemoteLoggingEnabled());
    }

    @Test
    public void testLogWithInvalidParameters() {
        RemoteLogger remoteLogger = (RemoteLogger) LogReporting.getLogger();

        Mockito.reset(remoteLogger);
        NewRelic.logError(null);
        verify(remoteLogger, times(1)).log(LogLevel.ERROR, null);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.ERROR, LogReporting.INVALID_MSG, null, null);

        Mockito.reset(remoteLogger);
        NewRelic.logWarning(null);
        verify(remoteLogger, times(1)).log(LogLevel.WARN, null);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.WARN, LogReporting.INVALID_MSG, null, null);

        Mockito.reset(remoteLogger);
        NewRelic.logInfo(null);
        verify(remoteLogger, times(1)).log(LogLevel.INFO, null);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.INFO, LogReporting.INVALID_MSG, null, null);

        Mockito.reset(remoteLogger);
        NewRelic.logVerbose(null);
        verify(remoteLogger, times(1)).log(LogLevel.VERBOSE, null);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.VERBOSE, LogReporting.INVALID_MSG, null, null);

        Mockito.reset(remoteLogger);
        NewRelic.logDebug(null);
        verify(remoteLogger, times(1)).log(LogLevel.DEBUG, null);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.DEBUG, LogReporting.INVALID_MSG, null, null);

        Mockito.reset(remoteLogger);
        NewRelic.log(LogLevel.DEBUG, null);
        verify(remoteLogger, times(1)).log(LogLevel.DEBUG, null);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(LogLevel.DEBUG, LogReporting.INVALID_MSG, null, null);

        Mockito.reset(remoteLogger);
        NewRelic.logThrowable(LogLevel.DEBUG, null, null);
        verify(remoteLogger, times(1)).logThrowable(LogLevel.DEBUG, null, null);
        verify(remoteLogger, times(1)).appendToWorkingLogfile(any(LogLevel.class), isNull(), any(IllegalArgumentException.class), isNull());

        Mockito.reset(remoteLogger);
        NewRelic.logAttributes(null);
        verify(remoteLogger, times(1)).logAttributes(anyMap());
        verify(remoteLogger, times(1)).appendToWorkingLogfile(any(LogLevel.class), anyString(), isNull(), anyMap());

        Mockito.reset(remoteLogger);
        NewRelic.logAll(null, null);
        verify(remoteLogger, times(1)).logAll(any(IllegalArgumentException.class), anyMap());
        verify(remoteLogger, times(1)).appendToWorkingLogfile(any(LogLevel.class), anyString(), any(IllegalArgumentException.class), anyMap());
    }

    @Test
    public void testSetMaxOfflineStorageSize() {
        OfflineStorage offlineStorageInstance = new OfflineStorage(spyContext.getContext());
        double defaultSize0 = offlineStorageInstance.getOfflineStorageSize();
        Assert.assertEquals(100 * 1024 * 1024, defaultSize0, 0);

        NewRelic.setMaxOfflineStorageSize(-1);

        double defaultSize1 = offlineStorageInstance.getOfflineStorageSize();
        Assert.assertEquals(100 * 1024 * 1024, defaultSize1, 0);

        NewRelic.setMaxOfflineStorageSize(10);
        double defaultSize2 = offlineStorageInstance.getOfflineStorageSize();
        Assert.assertEquals(10, defaultSize2, 0);
    }

    private static class StubAnalyticsAttributeStore implements AnalyticsAttributeStore {

        @Override
        public boolean store(AnalyticsAttribute attribute) {
            return true;
        }

        @Override
        public List<AnalyticsAttribute> fetchAll() {
            return new ArrayList<AnalyticsAttribute>();
        }

        @Override
        public int count() {
            return 0;
        }

        @Override
        public void clear() {
        }

        @Override
        public void delete(AnalyticsAttribute attribute) {
        }

        @Override
        public String getRootPath() {
            return "";
        }
    }

    private static class TestHarvest extends Harvest {
        public TestHarvest() {
        }

        public HarvestData getHarvestData() {
            return harvestData;
        }
    }

    private class TestCustomMetricMeasurementConsumer extends CustomMetricMeasurementConsumer {
        @Override
        protected void addMetric(Metric newMetric) {
            super.addMetric(newMetric);
        }
    }

    private URLConnection provideUrlConnection() {
        URLConnection urlConnection = null;
        try {
            final URL url = new URL(APP_URL);
            urlConnection = url.openConnection();
        } catch (IOException e) {
        }

        urlConnection.setRequestProperty(Constants.Network.CONTENT_TYPE_HEADER, Constants.Network.ContentType.URL_ENCODED);

        return urlConnection;
    }

    private Metric findMetricByName(List<Metric> metrics, String name) {
        return metrics.stream()
                .filter(metric -> metric.getName().toLowerCase().contains(name.toLowerCase()))
                .findFirst()
                .orElse(null);
    }

    static public AnalyticsAttribute getAttributeByName(Collection<AnalyticsAttribute> attributes, String name) {
        return attributes.stream()
                .filter(analyticsAttribute -> analyticsAttribute.getName().equalsIgnoreCase(name))
                .findFirst()
                .orElse(null);
    }
}
