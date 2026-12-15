/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android;

import static com.newrelic.agent.android.FeatureFlag.AnalyticsEvents;
import static com.newrelic.agent.android.FeatureFlag.AppStartMetrics;
import static com.newrelic.agent.android.FeatureFlag.ApplicationExitReporting;
import static com.newrelic.agent.android.FeatureFlag.BackgroundReporting;
import static com.newrelic.agent.android.FeatureFlag.CrashReporting;
import static com.newrelic.agent.android.FeatureFlag.DefaultInteractions;
import static com.newrelic.agent.android.FeatureFlag.DistributedTracing;
import static com.newrelic.agent.android.FeatureFlag.EventPersistence;
import static com.newrelic.agent.android.FeatureFlag.FedRampEnabled;
import static com.newrelic.agent.android.FeatureFlag.HandledExceptions;
import static com.newrelic.agent.android.FeatureFlag.HttpResponseBodyCapture;
import static com.newrelic.agent.android.FeatureFlag.InteractionTracing;
import static com.newrelic.agent.android.FeatureFlag.JSError;
import static com.newrelic.agent.android.FeatureFlag.LogReporting;
import static com.newrelic.agent.android.FeatureFlag.NetworkErrorRequests;
import static com.newrelic.agent.android.FeatureFlag.NetworkRequests;
import static com.newrelic.agent.android.FeatureFlag.OfflineStorage;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

public class FeatureFlagTest {
    @Before
    public void setUp() throws Exception {
        FeatureFlag.resetFeatures();
    }

    @Test
    public void enableFeature() throws Exception {
        Assert.assertTrue("HandledExceptions is disabled by default", FeatureFlag.featureEnabled(HandledExceptions));
        FeatureFlag.enableFeature(HandledExceptions);
        Assert.assertTrue("HandledExceptions is now enabled", FeatureFlag.featureEnabled(HandledExceptions));
    }

    @Test
    public void disableFeature() throws Exception {
        Assert.assertTrue("CrashReporting is enabled by default", FeatureFlag.featureEnabled(CrashReporting));
        FeatureFlag.disableFeature(CrashReporting);
        Assert.assertTrue("HandledExceptions is now enabled", FeatureFlag.featureEnabled(HandledExceptions));
    }

    @Test
    public void featureEnabled() throws Exception {
        Assert.assertTrue("HandledExceptions is disabled by default", FeatureFlag.featureEnabled(HandledExceptions));
        FeatureFlag.enableFeature(HandledExceptions);
        Assert.assertTrue("CrashReporting is now disabled", FeatureFlag.featureEnabled(CrashReporting));
    }

    @Test
    public void defaultEnabledFeatures() throws Exception {
        Assert.assertTrue("HttpResponseBodyCapture is enabled by default", FeatureFlag.featureEnabled(HttpResponseBodyCapture));
        Assert.assertTrue("CrashReporting is enabled by default", FeatureFlag.featureEnabled(CrashReporting));
        Assert.assertTrue("AnalyticsEvents is enabled by default", FeatureFlag.featureEnabled(AnalyticsEvents));
        Assert.assertTrue("InteractionTracing is enabled by default", FeatureFlag.featureEnabled(InteractionTracing));
        Assert.assertTrue("DefaultInteractions is enabled by default", FeatureFlag.featureEnabled(DefaultInteractions));
        Assert.assertTrue("NetworkErrorRequests is enabled by default", FeatureFlag.featureEnabled(NetworkErrorRequests));
        Assert.assertTrue("HandledExceptions is enabled by default", FeatureFlag.featureEnabled(HandledExceptions));
        Assert.assertTrue("JSError is enabled by default", FeatureFlag.featureEnabled(JSError));
        Assert.assertTrue("NetworkRequests is enabled by default", FeatureFlag.featureEnabled(NetworkRequests));
        Assert.assertTrue("Distributed tracing is enabled by default", FeatureFlag.featureEnabled(DistributedTracing));
        Assert.assertTrue("AppStartMetrics is enabled by default", FeatureFlag.featureEnabled(AppStartMetrics));
        Assert.assertTrue("ApplicationExitReporting is enabled by default", FeatureFlag.featureEnabled(ApplicationExitReporting));
        Assert.assertTrue("LogReporting is enabled by default", FeatureFlag.featureEnabled(LogReporting));
        Assert.assertTrue("EventPersistence is enabled by default", FeatureFlag.featureEnabled(EventPersistence));
    }

