/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android;

import com.newrelic.agent.android.analytics.TestEventStore;
import com.newrelic.agent.android.sessionReplay.SessionReplayConfiguration;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

public class AgentConfigurationTest {

    static final String appToken = "AA284dbe44f6b0be1c0f53cdb97f10624400a01111";

    AgentConfiguration agentConfiguration;

    @Before
    public void setUp() throws Exception {
        agentConfiguration = new AgentConfiguration();
    }

    @Test
    public void shouldParseRegionSpecifierFromApplicationToken() {
        String region;

        region = agentConfiguration.parseRegionFromApplicationToken(appToken);
        Assert.assertNull(region);

        region = agentConfiguration.parseRegionFromApplicationToken("eu01xx" + appToken);
        Assert.assertEquals("eu01", region);

        region = agentConfiguration.parseRegionFromApplicationToken("jpxx" + appToken);
        Assert.assertEquals("jp", region);

        region = agentConfiguration.parseRegionFromApplicationToken("xtestx" + appToken);
        Assert.assertEquals("xtest", region);

        region = agentConfiguration.parseRegionFromApplicationToken("xtest" + appToken);
        Assert.assertNull(region);

        region = agentConfiguration.parseRegionFromApplicationToken("eu01x");
        Assert.assertEquals("eu01", region);

        region = agentConfiguration.parseRegionFromApplicationToken("jpx");
        Assert.assertEquals("jp", region);

        region = agentConfiguration.parseRegionFromApplicationToken("gov66xx");
        Assert.assertEquals("gov66", region);

        // Edge-case: leading spaces
        region = agentConfiguration.parseRegionFromApplicationToken("  x" + appToken);
        Assert.assertEquals("  ", region);

        region = agentConfiguration.parseRegionFromApplicationToken("  xx" + appToken);
        Assert.assertEquals("  ", region);

        // More tests: https://source.datanerd.us/agents/cross_agent_tests/blob/master/collector_hostname.json
    }

    @Test
    public void shouldGetRegionalCollectorFromLicenseKey() {
        String collectorHost;

        collectorHost = agentConfiguration.getRegionalCollectorFromLicenseKey(appToken);
        Assert.assertEquals(collectorHost, agentConfiguration.getDefaultCollectorHost());

        collectorHost = agentConfiguration.getRegionalCollectorFromLicenseKey("eu01xx" + appToken);
        Assert.assertEquals("mobile-collector.eu01.nr-data.net", collectorHost);

        collectorHost = agentConfiguration.getRegionalCollectorFromLicenseKey("jpxx" + appToken);
        Assert.assertEquals("mobile-collector.jp.nr-data.net", collectorHost);

        collectorHost = agentConfiguration.getRegionalCollectorFromLicenseKey("xtestx" + appToken);
        Assert.assertEquals("mobile-collector.xtest.nr-data.net", collectorHost);

        collectorHost = agentConfiguration.getRegionalCollectorFromLicenseKey("xtest" + appToken);
        Assert.assertEquals(collectorHost, agentConfiguration.getDefaultCollectorHost());

        // Return default collector host, event with bad app token
        collectorHost = agentConfiguration.getRegionalCollectorFromLicenseKey("gov66x");
        Assert.assertEquals("mobile-collector.gov66.nr-data.net", collectorHost);

        // Edge-case: leading spaces
        collectorHost = agentConfiguration.getRegionalCollectorFromLicenseKey("  x" + appToken);
        Assert.assertEquals(collectorHost, "mobile-collector.  .nr-data.net");

        collectorHost = agentConfiguration.getRegionalCollectorFromLicenseKey("  xx" + appToken);
        Assert.assertEquals("mobile-collector.  .nr-data.net", collectorHost);

        // region aware key with more than one identifier
        collectorHost = agentConfiguration.getRegionalCollectorFromLicenseKey("eu01xeu02x" + appToken);
        Assert.assertEquals(collectorHost, "mobile-collector.eu01.nr-data.net");

        collectorHost = agentConfiguration.getRegionalCollectorFromLicenseKey("jpxeu02x" + appToken);
        Assert.assertEquals(collectorHost, "mobile-collector.jp.nr-data.net");

        // More tests: https://source.datanerd.us/agents/cross_agent_tests/blob/master/collector_hostname.json
    }

