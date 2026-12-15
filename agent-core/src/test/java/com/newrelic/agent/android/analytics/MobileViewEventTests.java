/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.analytics;

import com.newrelic.agent.android.AgentConfiguration;
import com.newrelic.agent.android.FeatureFlag;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.logging.ConsoleAgentLog;
import com.newrelic.agent.android.mobileview.MobileViewEventFacade;
import com.newrelic.agent.android.test.stub.StubAgentImpl;
import com.newrelic.agent.android.test.stub.StubAnalyticsAttributeStore;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static com.newrelic.agent.android.analytics.AnalyticsAttributeTests.getAttributeByName;

@RunWith(JUnit4.class)
public class MobileViewEventTests {
    private AnalyticsControllerImpl controller;

    @Before
    public void setUp() {
        AgentLogManager.setAgentLog(new ConsoleAgentLog());
        AgentLogManager.getAgentLog().setLevel(0);
        AgentConfiguration config = new AgentConfiguration();
        config.setEnableAnalyticsEvents(true);
        config.setEventStore(new TestEventStore());
        config.setAnalyticsAttributeStore(new StubAnalyticsAttributeStore());
        controller = (AnalyticsControllerImpl) AnalyticsControllerImpl.getInstance();
        controller.shutdown();
        controller.initialize(config, new StubAgentImpl());
        FeatureFlag.enableFeature(FeatureFlag.AutomaticMobileViews);
    }

    @After
    public void tearDown() {
        FeatureFlag.resetFeatures();
        controller.shutdown();
    }

    @Test
    public void factoryCreatesMobileViewEvent() {
        AnalyticsEvent event = AnalyticsEventFactory.createEvent(AnalyticsEvent.EVENT_NAME_IS_TYPE,
                AnalyticsEventCategory.MobileView, AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW, new HashSet<AnalyticsAttribute>());

        Assert.assertTrue(event instanceof MobileViewEvent);
        Assert.assertEquals(AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW, event.getEventType());
        Assert.assertEquals(AnalyticsEventCategory.MobileView, event.getCategory());
    }

    @Test
    public void factoryCreatesMobileViewTimingEvent() {
        AnalyticsEvent event = AnalyticsEventFactory.createEvent(AnalyticsEvent.EVENT_NAME_IS_TYPE,
                AnalyticsEventCategory.MobileViewTiming, AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW_TIMING, new HashSet<AnalyticsAttribute>());

        Assert.assertTrue(event instanceof MobileViewTimingEvent);
        Assert.assertEquals(AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW_TIMING, event.getEventType());
        Assert.assertEquals(AnalyticsEventCategory.MobileViewTiming, event.getCategory());
    }

    @Test
    public void categoryFromString() {
        Assert.assertEquals(AnalyticsEventCategory.MobileView, AnalyticsEventCategory.fromString("MobileView"));
        Assert.assertEquals(AnalyticsEventCategory.MobileViewTiming, AnalyticsEventCategory.fromString("mobileviewtiming"));
    }

    @Test
    public void recordMobileViewEvent() {
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE, "Home");
        attrs.put(AnalyticsAttribute.MOBILE_VIEW_INSTANCE_ID_ATTRIBUTE, "id-1");
        attrs.put(AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_MS_ATTRIBUTE, 538.18);
        attrs.put(AnalyticsAttribute.MOBILE_VIEW_TIME_VISIBLE_MS_ATTRIBUTE, 12747.19);

        Assert.assertTrue(MobileViewEventFacade.recordMobileView(attrs));

        AnalyticsEvent event = controller.getEventManager().getQueuedEvents().iterator().next();
        Collection<AnalyticsAttribute> set = event.getAttributeSet();
        Assert.assertEquals(AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW, event.getEventType());
        Assert.assertEquals("MobileView", getAttributeByName(set, AnalyticsAttribute.EVENT_TYPE_ATTRIBUTE).getStringValue());
        Assert.assertEquals("Home", getAttributeByName(set, AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE).getStringValue());
        Assert.assertEquals(538.18, getAttributeByName(set, AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_MS_ATTRIBUTE).getDoubleValue(), 0.001);
        Assert.assertNull("No event name: the event type is the name", getAttributeByName(set, AnalyticsAttribute.EVENT_NAME_ATTRIBUTE));
    }

    @Test
    public void recordMobileViewTimingEvent() {
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(AnalyticsAttribute.MOBILE_VIEW_TIMING_NAME_ATTRIBUTE, "timeToInitialDisplay");
        attrs.put(AnalyticsAttribute.MOBILE_VIEW_TIMING_DURATION_MS_ATTRIBUTE, 538.18);

        Assert.assertTrue(MobileViewEventFacade.recordMobileViewTiming(attrs));

        AnalyticsEvent event = controller.getEventManager().getQueuedEvents().iterator().next();
        Assert.assertEquals(AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW_TIMING, event.getEventType());
        Assert.assertEquals("timeToInitialDisplay",
                getAttributeByName(event.getAttributeSet(), AnalyticsAttribute.MOBILE_VIEW_TIMING_NAME_ATTRIBUTE).getStringValue());
    }

    @Test
    public void viewEventsAreNotRecordedWhenBothFlagsAreOff() {
        FeatureFlag.resetFeatures();
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE, "Home");

        Assert.assertFalse(MobileViewEventFacade.recordMobileView(attrs));
        Assert.assertFalse(MobileViewEventFacade.recordMobileViewTiming(attrs));
        Assert.assertTrue(controller.getEventManager().getQueuedEvents().isEmpty());
    }

    @Test
    public void viewEventsAreRecordedWithEitherFlagAlone() {
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE, "Home");

        FeatureFlag.resetFeatures();
        FeatureFlag.enableFeature(FeatureFlag.ManualMobileViews);
        Assert.assertTrue(MobileViewEventFacade.recordMobileView(attrs));
        Assert.assertTrue(MobileViewEventFacade.recordMobileViewTiming(attrs));
    }

    @Test
    public void recordCustomEventRejectsReservedViewEventTypes() {
        Map<String, Object> attrs = new HashMap<>();
        attrs.put("a", "b");

        Assert.assertFalse(controller.recordCustomEvent(AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW, attrs));
        Assert.assertFalse(controller.recordCustomEvent(AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW_TIMING, attrs));
        Assert.assertTrue(controller.getEventManager().getQueuedEvents().isEmpty());
    }

    @Test
    public void viewEventSurvivesJsonRoundTrip() {
        Set<AnalyticsAttribute> attrs = new HashSet<>();
        attrs.add(new AnalyticsAttribute(AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE, "Home"));
        AnalyticsEvent event = new MobileViewEvent(AnalyticsEvent.EVENT_NAME_IS_TYPE, attrs);

        AnalyticsEvent restored = AnalyticsEvent.newFromJson(event.asJsonObject());

        Assert.assertEquals(AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW, restored.getEventType());
        Assert.assertEquals(AnalyticsEventCategory.MobileView, restored.getCategory());
        Assert.assertEquals("Home", getAttributeByName(restored.getAttributeSet(), AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE).getStringValue());
    }

    @Test
    public void theAgentsOwnViewEventsAreValidDespiteTheirTypesBeingReserved() {
        Assert.assertTrue(new MobileViewEvent(AnalyticsEvent.EVENT_NAME_IS_TYPE, new HashSet<AnalyticsAttribute>()).isValid());
        Assert.assertTrue(new MobileViewTimingEvent(AnalyticsEvent.EVENT_NAME_IS_TYPE, new HashSet<AnalyticsAttribute>()).isValid());
    }
}