    @Test
    public void defaultDisabledFeatures() throws Exception {
        Assert.assertFalse("FedRamp is disabled by default", FeatureFlag.featureEnabled(FedRampEnabled));
        Assert.assertFalse("OfflineStorage is disabled by default", FeatureFlag.featureEnabled(OfflineStorage));
        Assert.assertFalse("BackgroundReporting is disabled by default", FeatureFlag.featureEnabled(BackgroundReporting));
        Assert.assertFalse("AutomaticMobileViews is disabled by default", FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews));
        Assert.assertFalse("ManualMobileViews is disabled by default", FeatureFlag.featureEnabled(FeatureFlag.ManualMobileViews));
    }

    @Test
    public void mobileViewFlagsAreIndependent() throws Exception {
        FeatureFlag.enableFeature(FeatureFlag.AutomaticMobileViews);
        Assert.assertTrue(FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews));
        Assert.assertFalse(FeatureFlag.featureEnabled(FeatureFlag.ManualMobileViews));

        FeatureFlag.disableFeature(FeatureFlag.AutomaticMobileViews);
        FeatureFlag.enableFeature(FeatureFlag.ManualMobileViews);
        Assert.assertTrue(FeatureFlag.featureEnabled(FeatureFlag.ManualMobileViews));
        Assert.assertFalse(FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews));

        FeatureFlag.resetFeatures();
        Assert.assertFalse(FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews));
        Assert.assertFalse(FeatureFlag.featureEnabled(FeatureFlag.ManualMobileViews));
    }

    @Test
    public void resetFeatureFlags() throws Exception {
        Assert.assertTrue("NetworkRequests is enabled by default", FeatureFlag.featureEnabled(NetworkRequests));
        FeatureFlag.disableFeature(NetworkRequests);
        Assert.assertFalse("NetworkRequests is now disabled", FeatureFlag.featureEnabled(NetworkRequests));

        Assert.assertTrue("NetworkErrorRequests is enabled by default", FeatureFlag.featureEnabled(NetworkErrorRequests));
        FeatureFlag.disableFeature(NetworkErrorRequests);
        Assert.assertFalse("NetworkErrorRequests is now disabled", FeatureFlag.featureEnabled(NetworkErrorRequests));

        Assert.assertTrue("CrashReporting is enabled by default", FeatureFlag.featureEnabled(CrashReporting));
        FeatureFlag.disableFeature(CrashReporting);
        Assert.assertFalse("CrashReporting is now disabled", FeatureFlag.featureEnabled(CrashReporting));

        Assert.assertTrue("DistributedTracing is enabled by default", FeatureFlag.featureEnabled(DistributedTracing));
        FeatureFlag.disableFeature(DistributedTracing);
        Assert.assertFalse("Distributed tracing is now disabled", FeatureFlag.featureEnabled(DistributedTracing));

        Assert.assertTrue("LogReporting is enabled by default", FeatureFlag.featureEnabled(LogReporting));
        FeatureFlag.disableFeature(LogReporting);
        Assert.assertFalse("LogReporting is now disabled", FeatureFlag.featureEnabled(LogReporting));

        Assert.assertFalse("FedRamp is disabled by default", FeatureFlag.featureEnabled(FedRampEnabled));
        FeatureFlag.enableFeature(FedRampEnabled);
        Assert.assertTrue("FedRampEnabled is now enabled", FeatureFlag.featureEnabled(FedRampEnabled));

        Assert.assertTrue("AppStartMetrics is enabled by default", FeatureFlag.featureEnabled(AppStartMetrics));
        FeatureFlag.disableFeature(AppStartMetrics);
        Assert.assertFalse("AppStartMetrics is now disabled", FeatureFlag.featureEnabled(AppStartMetrics));

        Assert.assertTrue("ApplicationExitReporting is enabled by default", FeatureFlag.featureEnabled(ApplicationExitReporting));
        FeatureFlag.disableFeature(ApplicationExitReporting);
        Assert.assertFalse("ApplicationExitReporting is now disabled", FeatureFlag.featureEnabled(ApplicationExitReporting));

        Assert.assertTrue("JSError is enabled by default", FeatureFlag.featureEnabled(JSError));
        FeatureFlag.disableFeature(JSError);
        Assert.assertFalse("JSError is now disabled", FeatureFlag.featureEnabled(JSError));

        FeatureFlag.resetFeatures();
        Assert.assertTrue("CrashReporting is now enabled", FeatureFlag.featureEnabled(CrashReporting));
        Assert.assertTrue("NetworkRequests is now enabled", FeatureFlag.featureEnabled(NetworkRequests));
        Assert.assertTrue("NetworkErrorRequests is now enabled", FeatureFlag.featureEnabled(NetworkErrorRequests));
        Assert.assertTrue("Distributed tracing is now enabled", FeatureFlag.featureEnabled(DistributedTracing));
        Assert.assertTrue("AppStartMetrics is now enabled", FeatureFlag.featureEnabled(AppStartMetrics));
        Assert.assertTrue("ApplicationExitReporting is now enabled", FeatureFlag.featureEnabled(ApplicationExitReporting));
        Assert.assertTrue("LogReporting is now enabled", FeatureFlag.featureEnabled(LogReporting));
        Assert.assertTrue("JSError is now enabled", FeatureFlag.featureEnabled(JSError));
        Assert.assertTrue("EventPersistence is disabled by default", FeatureFlag.featureEnabled(EventPersistence));

        Assert.assertFalse("FedRamp is disabled by default", FeatureFlag.featureEnabled(FedRampEnabled));
        Assert.assertFalse("OfflineStorage is disabled by default", FeatureFlag.featureEnabled(OfflineStorage));
        Assert.assertFalse("BackgroundReporting is disabled by default", FeatureFlag.featureEnabled(BackgroundReporting));
    }

}