    @Test
    public void shouldGetFedRampCollector() {
        agentConfiguration.setApplicationToken(appToken);
        Assert.assertEquals(agentConfiguration.getCollectorHost(), agentConfiguration.getDefaultCollectorHost());
        Assert.assertEquals(agentConfiguration.getCrashCollectorHost(), agentConfiguration.getDefaultCrashCollectorHost());

        FeatureFlag.enableFeature(FeatureFlag.FedRampEnabled);
        agentConfiguration.setApplicationToken(appToken);
        Assert.assertEquals(agentConfiguration.getCollectorHost(), agentConfiguration.getFedRampCollectorHost());
        Assert.assertEquals(agentConfiguration.getCrashCollectorHost(), agentConfiguration.getFedRampCrashCollectorHost());

        FeatureFlag.resetFeatures();
        agentConfiguration.setApplicationToken(appToken);
        Assert.assertEquals(agentConfiguration.getCollectorHost(), agentConfiguration.getDefaultCollectorHost());
        Assert.assertEquals(agentConfiguration.getCrashCollectorHost(), agentConfiguration.getDefaultCrashCollectorHost());
    }

    @Test
    public void shouldAllowCollectorOverride() {
        agentConfiguration.setApplicationToken("eu01xx" + appToken);
        Assert.assertEquals(agentConfiguration.getCollectorHost(), "mobile-collector.eu01.nr-data.net");
        Assert.assertEquals(agentConfiguration.getCrashCollectorHost(), "mobile-crash.eu01.nr-data.net");

        agentConfiguration.setApplicationToken("jpxx" + appToken);
        Assert.assertEquals(agentConfiguration.getCollectorHost(), "mobile-collector.jp.nr-data.net");
        Assert.assertEquals(agentConfiguration.getCrashCollectorHost(), "mobile-crash.jp.nr-data.net");

        agentConfiguration.setCollectorHost("staging-mobile-collector");
        Assert.assertEquals(agentConfiguration.getCollectorHost(), "staging-mobile-collector");

        agentConfiguration.setCrashCollectorHost("staging-mobile-crash");
        Assert.assertEquals(agentConfiguration.getCrashCollectorHost(), "staging-mobile-crash");
    }

    @Test
    public void shouldParseApplicationToken() {
        agentConfiguration.setApplicationToken(appToken);
        Assert.assertEquals(agentConfiguration.getApplicationToken(), appToken);
        Assert.assertEquals(agentConfiguration.getCollectorHost(), agentConfiguration.getDefaultCollectorHost());
        Assert.assertEquals(agentConfiguration.getCrashCollectorHost(), agentConfiguration.getDefaultCrashCollectorHost());

        agentConfiguration.setApplicationToken("eu01xx" + appToken);
        Assert.assertEquals(agentConfiguration.getApplicationToken(), "eu01xx" + appToken);
        Assert.assertEquals(agentConfiguration.getCollectorHost(), "mobile-collector.eu01.nr-data.net");
        Assert.assertEquals(agentConfiguration.getCrashCollectorHost(), "mobile-crash.eu01.nr-data.net");

        agentConfiguration.setApplicationToken("jpxx" + appToken);
        Assert.assertEquals(agentConfiguration.getApplicationToken(), "jpxx" + appToken);
        Assert.assertEquals(agentConfiguration.getCollectorHost(), "mobile-collector.jp.nr-data.net");
        Assert.assertEquals(agentConfiguration.getCrashCollectorHost(), "mobile-crash.jp.nr-data.net");
    }

    @Test
    public void shouldParseFlutterApplicationFramework() {
        agentConfiguration.setApplicationFramework(ApplicationFramework.Flutter);
        Assert.assertEquals(agentConfiguration.getApplicationFramework(), ApplicationFramework.Flutter);
    }

    @Test
    public void applicationFrameworkIsNotExplicitByDefault() {
        Assert.assertFalse(agentConfiguration.isApplicationFrameworkExplicit());
        Assert.assertEquals(ApplicationFramework.Native, agentConfiguration.getApplicationFramework());
    }

    @Test
    public void settingApplicationFrameworkMarksItExplicit() {
        agentConfiguration.setApplicationFramework(ApplicationFramework.Native);
        Assert.assertTrue(agentConfiguration.isApplicationFrameworkExplicit());
    }

