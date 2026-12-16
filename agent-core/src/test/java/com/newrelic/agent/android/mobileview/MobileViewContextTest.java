/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

import com.newrelic.agent.android.AgentConfiguration;
import com.newrelic.agent.android.FeatureFlag;
import com.newrelic.agent.android.analytics.AnalyticsAttribute;
import com.newrelic.agent.android.analytics.AnalyticsControllerImpl;
import com.newrelic.agent.android.analytics.AnalyticsEvent;
import com.newrelic.agent.android.analytics.TestEventStore;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.logging.ConsoleAgentLog;
import com.newrelic.agent.android.test.stub.StubAgentImpl;
import com.newrelic.agent.android.test.stub.StubAnalyticsAttributeStore;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@RunWith(JUnit4.class)
public class MobileViewContextTest {
    private static final long MS = 1_000_000L;

    private AnalyticsControllerImpl controller;
    private long nowNs;
    private MobileViewContext context;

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

        nowNs = 1_000_000_000L;
        context = new MobileViewContext(new NanoClock() {
            @Override
            public long nanoTime() {
                return nowNs;
            }
        });
    }

    @After
    public void tearDown() {
        FeatureFlag.resetFeatures();
        controller.shutdown();
    }

    private ViewAppearance.Builder view(String name) {
        return ViewAppearance.builder(name).viewClass("com.app." + name).uiFramework(UiFramework.AndroidActivity);
    }

    // The MobileView events only: a visit with a construction start also sends a baseline timing.
    private List<AnalyticsEvent> events() {
        List<AnalyticsEvent> views = new ArrayList<>();
        for (AnalyticsEvent event : controller.getEventManager().getQueuedEvents()) {
            if (AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW.equals(event.getEventType())) {
                views.add(event);
            }
        }
        return views;
    }

    private static AnalyticsAttribute attr(AnalyticsEvent event, String name) {
        for (AnalyticsAttribute attribute : event.getAttributeSet()) {
            if (attribute.getName().equals(name)) {
                return attribute;
            }
        }
        return null;
    }

    private static String str(AnalyticsEvent event, String name) {
        AnalyticsAttribute a = attr(event, name);
        return a == null ? null : a.getStringValue();
    }

    private static Double num(AnalyticsEvent event, String name) {
        AnalyticsAttribute a = attr(event, name);
        return a == null ? null : a.getDoubleValue();
    }

    @Test
    public void emitsOneEventPerVisitAtDisappear() {
        String id = context.onViewAppeared(view("Home").build());
        Assert.assertNotNull(id);
        Assert.assertTrue("Nothing is emitted at appear", events().isEmpty());

        nowNs += 250 * MS;
        context.onViewDisappeared(id);

        List<AnalyticsEvent> events = events();
        Assert.assertEquals(1, events.size());
        AnalyticsEvent e = events.get(0);
        Assert.assertEquals("Home", str(e, "viewName"));
        Assert.assertEquals("com.app.Home", str(e, "viewClass"));
        Assert.assertEquals(id, str(e, "viewInstanceId"));
        Assert.assertEquals("AndroidActivity", str(e, "uiFramework"));
        Assert.assertEquals(250d, num(e, "timeVisibleMs"), 0.001);
    }

    @Test
    public void disappearIsIgnoredUnlessItNamesTheOpenVisit() {
        String first = context.onViewAppeared(view("A").build());
        context.onViewDisappeared("not-an-id");
        context.onViewDisappeared(null);
        Assert.assertTrue(events().isEmpty());

        context.onViewDisappeared(first);
        context.onViewDisappeared(first);
        Assert.assertEquals("A second disappear for the same visit emits nothing", 1, events().size());
    }

    @Test
    public void everyVisitGetsAFreshInstanceId() {
        String first = context.onViewAppeared(view("A").build());
        context.onViewDisappeared(first);
        String second = context.onViewAppeared(view("A").build());
        Assert.assertNotEquals(first, second);
    }

    private ViewAppearance.Builder manual(String name) {
        return ViewAppearance.builder(name).uiFramework(UiFramework.Manual);
    }

    @Test
    public void referrerChainIsUnbrokenAcrossAutomaticManualAutomatic() {
        String a = context.onViewAppeared(view("A").build());
        nowNs += 10 * MS;
        context.onViewDisappeared(a);
        String m = context.onManualViewSet(manual("Manual1").build());
        nowNs += 10 * MS;
        String c = context.onViewAppeared(view("C").build());
        nowNs += 10 * MS;
        context.onViewDisappeared(c);

        List<AnalyticsEvent> events = events();
        Assert.assertEquals(3, events.size());
        Assert.assertEquals("A", str(events.get(0), "viewName"));
        Assert.assertNull(str(events.get(0), "previousView"));
        Assert.assertEquals("Manual1", str(events.get(1), "viewName"));
        Assert.assertEquals("A", str(events.get(1), "previousView"));
        Assert.assertEquals(a, str(events.get(1), "previousViewInstanceId"));
        Assert.assertEquals("C", str(events.get(2), "viewName"));
        Assert.assertEquals("Manual1", str(events.get(2), "previousView"));
        Assert.assertEquals(m, str(events.get(2), "previousViewInstanceId"));
    }

    @Test
    public void overlappingVisitsEachReportOnceWithTheirOwnReferrer() {
        String a = context.onViewAppeared(view("A").build());
        nowNs += 40 * MS;
        String dialog = context.onViewAppeared(view("Dialog").build());
        Assert.assertTrue("A new appear does not end the visit beneath it", events().isEmpty());
        Assert.assertEquals(dialog, context.getReferrer().getCurrentViewInstanceId());
        Assert.assertEquals(a, context.getReferrer().getPreviousViewInstanceId());

        nowNs += 60 * MS;
        context.onViewDisappeared(dialog);
        nowNs += 100 * MS;
        context.onViewDisappeared(a);

        List<AnalyticsEvent> events = events();
        Assert.assertEquals(2, events.size());
        Assert.assertEquals("Dialog", str(events.get(0), "viewName"));
        Assert.assertEquals(60d, num(events.get(0), "timeVisibleMs"), 0.001);
        Assert.assertEquals("A", str(events.get(0), "previousView"));
        Assert.assertEquals("A", str(events.get(1), "viewName"));
        Assert.assertEquals(200d, num(events.get(1), "timeVisibleMs"), 0.001);
        Assert.assertNull(str(events.get(1), "previousView"));
    }

    @Test
    public void screenUncoveredByADepartureBecomesCurrentAgainWithoutAnEvent() {
        String a = context.onViewAppeared(view("A").build());
        String dialog = context.onViewAppeared(view("Dialog").build());
        context.onViewDisappeared(dialog);

        Assert.assertEquals("Only the dialog's visit has ended", 1, events().size());
        ViewReferrer referrer = context.getReferrer();
        Assert.assertEquals("A", referrer.getCurrentView());
        Assert.assertEquals(a, referrer.getCurrentViewInstanceId());
        Assert.assertEquals("Dialog", referrer.getPreviousView());
        Assert.assertEquals(dialog, referrer.getPreviousViewInstanceId());
        Assert.assertTrue(context.isCurrentVisitOpen());
    }

    @Test
    public void aDepartureBeneathTheTopDoesNotChangeTheCurrentView() {
        String a = context.onViewAppeared(view("A").build());
        String b = context.onViewAppeared(view("B").build());
        context.onViewDisappeared(a);

        Assert.assertEquals(b, context.getReferrer().getCurrentViewInstanceId());
        Assert.assertEquals(a, context.getReferrer().getPreviousViewInstanceId());
    }

    @Test
    public void aScreenReplacingItselfKeepsItsReferrer() {
        String a = context.onViewAppeared(view("A").build());
        context.onViewDisappeared(a);
        String b1 = context.onViewAppeared(view("B").build());
        String b2 = context.onViewAppeared(view("B").build());
        context.onViewDisappeared(b1);
        context.onViewDisappeared(b2);

        ViewReferrer referrer = context.getReferrer();
        Assert.assertEquals("A", referrer.getPreviousView());
        Assert.assertEquals(a, referrer.getPreviousViewInstanceId());
        for (AnalyticsEvent e : events()) {
            if ("B".equals(str(e, "viewName"))) {
                Assert.assertEquals("B is never its own previousView", "A", str(e, "previousView"));
            }
        }
    }

    @Test
    public void backgroundingEndsVisitsButKeepsTheCurrentViewAndReferrer() {
        String a = context.onViewAppeared(view("A").build());
        context.onViewDisappeared(a);
        String b = context.onViewAppeared(view("B").build());
        nowNs += 1000 * MS;
        context.onAppBackgrounded();

        Assert.assertEquals("The last screen before backgrounding reports a visit", 2, events().size());
        ViewReferrer referrer = context.getReferrer();
        Assert.assertEquals("B", referrer.getCurrentView());
        Assert.assertEquals("Its instance id is that of the visit that just closed", b, referrer.getCurrentViewInstanceId());
        Assert.assertEquals("A", referrer.getPreviousView());
        Assert.assertEquals(a, referrer.getPreviousViewInstanceId());
        Assert.assertFalse("No visit is open in the background", context.isCurrentVisitOpen());
    }

    @Test
    public void foregroundingReopensAFlaggedVisitWithAFreshIdNoLoadTimeAndItsOldReferrer() {
        String a = context.onViewAppeared(view("A").build());
        context.onViewDisappeared(a);
        String first = context.onViewAppeared(view("Home").loadStartNanos(nowNs - 30 * MS).reopenOnForeground(true).build());
        nowNs += 1000 * MS;
        context.onAppBackgrounded();
        Assert.assertEquals(30d, num(events().get(1), "loadTimeMs"), 0.001);

        nowNs += 60_000 * MS;
        context.onAppForegrounded();
        ViewReferrer referrer = context.getReferrer();
        Assert.assertNotEquals(first, referrer.getCurrentViewInstanceId());
        Assert.assertEquals("Home", referrer.getCurrentView());
        Assert.assertEquals("The screen is not its own previousView", "A", referrer.getPreviousView());
        Assert.assertTrue(context.isCurrentVisitOpen());

        nowNs += 500 * MS;
        context.onViewDisappeared(referrer.getCurrentViewInstanceId());

        List<AnalyticsEvent> events = events();
        Assert.assertEquals("A screen spanning a background cycle reports two visits", 3, events.size());
        AnalyticsEvent second = events.get(2);
        Assert.assertEquals("Home", str(second, "viewName"));
        Assert.assertNull(attr(second, "loadTimeMs"));
        Assert.assertEquals("noConstructionObserved", str(second, "loadTimeUnavailableReason"));
        Assert.assertEquals(500d, num(second, "timeVisibleMs"), 0.001);
        Assert.assertEquals("A", str(second, "previousView"));
        Assert.assertEquals(a, str(second, "previousViewInstanceId"));
    }

    @Test
    public void aRepeatedBackgroundDoesNotForgetWhatToReopen() {
        context.onViewAppeared(view("Home").reopenOnForeground(true).build());
        context.onAppBackgrounded();
        context.onAppBackgrounded();
        context.onAppForegrounded();

        Assert.assertEquals("Home", context.getReferrer().getCurrentView());
        Assert.assertTrue("Home is re-opened despite the second background callback", context.isCurrentVisitOpen());
        Assert.assertEquals("Nothing is reported twice", 1, events().size());
    }

    @Test
    public void foregroundingReopensEveryFlaggedVisitOldestFirstAndNotTheOthers() {
        context.onViewAppeared(view("Back").reopenOnForeground(true).build());
        context.onViewAppeared(view("Front").reopenOnForeground(true).build());
        context.onViewAppeared(view("Plain").build());
        context.onAppBackgrounded();
        Assert.assertEquals(3, events().size());

        context.onAppForegrounded();

        ViewReferrer referrer = context.getReferrer();
        Assert.assertEquals("The last one re-opened is the one the user is on", "Front", referrer.getCurrentView());
        Assert.assertEquals("Re-opens go through the normal appear rule, as on iOS", "Back", referrer.getPreviousView());

        context.onAppBackgrounded();
        List<AnalyticsEvent> events = events();
        Assert.assertEquals(5, events.size());
        Assert.assertEquals("Back", str(events.get(3), "viewName"));
        Assert.assertEquals("Plain", str(events.get(3), "previousView"));
        Assert.assertEquals("Front", str(events.get(4), "viewName"));
        Assert.assertEquals("Back", str(events.get(4), "previousView"));
    }

    @Test
    public void aSecondBackgroundThatClosesOtherVisitsKeepsWhatWasWaitingToReopen() {
        context.onViewAppeared(view("Home").reopenOnForeground(true).build());
        context.onAppBackgrounded();
        context.onViewAppeared(view("Plain").build());
        context.onAppBackgrounded();

        context.onAppForegrounded();

        Assert.assertEquals("Home", context.getReferrer().getCurrentView());
        Assert.assertTrue(context.isCurrentVisitOpen());
    }

    @Test
    public void aScreenReportedAgainAndBackgroundedAgainIsReopenedOnce() {
        context.onViewAppeared(view("Home").reopenOnForeground(true).build());
        context.onAppBackgrounded();
        context.onViewAppeared(view("Home").reopenOnForeground(true).build());
        context.onAppBackgrounded();

        context.onAppForegrounded();
        context.onAppBackgrounded();

        Assert.assertEquals("Two background visits plus one re-opened visit", 3, events().size());
    }

    @Test
    public void foregroundReopensEvenIfSomethingElseAppearedInTheBackground() {
        context.onViewAppeared(view("Home").reopenOnForeground(true).build());
        context.onAppBackgrounded();
        String other = context.onViewAppeared(view("Other").build());
        Assert.assertNotNull(other);

        context.onAppForegrounded();

        Assert.assertEquals("Home", context.getReferrer().getCurrentView());
        Assert.assertEquals("Other", context.getReferrer().getPreviousView());
        Assert.assertTrue(context.isCurrentVisitOpen());
    }

    @Test
    public void aVisitTheProducerAlreadyReportedAgainIsNotReopenedTwice() {
        context.onViewAppeared(view("Home").reopenOnForeground(true).build());
        context.onAppBackgrounded();
        String again = context.onViewAppeared(view("Home").build());

        context.onAppForegrounded();
        context.onViewDisappeared(again);

        Assert.assertEquals("Background visit plus the one the producer reported itself", 2, events().size());
        Assert.assertFalse(context.isCurrentVisitOpen());
    }

    @Test
    public void manualSetEndsOnlyTheOutgoingManualViewAndLeavesAutomaticVisitsOpen() {
        String auto = context.onViewAppeared(view("Auto").build());
        String m1 = context.onManualViewSet(manual("M1").build());
        Assert.assertTrue("The new manual view records nothing yet", events().isEmpty());

        nowNs += 70 * MS;
        String m2 = context.onManualViewSet(manual("M2").build());

        List<AnalyticsEvent> events = events();
        Assert.assertEquals("Only the outgoing manual view is emitted", 1, events.size());
        AnalyticsEvent e = events.get(0);
        Assert.assertEquals("M1", str(e, "viewName"));
        Assert.assertEquals(m1, str(e, "viewInstanceId"));
        Assert.assertEquals("Manual", str(e, "uiFramework"));
        Assert.assertEquals(70d, num(e, "timeVisibleMs"), 0.001);
        Assert.assertEquals("noLoadStartDeclared", str(e, "loadTimeUnavailableReason"));
        Assert.assertEquals("Auto", str(e, "previousView"));
        Assert.assertEquals(auto, str(e, "previousViewInstanceId"));

        context.onViewDisappeared(auto);
        Assert.assertEquals("The automatic visit was still open and reports itself", 2, events().size());
        Assert.assertEquals(m2, context.getReferrer().getCurrentViewInstanceId());
    }

    @Test
    public void anAutomaticAppearEndsAnOpenManualView() {
        String m = context.onManualViewSet(manual("M").build());
        nowNs += 25 * MS;
        context.onViewAppeared(view("Auto").build());

        List<AnalyticsEvent> events = events();
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(m, str(events.get(0), "viewInstanceId"));
        Assert.assertEquals(25d, num(events.get(0), "timeVisibleMs"), 0.001);
    }

    @Test
    public void aManualViewAlwaysShiftsTheReferrerEvenOntoTheSameName() {
        String first = context.onManualViewSet(manual("Same").build());
        context.onManualViewSet(manual("Same").build());

        AnalyticsEvent e = events().get(0);
        Assert.assertEquals("Same", str(e, "viewName"));
        Assert.assertEquals(first, str(e, "viewInstanceId"));
        Assert.assertEquals("Same", context.getReferrer().getPreviousView());
        Assert.assertEquals(first, context.getReferrer().getPreviousViewInstanceId());
    }

    @Test
    public void aManualViewIsFlushedOnBackgroundNotReopenedAndStaysCurrent() {
        String m = context.onManualViewSet(manual("Manual1").reopenOnForeground(true).build());
        context.onAppBackgrounded();
        context.onAppForegrounded();

        Assert.assertEquals(1, events().size());
        Assert.assertEquals("Manual1", context.getReferrer().getCurrentView());
        Assert.assertEquals(m, context.getReferrer().getCurrentViewInstanceId());
        Assert.assertFalse(context.isCurrentVisitOpen());

        String next = context.onManualViewSet(manual("Manual2").build());
        Assert.assertEquals("The closed manual view is named as previousView", m, context.getReferrer().getPreviousViewInstanceId());
        Assert.assertEquals("and is not sent again", 1, events().size());
        Assert.assertNotNull(next);
    }

    @Test
    public void manualViewWithADeclaredLoadStartCarriesLoadTime() {
        long start = nowNs;
        nowNs += 90 * MS;
        context.onManualViewSet(manual("M").loadStartNanos(start).build());
        context.onManualViewSet(manual("M2").build());

        Assert.assertEquals(90d, num(events().get(0), "loadTimeMs"), 0.001);
        Assert.assertNull(attr(events().get(0), "loadTimeUnavailableReason"));
    }

    @Test
    public void aDeclaredLoadStartIsConsumedByTheNextManualSet() {
        context.beginManualViewLoad();
        nowNs += 80 * MS;
        context.onManualViewSet(manual("M1").build());
        context.onManualViewSet(manual("M2").build());
        context.onManualViewSet(manual("M3").build());

        Assert.assertEquals(80d, num(events().get(0), "loadTimeMs"), 0.001);
        Assert.assertEquals("It applies to one view only", "noLoadStartDeclared",
                str(events().get(1), "loadTimeUnavailableReason"));
    }

    @Test
    public void theLastDeclaredLoadStartWins() {
        context.beginManualViewLoad();
        nowNs += 500 * MS;
        context.beginManualViewLoad();
        nowNs += 20 * MS;
        context.onManualViewSet(manual("M1").build());
        context.onManualViewSet(manual("M2").build());

        Assert.assertEquals(20d, num(events().get(0), "loadTimeMs"), 0.001);
    }

    @Test
    public void aDeclaredLoadStartOlderThanTheLimitIsIgnored() {
        context.beginManualViewLoad();
        nowNs += 600_001 * MS;
        context.onManualViewSet(manual("M1").build());
        context.onManualViewSet(manual("M2").build());

        AnalyticsEvent e = events().get(0);
        Assert.assertNull(attr(e, "loadTimeMs"));
        Assert.assertEquals("noLoadStartDeclared", str(e, "loadTimeUnavailableReason"));
    }

    @Test
    public void aDeclaredLoadStartIsClearedOnBackgroundAndOnANewSession() {
        context.beginManualViewLoad();
        context.onAppBackgrounded();
        context.onManualViewSet(manual("M1").build());
        context.beginManualViewLoad();
        context.onSessionStarted();
        context.onManualViewSet(manual("M2").build());
        context.onManualViewSet(manual("M3").build());

        Assert.assertEquals("noLoadStartDeclared", str(events().get(0), "loadTimeUnavailableReason"));
        Assert.assertEquals("noLoadStartDeclared", str(events().get(1), "loadTimeUnavailableReason"));
    }

    @Test
    public void aDeclaredLoadStartNeverUsedRecordsNothing() {
        context.beginManualViewLoad();
        context.onViewAppeared(view("Auto").build());

        Assert.assertTrue(events().isEmpty());
    }

    // The logger can take locks of its own or write to a file, so nothing may be logged while the
    // context lock is held: that would stall every view transition behind a slow log write.
    private List<String> logMessagesWrittenWhileHoldingTheLock(Runnable action) throws Exception {
        final java.lang.reflect.Field field = MobileViewContext.class.getDeclaredField("lock");
        field.setAccessible(true);
        final Object lock = field.get(context);

        final List<String> heldDuring = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<String> logged = new java.util.concurrent.CopyOnWriteArrayList<>();
        AgentLogManager.setAgentLog(new ConsoleAgentLog() {
            @Override
            public void warn(String message) {
                record(message);
            }

            @Override
            public void debug(String message) {
                record(message);
            }

            private void record(String message) {
                if (message.startsWith("MobileViewContext")) {
                    logged.add(message);
                    if (Thread.holdsLock(lock)) {
                        heldDuring.add(message);
                    }
                }
            }
        });
        try {
            action.run();
        } finally {
            AgentLogManager.setAgentLog(new ConsoleAgentLog());
        }
        Assert.assertFalse("The message was still written", logged.isEmpty());
        return heldDuring;
    }

    @Test
    public void aReservedAttributeIsLoggedWithoutHoldingTheLock() throws Exception {
        Assert.assertTrue(logMessagesWrittenWhileHoldingTheLock(new Runnable() {
            @Override
            public void run() {
                Map<String, Object> attributes = new HashMap<>();
                attributes.put("viewName", "spoofed");
                context.onManualViewSet(view("Home").attributes(attributes).build());
            }
        }).isEmpty());
    }

    @Test
    public void anOutOfRangeLoadTimeIsLoggedWithoutHoldingTheLock() throws Exception {
        Assert.assertTrue(logMessagesWrittenWhileHoldingTheLock(new Runnable() {
            @Override
            public void run() {
                context.onViewAppeared(view("Home").loadStartNanos(nowNs - 700000 * MS).build());
            }
        }).isEmpty());
    }

    @Test
    public void aDisappearOfAnUnknownVisitIsLoggedWithoutHoldingTheLock() throws Exception {
        Assert.assertTrue(logMessagesWrittenWhileHoldingTheLock(new Runnable() {
            @Override
            public void run() {
                context.onViewDisappeared("not-a-visit");
            }
        }).isEmpty());
    }

    @Test
    public void reservedCustomAttributesOnAManualViewAreIgnored() {
        Map<String, Object> custom = new HashMap<>();
        custom.put("viewName", "Spoofed");
        custom.put("loadTimeMs", 1d);
        custom.put("plan", "gold");
        context.onManualViewSet(manual("Real").attributes(custom).build());
        context.onManualViewSet(manual("Next").build());

        AnalyticsEvent e = events().get(0);
        Assert.assertEquals("Real", str(e, "viewName"));
        Assert.assertEquals("noLoadStartDeclared", str(e, "loadTimeUnavailableReason"));
        Assert.assertNull(attr(e, "loadTimeMs"));
        Assert.assertEquals("gold", str(e, "plan"));
    }

    // IDD 6.1: every attribute in 5.3 is reserved against capabilities 3 and 6.
    private static final String[] SCHEMA_ATTRIBUTES = {
            AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_CLASS_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_INSTANCE_ID_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_UI_FRAMEWORK_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_MS_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_UNAVAILABLE_REASON_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_TIME_VISIBLE_MS_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_PREVIOUS_VIEW_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_PREVIOUS_VIEW_INSTANCE_ID_ATTRIBUTE};

    private static Map<String, Object> hijackingAttributes() {
        Map<String, Object> custom = new HashMap<>();
        for (String key : SCHEMA_ATTRIBUTES) {
            custom.put(key, "HIJACKED");
        }
        custom.put("plan", "gold");
        return custom;
    }

    private void assertSchemaAttributesBelongToTheAgent(AnalyticsEvent e) {
        for (String key : SCHEMA_ATTRIBUTES) {
            AnalyticsAttribute a = attr(e, key);
            if (a != null) {
                Assert.assertNotEquals("[" + key + "] was overwritten by a customer attribute", "HIJACKED", a.getStringValue());
            }
        }
        Assert.assertEquals("gold", str(e, "plan"));
        Assert.assertNotNull(attr(e, "timeVisibleMs").getDoubleValue());
        Assert.assertTrue("exactly one of loadTimeMs / loadTimeUnavailableReason",
                (attr(e, "loadTimeMs") != null) ^ (attr(e, "loadTimeUnavailableReason") != null));
    }

    @Test
    public void everySchemaAttributeIsReservedAgainstCustomAttributes() throws Exception {
        java.lang.reflect.Field field = MobileViewContext.class.getDeclaredField("SCHEMA_KEYS");
        field.setAccessible(true);
        java.util.Set<?> reserved = (java.util.Set<?>) field.get(null);
        for (String key : SCHEMA_ATTRIBUTES) {
            Assert.assertTrue("[" + key + "] is not reserved", reserved.contains(key));
        }
    }

    @Test
    public void noCustomAttributeOnAManualViewCanOverwriteASchemaAttribute() {
        context.onManualViewSet(manual("First").attributes(hijackingAttributes()).build());
        context.onManualViewSet(manual("Second").attributes(hijackingAttributes()).build());
        context.onManualViewSet(manual("Third").build());

        List<AnalyticsEvent> events = events();
        Assert.assertEquals(2, events.size());
        for (AnalyticsEvent e : events) {
            assertSchemaAttributesBelongToTheAgent(e);
        }
        Assert.assertEquals("Second", str(events.get(1), "viewName"));
        Assert.assertEquals("First", str(events.get(1), "previousView"));
        Assert.assertEquals(str(events.get(0), "viewInstanceId"), str(events.get(1), "previousViewInstanceId"));
    }

    @Test
    public void noCustomAttributeOnAnAutomaticViewCanOverwriteASchemaAttribute() {
        context.onViewAppeared(view("First").attributes(hijackingAttributes()).build());
        nowNs += 10 * MS;
        context.onViewAppeared(view("Second").attributes(hijackingAttributes()).loadStartNanos(nowNs - 5 * MS).build());
        nowNs += 10 * MS;
        context.onAppBackgrounded();

        List<AnalyticsEvent> events = events();
        Assert.assertEquals(2, events.size());
        for (AnalyticsEvent e : events) {
            assertSchemaAttributesBelongToTheAgent(e);
        }
        Assert.assertEquals("AndroidActivity", str(events.get(0), "uiFramework"));
    }

    private final List<Runnable> deferred = new ArrayList<>();

    private MobileViewContext deferringContext() {
        return new MobileViewContext(new NanoClock() {
            @Override
            public long nanoTime() {
                return nowNs;
            }
        }, new java.util.concurrent.Executor() {
            @Override
            public void execute(Runnable task) {
                deferred.add(task);
            }
        });
    }

    private void runDeferred() {
        List<Runnable> tasks = new ArrayList<>(deferred);
        deferred.clear();
        for (Runnable task : tasks) {
            task.run();
        }
    }

    @Test
    public void aLeavingViewHandsOverToWhateverAppearsNextNotToTheScreenBeneath() {
        MobileViewContext ctx = deferringContext();
        String host = ctx.onViewAppeared(view("Host").build());
        String first = ctx.onViewAppeared(view("First").build());

        ctx.onViewDisappeared(first, ViewDeparture.LEAVING);
        String second = ctx.onViewAppeared(view("Second").build());
        runDeferred();

        Assert.assertEquals("Second", ctx.getReferrer().getCurrentView());
        Assert.assertEquals(second, ctx.getReferrer().getCurrentViewInstanceId());
        Assert.assertEquals("The next screen follows the one that left, not its host", "First", ctx.getReferrer().getPreviousView());
        Assert.assertNotNull(host);
    }

    @Test
    public void aLeavingViewWithNothingNextUncoversTheScreenBeneath() {
        MobileViewContext ctx = deferringContext();
        String host = ctx.onViewAppeared(view("Host").build());
        String first = ctx.onViewAppeared(view("First").build());

        ctx.onViewDisappeared(first, ViewDeparture.LEAVING);
        Assert.assertEquals("Not yet: something may still appear", "First", ctx.getReferrer().getCurrentView());
        runDeferred();

        Assert.assertEquals("Host", ctx.getReferrer().getCurrentView());
        Assert.assertEquals(host, ctx.getReferrer().getCurrentViewInstanceId());
        Assert.assertEquals("First", ctx.getReferrer().getPreviousView());
        Assert.assertEquals(first, ctx.getReferrer().getPreviousViewInstanceId());
    }

    @Test
    public void aManualViewSetWhileADepartureWasPendingIsNotReplacedByTheScreenBeneath() {
        MobileViewContext ctx = deferringContext();
        ctx.onViewAppeared(view("Host").build());
        String first = ctx.onViewAppeared(view("First").build());

        ctx.onViewDisappeared(first, ViewDeparture.LEAVING);
        ctx.onManualViewSet(manual("Manual").build());
        runDeferred();

        Assert.assertEquals("Manual", ctx.getReferrer().getCurrentView());
    }

    @Test
    public void theOldestOpenVisitIsReportedWhenTheLimitIsExceeded() {
        String oldest = context.onViewAppeared(view("V0").build());
        for (int i = 1; i <= MobileViewContext.MAX_OPEN_VISITS; i++) {
            context.onViewAppeared(view("V" + i).build());
        }

        List<AnalyticsEvent> events = events();
        Assert.assertEquals(1, events.size());
        Assert.assertEquals(oldest, str(events.get(0), "viewInstanceId"));
    }

    @Test
    public void referrerIsOneConsistentSnapshot() {
        Assert.assertNull(context.getReferrer().getCurrentView());
        Assert.assertNull(context.getReferrer().getPreviousView());

        String a = context.onViewAppeared(view("A").build());
        context.onViewDisappeared(a);
        ViewReferrer between = context.getReferrer();
        Assert.assertEquals("The current view outlives its visit", "A", between.getCurrentView());
        Assert.assertEquals(a, between.getCurrentViewInstanceId());
        Assert.assertNull(between.getPreviousView());
        Assert.assertFalse(context.isCurrentVisitOpen());

        String b = context.onViewAppeared(view("B").build());
        ViewReferrer during = context.getReferrer();
        Assert.assertEquals("B", during.getCurrentView());
        Assert.assertEquals(b, during.getCurrentViewInstanceId());
        Assert.assertEquals("A", during.getPreviousView());
        Assert.assertEquals(a, during.getPreviousViewInstanceId());
    }

    @Test
    public void briefVisitsAreReportedWithTheirTrueDwell() {
        String id = context.onViewAppeared(view("Flash").build());
        context.onViewDisappeared(id);

        AnalyticsEvent e = events().get(0);
        Assert.assertEquals("No minimum dwell, a 0 ms visit is still reported", 0d, num(e, "timeVisibleMs"), 0.0);
    }

    @Test
    public void loadTimeIsMeasuredFromConstructionStart() {
        long constructionStart = nowNs;
        nowNs += 120 * MS;
        String id = context.onViewAppeared(view("Home").loadStartNanos(constructionStart).build());
        context.onViewDisappeared(id);

        AnalyticsEvent e = events().get(0);
        Assert.assertEquals(120d, num(e, "loadTimeMs"), 0.001);
        Assert.assertNull(attr(e, "loadTimeUnavailableReason"));
    }

    @Test
    public void aMeasuredZeroLoadTimeIsSentAsZero() {
        String id = context.onViewAppeared(view("Home").loadStartNanos(nowNs).build());
        context.onViewDisappeared(id);

        AnalyticsEvent e = events().get(0);
        Assert.assertEquals(0d, num(e, "loadTimeMs"), 0.0);
        Assert.assertNull(attr(e, "loadTimeUnavailableReason"));
    }

    @Test
    public void loadTimeOverTheLimitIsTreatedAsUnobserved() {
        long start = nowNs;
        nowNs += 600_001 * MS;
        String id = context.onViewAppeared(view("Slow").loadStartNanos(start).build());
        context.onViewDisappeared(id);

        AnalyticsEvent e = events().get(0);
        Assert.assertNull(attr(e, "loadTimeMs"));
        Assert.assertEquals("noConstructionObserved", str(e, "loadTimeUnavailableReason"));
    }

    @Test
    public void loadTimeAtTheLimitIsAccepted() {
        long start = nowNs;
        nowNs += 600_000 * MS;
        String id = context.onViewAppeared(view("Slow").loadStartNanos(start).build());
        context.onViewDisappeared(id);

        Assert.assertEquals(600000d, num(events().get(0), "loadTimeMs"), 0.001);
    }

    @Test
    public void aLoadStartInTheFutureIsTreatedAsUnobserved() {
        String id = context.onViewAppeared(view("Odd").loadStartNanos(nowNs + 5 * MS).build());
        context.onViewDisappeared(id);

        AnalyticsEvent e = events().get(0);
        Assert.assertNull(attr(e, "loadTimeMs"));
        Assert.assertEquals("noConstructionObserved", str(e, "loadTimeUnavailableReason"));
    }

    @Test
    public void exactlyOneOfLoadTimeOrReasonIsAlwaysPresent() {
        String withLoad = context.onViewAppeared(view("A").loadStartNanos(nowNs - 5 * MS).build());
        context.onViewDisappeared(withLoad);
        String noLoad = context.onViewAppeared(view("B").build());
        context.onViewDisappeared(noLoad);
        String declared = context.onViewAppeared(view("C")
                .loadTimeUnavailableReason(LoadTimeUnavailableReason.noLoadStartDeclared).build());
        context.onViewDisappeared(declared);

        for (AnalyticsEvent e : events()) {
            boolean hasLoad = attr(e, "loadTimeMs") != null;
            boolean hasReason = attr(e, "loadTimeUnavailableReason") != null;
            Assert.assertTrue(e + " must have exactly one", hasLoad ^ hasReason);
        }
        Assert.assertEquals("noConstructionObserved", str(events().get(1), "loadTimeUnavailableReason"));
        Assert.assertEquals("noLoadStartDeclared", str(events().get(2), "loadTimeUnavailableReason"));
    }

    @Test
    public void viewClassDefaultsToViewNameAndFrameworkToManual() {
        String id = context.onViewAppeared(ViewAppearance.builder("Checkout").build());
        context.onViewDisappeared(id);

        AnalyticsEvent e = events().get(0);
        Assert.assertEquals("Checkout", str(e, "viewClass"));
        Assert.assertEquals("Manual", str(e, "uiFramework"));
    }

    @Test
    public void emptyOrNullNameIsRejectedAndDoesNotDisturbTheOpenVisit() {
        String a = context.onViewAppeared(view("A").build());

        Assert.assertNull(context.onViewAppeared(ViewAppearance.builder("").build()));
        Assert.assertNull(context.onViewAppeared(ViewAppearance.builder(null).build()));
        Assert.assertNull(context.onViewAppeared(null));

        Assert.assertTrue(events().isEmpty());
        Assert.assertEquals(a, context.getReferrer().getCurrentViewInstanceId());
    }

    @Test
    public void viewNamesAreTruncatedTo128Characters() {
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            longName.append('x');
        }
        String a = context.onViewAppeared(view(longName.toString()).build());
        context.onViewDisappeared(a);
        String b = context.onViewAppeared(view("B").build());
        context.onViewDisappeared(b);

        List<AnalyticsEvent> events = events();
        Assert.assertEquals(128, str(events.get(0), "viewName").length());
        Assert.assertEquals(128, str(events.get(1), "previousView").length());
    }

    @Test
    public void customAttributesCannotOverwriteSchemaAttributes() {
        Map<String, Object> custom = new HashMap<>();
        custom.put("viewName", "Spoofed");
        custom.put("viewInstanceId", "Spoofed");
        custom.put("uiFramework", "Spoofed");
        custom.put("loadTimeMs", 1d);
        custom.put("previousView", "Spoofed");
        custom.put("timeVisibleMs", 1d);
        custom.put("plan", "gold");

        String id = context.onViewAppeared(view("Real").attributes(custom).build());
        nowNs += 5 * MS;
        context.onViewDisappeared(id);

        AnalyticsEvent e = events().get(0);
        Assert.assertEquals("Real", str(e, "viewName"));
        Assert.assertEquals(id, str(e, "viewInstanceId"));
        Assert.assertEquals("AndroidActivity", str(e, "uiFramework"));
        Assert.assertNull("No spoofed loadTime", attr(e, "loadTimeMs"));
        Assert.assertNull("No spoofed referrer on a first view", attr(e, "previousView"));
        Assert.assertEquals(5d, num(e, "timeVisibleMs"), 0.001);
        Assert.assertEquals("gold", str(e, "plan"));
    }

    @Test
    public void backgroundWithNoOpenVisitIsANoOp() {
        context.onAppBackgrounded();
        context.onAppForegrounded();
        Assert.assertTrue(events().isEmpty());
    }

    @Test
    public void nothingIsRecordedWhenBothFlagsAreOff() {
        FeatureFlag.resetFeatures();
        String id = context.onViewAppeared(view("Home").build());
        context.onViewDisappeared(id);

        Assert.assertTrue(events().isEmpty());
    }

    @Test
    public void concurrentProducersGetUniqueIdsAndOneEventPerVisit() throws Exception {
        final int threads = 8;
        final int visitsPerThread = 25;
        final Set<String> ids = java.util.Collections.synchronizedSet(new HashSet<String>());
        final CountDownLatch done = new CountDownLatch(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);

        for (int t = 0; t < threads; t++) {
            final int n = t;
            pool.submit(new Runnable() {
                @Override
                public void run() {
                    for (int i = 0; i < visitsPerThread; i++) {
                        String id = context.onViewAppeared(view("T" + n).build());
                        ids.add(id);
                        context.onViewDisappeared(id);
                    }
                    done.countDown();
                }
            });
        }
        Assert.assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdown();

        Assert.assertEquals("Every visit gets a unique id", threads * visitsPerThread, ids.size());

        Collection<AnalyticsEvent> events = controller.getEventManager().getQueuedEvents();
        Set<String> emitted = new HashSet<>();
        for (AnalyticsEvent e : events) {
            Assert.assertTrue("One event per visit, never duplicated", emitted.add(str(e, "viewInstanceId")));
        }
        Assert.assertEquals("Each visit is emitted exactly once", ids, emitted);
    }
}