    @Test
    public void settingNullApplicationFrameworkDoesNotMarkItExplicit() {
        agentConfiguration.setApplicationFramework(null);
        Assert.assertFalse(agentConfiguration.isApplicationFrameworkExplicit());
    }

    @Test
    public void settingNullApplicationFrameworkNeverLeavesItNull() {
        agentConfiguration.setApplicationFramework(null);
        Assert.assertEquals(ApplicationFramework.Native, agentConfiguration.getApplicationFramework());
    }

    @Test
    public void settingNullApplicationFrameworkAfterADetectionFallsBackToNative() {
        agentConfiguration.applyDetectedApplicationFramework(ApplicationFramework.Flutter);

        agentConfiguration.setApplicationFramework(null);

        Assert.assertEquals(ApplicationFramework.Native, agentConfiguration.getApplicationFramework());
        Assert.assertFalse(agentConfiguration.isApplicationFrameworkExplicit());
    }

    @Test
    public void settingNullApplicationFrameworkAfterAnExplicitOneClearsIt() {
        agentConfiguration.setApplicationFramework(ApplicationFramework.Cordova);

        agentConfiguration.setApplicationFramework(null);

        Assert.assertEquals(ApplicationFramework.Native, agentConfiguration.getApplicationFramework());
        Assert.assertFalse(agentConfiguration.isApplicationFrameworkExplicit());
    }

    @Test
    public void detectedApplicationFrameworkIsAppliedWithoutMarkingItExplicit() {
        final String versionBefore = agentConfiguration.getApplicationFrameworkVersion();

        agentConfiguration.applyDetectedApplicationFramework(ApplicationFramework.Flutter);

        Assert.assertEquals(ApplicationFramework.Flutter, agentConfiguration.getApplicationFramework());
        Assert.assertEquals(versionBefore, agentConfiguration.getApplicationFrameworkVersion());
        Assert.assertFalse(agentConfiguration.isApplicationFrameworkExplicit());
    }

    @Test
    public void explicitCallAfterDetectionOverridesAndMarksItExplicit() {
        agentConfiguration.applyDetectedApplicationFramework(ApplicationFramework.Flutter);
        agentConfiguration.setApplicationFramework(ApplicationFramework.ReactNative);

        Assert.assertEquals(ApplicationFramework.ReactNative, agentConfiguration.getApplicationFramework());
        Assert.assertTrue(agentConfiguration.isApplicationFrameworkExplicit());
    }

    @Test
    public void shouldParseCapacitorApplicationFramework() {
        agentConfiguration.setApplicationFramework(ApplicationFramework.Capacitor);
        Assert.assertEquals(agentConfiguration.getApplicationFramework(), ApplicationFramework.Capacitor);
    }

    @Test
    public void shouldParseXamarinApplicationFramework() {
        agentConfiguration.setApplicationFramework(ApplicationFramework.Xamarin);
        Assert.assertEquals(agentConfiguration.getApplicationFramework(), ApplicationFramework.Xamarin);
    }

    @Test
    public void shouldParseUnityApplicationFramework() {
        agentConfiguration.setApplicationFramework(ApplicationFramework.Unity);
        Assert.assertEquals(agentConfiguration.getApplicationFramework(), ApplicationFramework.Unity);
    }

    @Test
    public void shouldParseUnrealApplicationFramework() {
        agentConfiguration.setApplicationFramework(ApplicationFramework.Unreal);
        Assert.assertEquals(agentConfiguration.getApplicationFramework(), ApplicationFramework.Unreal);
    }

    @Test
    public void testSetEventStore() {
        agentConfiguration.setEventStore(new TestEventStore());
        Assert.assertNotNull(agentConfiguration.getEventStore());
    }

    @Test
    public void shouldReturnSingletonInstanceWhenGetInstanceIsCalledMultipleTimes() {
        AgentConfiguration instance1 = AgentConfiguration.getInstance();
        AgentConfiguration instance2 = AgentConfiguration.getInstance();
        AgentConfiguration instance3 = AgentConfiguration.getInstance();

        Assert.assertSame(instance1, instance2);
        Assert.assertSame(instance2, instance3);
        Assert.assertSame(instance1, instance3);
        Assert.assertNotNull(instance1);
    }

    @Test
    public void shouldInitializeMobileSessionReplayConfigurationWithDefaultValues() {
        AgentConfiguration config = new AgentConfiguration();
        Assert.assertNotNull(config.getSessionReplayConfiguration());
        Assert.assertEquals(new SessionReplayConfiguration(), config.getSessionReplayConfiguration());
    }

    @Test
    public void shouldHandleNullInputGracefullyWhenSetMobileSessionReplayConfigurationIsCalledWithNull() {
        AgentConfiguration config = new AgentConfiguration();
        SessionReplayConfiguration originalConfig = config.getSessionReplayConfiguration();

        config.setSessionReplayConfiguration(null);

        Assert.assertNull(config.getSessionReplayConfiguration());
        Assert.assertNotSame(originalConfig, config.getSessionReplayConfiguration());
    }

    @Test
    public void shouldLazilyInitializeSessionId() {
        AgentConfiguration config = new AgentConfiguration();
        // Session ID should be generated lazily when getSessionID() is called
        String sessionId1 = config.getSessionID();
        Assert.assertNotNull(sessionId1);
        Assert.assertFalse(sessionId1.isEmpty());

        // Subsequent calls should return the same session ID
        String sessionId2 = config.getSessionID();
        Assert.assertEquals(sessionId1, sessionId2);
    }

    @Test
    public void shouldGenerateNewSessionIdWhenProvideSessionIdIsCalled() {
        AgentConfiguration config = new AgentConfiguration();
        String sessionId1 = config.getSessionID();
        Assert.assertNotNull(sessionId1);

        // provideSessionId() should generate a new session ID
        String sessionId2 = config.provideSessionId();
        Assert.assertNotNull(sessionId2);
        Assert.assertNotEquals(sessionId1, sessionId2);

        // getSessionID() should now return the new session ID
        String sessionId3 = config.getSessionID();
        Assert.assertEquals(sessionId2, sessionId3);
    }

    @Test
    public void applyDetectedApplicationFrameworkVersionSetsTheVersionWithoutMarkingTheFrameworkExplicit() {
        final AgentConfiguration configuration = new AgentConfiguration();

        configuration.applyDetectedApplicationFrameworkVersion(" 1.3.5 ");

        Assert.assertEquals("1.3.5", configuration.getApplicationFrameworkVersion());
        Assert.assertFalse(configuration.isApplicationFrameworkExplicit());
    }

    @Test
    public void applyDetectedApplicationFrameworkVersionIgnoresNullAndBlank() {
        final AgentConfiguration configuration = new AgentConfiguration();
        final String before = configuration.getApplicationFrameworkVersion();

        configuration.applyDetectedApplicationFrameworkVersion(null);
        configuration.applyDetectedApplicationFrameworkVersion("   ");

        Assert.assertEquals(before, configuration.getApplicationFrameworkVersion());
    }

    @Test
    public void applyDetectedApplicationFrameworkWithNullFallsBackToNativeAndStaysNotExplicit() {
        final AgentConfiguration configuration = new AgentConfiguration();
        configuration.applyDetectedApplicationFramework(ApplicationFramework.Flutter);

        configuration.applyDetectedApplicationFramework(null);

        Assert.assertEquals(ApplicationFramework.Native, configuration.getApplicationFramework());
        Assert.assertFalse(configuration.isApplicationFrameworkExplicit());
    }

    @Test
    public void testIsCustomCollectorHost() {
        Assert.assertFalse(AgentConfiguration.isCustomCollectorHost("mobile-collector.newrelic.com"));
        Assert.assertFalse(AgentConfiguration.isCustomCollectorHost("mobile-crash.newrelic.com"));
        Assert.assertFalse(AgentConfiguration.isCustomCollectorHost("gov-mobile-collector.newrelic.com"));
        Assert.assertFalse(AgentConfiguration.isCustomCollectorHost("mobile-collector.eu01.nr-data.net"));
        Assert.assertFalse(AgentConfiguration.isCustomCollectorHost("mobile-crash.eu01.nr-data.net"));
        Assert.assertTrue(AgentConfiguration.isCustomCollectorHost("my-collector.example.com"));
        Assert.assertFalse(AgentConfiguration.isCustomCollectorHost(null));
        Assert.assertFalse(AgentConfiguration.isCustomCollectorHost(""));
        Assert.assertFalse(AgentConfiguration.isCustomCollectorHost("mobile-collector.NewRelic.COM"));
        Assert.assertFalse(AgentConfiguration.isCustomCollectorHost("mobile-collector.EU01.NR-DATA.NET"));
    }
}
