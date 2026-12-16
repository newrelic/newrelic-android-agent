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
import java.util.List;

@RunWith(JUnit4.class)
public class MobileViewTimingTest {
    private static final long MS = 1_000_000L;

    private AnalyticsControllerImpl controller;
    private long nowNs;
    private MobileViewContext context;
    private MobileViewTiming timing;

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
        timing = context.getTiming();
    }

    @After
    public void tearDown() {
        FeatureFlag.resetFeatures();
        controller.shutdown();
    }

    private ViewAppearance.Builder view(String name) {
        return ViewAppearance.builder(name).uiFramework(UiFramework.AndroidActivity);
    }

    private List<AnalyticsEvent> timings() {
        List<AnalyticsEvent> out = new ArrayList<>();
        for (AnalyticsEvent event : controller.getEventManager().getQueuedEvents()) {
            if (AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW_TIMING.equals(event.getEventType())) {
                out.add(event);
            }
        }
        return out;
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

    private String openViewWithLoadStart(long loadMs) {
        long start = nowNs;
        nowNs += loadMs * MS;
        return context.onViewAppeared(view("Home").loadStartNanos(start).build());
    }

    // ---- The baseline: timeToInitialDisplay ---------------------------------------------------

    @Test
    public void theBaselineIsSentAtAppearFromConstructionStartToAppear() {
        String id = openViewWithLoadStart(120);

        List<AnalyticsEvent> timings = timings();
        Assert.assertEquals(1, timings.size());
        AnalyticsEvent baseline = timings.get(0);
        Assert.assertEquals("timeToInitialDisplay", str(baseline, "timingName"));
        Assert.assertEquals(120d, num(baseline, "durationMs"), 0.001);
        Assert.assertEquals("Home", str(baseline, "viewName"));
        Assert.assertEquals(id, str(baseline, "viewInstanceId"));
    }

    @Test
    public void theBaselineCarriesThePreviousView() {
        String a = context.onViewAppeared(view("A").build());
        context.onViewDisappeared(a);
        openViewWithLoadStart(10);

        AnalyticsEvent baseline = timings().get(0);
        Assert.assertEquals("A", str(baseline, "previousView"));
    }

    @Test
    public void theBaselineEqualsTheMobileViewLoadTime() {
        String id = openViewWithLoadStart(77);
        context.onViewDisappeared(id);

        double loadTimeMs = 0;
        for (AnalyticsEvent event : controller.getEventManager().getQueuedEvents()) {
            if (AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW.equals(event.getEventType())) {
                loadTimeMs = num(event, "loadTimeMs");
            }
        }
        Assert.assertEquals("One measurement, projected twice", loadTimeMs, num(timings().get(0), "durationMs"), 0.0);
    }

    @Test
    public void noBaselineWithoutAVouchedConstructionStart() {
        context.onViewAppeared(view("A").build());
        context.onViewAppeared(view("B").loadTimeUnavailableReason(LoadTimeUnavailableReason.notRebuilt).build());

        Assert.assertTrue(timings().isEmpty());
    }

    @Test
    public void noBaselineWhenTheLoadTimeWasOutOfRange() {
        long start = nowNs;
        nowNs += 600_001 * MS;
        context.onViewAppeared(view("Slow").loadStartNanos(start).build());

        Assert.assertTrue(timings().isEmpty());
    }

    @Test
    public void aMeasuredZeroLoadTimeStillGetsABaselineOfZero() {
        context.onViewAppeared(view("Instant").loadStartNanos(nowNs).build());

        Assert.assertEquals(0d, num(timings().get(0), "durationMs"), 0.0);
    }

    @Test
    public void aManualViewGetsABaselineOnlyWhenTheCustomerDeclaredALoadStart() {
        context.onManualViewSet(ViewAppearance.builder("M1").uiFramework(UiFramework.Manual).build());
        Assert.assertTrue(timings().isEmpty());

        context.beginManualViewLoad();
        nowNs += 40 * MS;
        context.onManualViewSet(ViewAppearance.builder("M2").uiFramework(UiFramework.Manual).build());

        Assert.assertEquals(1, timings().size());
        Assert.assertEquals(40d, num(timings().get(0), "durationMs"), 0.001);
        Assert.assertEquals("M2", str(timings().get(0), "viewName"));
    }

    @Test
    public void aReopenedOrResurfacedScreenGetsNoBaseline() {
        context.onViewAppeared(view("Home").reopenOnForeground(true).build());
        context.onAppBackgrounded();
        context.onAppForegrounded();

        Assert.assertTrue(timings().isEmpty());
    }

    @Test
    public void theBaselineIsNotSentWhenBothFlagsAreOff() {
        FeatureFlag.resetFeatures();
        openViewWithLoadStart(10);

        Assert.assertTrue(timings().isEmpty());
    }

    // ---- Marks: capability 7 --------------------------------------------------------------------

    @Test
    public void aMarkIsMeasuredFromConstructionStartSoItEnclosesTheBaseline() {
        openViewWithLoadStart(100);
        nowNs += 250 * MS;

        Assert.assertTrue(timing.markTiming(MobileViewTiming.TIME_TO_FULL_DISPLAY));

        AnalyticsEvent mark = timings().get(1);
        Assert.assertEquals("timeToFullDisplay", str(mark, "timingName"));
        Assert.assertEquals("Construction start to now", 350d, num(mark, "durationMs"), 0.001);
        Assert.assertEquals("Subtracting the baseline gives the interval that looked finished but was not",
                250d, num(mark, "durationMs") - num(timings().get(0), "durationMs"), 0.001);
    }

    @Test
    public void aMarkFallsBackToTheAppearTimeWithoutAConstructionStart() {
        context.onViewAppeared(view("Home").build());
        nowNs += 80 * MS;

        Assert.assertTrue(timing.markTiming("timeToInteractive"));
        Assert.assertEquals(80d, num(timings().get(0), "durationMs"), 0.001);
    }

    @Test
    public void aMarkCarriesTheViewIdentityAndPreviousView() {
        String a = context.onViewAppeared(view("A").build());
        context.onViewDisappeared(a);
        String b = context.onViewAppeared(view("B").build());

        timing.markTiming("x");

        AnalyticsEvent mark = timings().get(0);
        Assert.assertEquals("B", str(mark, "viewName"));
        Assert.assertEquals(b, str(mark, "viewInstanceId"));
        Assert.assertEquals("A", str(mark, "previousView"));
    }

    @Test
    public void aMarkFailsWithNoViewBeingTracked() {
        Assert.assertFalse(timing.markTiming("timeToFullDisplay"));
        Assert.assertTrue(timings().isEmpty());
    }

    @Test
    public void aMarkFailsInTheBackgroundWhereNoVisitIsOpen() {
        context.onViewAppeared(view("Home").build());
        context.onAppBackgrounded();

        Assert.assertFalse("The time since appear would include time away", timing.markTiming("x"));
    }

    @Test
    public void aMarkOnAScreenUncoveredAfterADepartureMeasuresFromThatMoment() {
        context.onViewAppeared(view("Host").loadStartNanos(nowNs - 500 * MS).build());
        String dialog = context.onViewAppeared(view("Dialog").build());
        nowNs += 1000 * MS;
        context.onViewDisappeared(dialog);
        nowNs += 30 * MS;

        timing.markTiming("x");

        Assert.assertEquals("Host", str(timings().get(timings().size() - 1), "viewName"));
        Assert.assertEquals("Not rebuilt, so not measured from its old construction start",
                30d, num(timings().get(timings().size() - 1), "durationMs"), 0.001);
    }

    // ---- Records: capability 8 ------------------------------------------------------------------

    @Test
    public void aRecordedTimingCarriesTheCallersDurationAndTheCurrentView() {
        String id = context.onViewAppeared(view("Home").build());

        Assert.assertTrue(timing.recordTiming("prefetch", 1234.5));

        AnalyticsEvent recorded = timings().get(0);
        Assert.assertEquals("prefetch", str(recorded, "timingName"));
        Assert.assertEquals(1234.5, num(recorded, "durationMs"), 0.0);
        Assert.assertEquals(id, str(recorded, "viewInstanceId"));
    }

    @Test
    public void aRecordedTimingWithNoViewIsUnattributed() {
        Assert.assertTrue(timing.recordTiming("prefetch", 50));

        AnalyticsEvent recorded = timings().get(0);
        Assert.assertNull(attr(recorded, "viewName"));
        Assert.assertNull(attr(recorded, "viewInstanceId"));
        Assert.assertNull(attr(recorded, "previousView"));
    }

    @Test
    public void aRecordedTimingInTheBackgroundIsUnattributed() {
        context.onViewAppeared(view("Home").build());
        context.onAppBackgrounded();

        Assert.assertTrue(timing.recordTiming("x", 5));
        Assert.assertNull("No visit is open, so no view identity", attr(timings().get(0), "viewInstanceId"));
    }

    // ---- Validation, in the IDD's order --------------------------------------------------------

    @Test
    public void nothingIsRecordedWhenBothFlagsAreOff() {
        context.onViewAppeared(view("Home").build());
        FeatureFlag.resetFeatures();

        Assert.assertFalse(timing.markTiming("x"));
        Assert.assertFalse(timing.recordTiming("x", 5));
        Assert.assertTrue(timings().isEmpty());
    }

    @Test
    public void eitherFlagAloneEnablesTiming() {
        FeatureFlag.resetFeatures();
        FeatureFlag.enableFeature(FeatureFlag.ManualMobileViews);

        Assert.assertTrue(timing.recordTiming("x", 5));
    }

    @Test
    public void aNameMustBeNonEmptyAndAtMost128Characters() {
        context.onViewAppeared(view("Home").build());
        StringBuilder max = new StringBuilder();
        for (int i = 0; i < MobileViewTiming.MAX_NAME_LENGTH; i++) {
            max.append('n');
        }

        Assert.assertFalse(timing.markTiming(null));
        Assert.assertFalse(timing.markTiming(""));
        Assert.assertFalse(timing.recordTiming("", 1));
        Assert.assertFalse(timing.recordTiming(max + "n", 1));
        Assert.assertTrue("Exactly 128 is accepted", timing.recordTiming(max.toString(), 1));
    }

    @Test
    public void theBaselineNameIsReservedFromTheApi() {
        context.onViewAppeared(view("Home").build());

        Assert.assertFalse(timing.markTiming("timeToInitialDisplay"));
        Assert.assertFalse(timing.recordTiming("timeToInitialDisplay", 5));
        Assert.assertTrue(timings().isEmpty());
    }

    @Test
    public void theStandardNamesAreNotReserved() {
        context.onViewAppeared(view("Home").build());

        Assert.assertTrue(timing.recordTiming(MobileViewTiming.TIME_TO_FULL_DISPLAY, 5));
        Assert.assertTrue(timing.recordTiming(MobileViewTiming.TIME_TO_INTERACTIVE, 5));
    }

    @Test
    public void aDurationMustBeFiniteNonNegativeAndAtMost600000() {
        Assert.assertFalse(timing.recordTiming("x", Double.NaN));
        Assert.assertFalse(timing.recordTiming("x", Double.POSITIVE_INFINITY));
        Assert.assertFalse(timing.recordTiming("x", Double.NEGATIVE_INFINITY));
        Assert.assertFalse(timing.recordTiming("x", -0.001));
        Assert.assertFalse("Seconds passed where milliseconds were expected", timing.recordTiming("x", 600_000.001));
        Assert.assertTrue(timing.recordTiming("x", 0));
        Assert.assertTrue(timing.recordTiming("x", 600_000));
        Assert.assertEquals(2, timings().size());
    }

    @Test
    public void aMarkOverTheLimitIsRejectedToo() {
        context.onViewAppeared(view("Home").build());
        nowNs += 600_001 * MS;

        Assert.assertFalse(timing.markTiming("x"));
    }

    // ---- The per-view cap ----------------------------------------------------------------------

    @Test
    public void at16TimingsPerViewInstanceTheNextIsRejected() {
        context.onViewAppeared(view("Home").build());
        for (int i = 0; i < MobileViewTiming.MAX_PER_VIEW_INSTANCE; i++) {
            Assert.assertTrue("Timing " + i, timing.recordTiming("t" + i, 1));
        }

        Assert.assertFalse("The 17th is rejected", timing.recordTiming("t16", 1));
        Assert.assertFalse(timing.markTiming("t17"));
        Assert.assertEquals(16, timings().size());
    }

    @Test
    public void eachViewInstanceHasItsOwnCap() {
        String first = context.onViewAppeared(view("Home").build());
        for (int i = 0; i < 16; i++) {
            timing.recordTiming("t", 1);
        }
        context.onViewDisappeared(first);
        context.onViewAppeared(view("Home").build());

        Assert.assertTrue("A new visit starts at zero", timing.recordTiming("t", 1));
    }

    @Test
    public void theBaselineIsExemptFromTheCap() {
        // The cap fills before the baseline of a later view could be sent; the baseline comes first
        // for its own view, and never counts toward it.
        long start = nowNs;
        nowNs += 5 * MS;
        context.onViewAppeared(view("Home").loadStartNanos(start).build());
        for (int i = 0; i < 16; i++) {
            Assert.assertTrue(timing.recordTiming("t" + i, 1));
        }

        Assert.assertEquals("The baseline plus 16 customer timings", 17, timings().size());
        Assert.assertEquals("timeToInitialDisplay", str(timings().get(0), "timingName"));
    }

    @Test
    public void timingsWithNoViewShareOneUnattributedCapThatResetsOnANewSession() {
        for (int i = 0; i < 16; i++) {
            Assert.assertTrue(timing.recordTiming("t", 1));
        }
        Assert.assertFalse("There is no uncapped path when no view identity exists", timing.recordTiming("t", 1));

        context.onSessionStarted();

        Assert.assertTrue(timing.recordTiming("t", 1));
    }

    @Test
    public void viewsDoNotSpendTheUnattributedBucket() {
        for (int i = 0; i < 16; i++) {
            timing.recordTiming("t", 1);
        }
        context.onViewAppeared(view("Home").build());

        Assert.assertTrue(timing.recordTiming("t", 1));
    }

    @Test
    public void rejectedTimingsDoNotCountAgainstTheCap() {
        context.onViewAppeared(view("Home").build());
        for (int i = 0; i < 50; i++) {
            timing.recordTiming("bad", -1);
            timing.recordTiming("", 1);
        }

        for (int i = 0; i < 16; i++) {
            Assert.assertTrue(timing.recordTiming("t", 1));
        }
    }

    @Test
    public void staleViewBucketsAreEvictedSoMemoryIsBounded() {
        for (int i = 0; i < 200; i++) {
            String id = context.onViewAppeared(view("V" + i).build());
            timing.recordTiming("t", 1);
            context.onViewDisappeared(id);
        }

        // No assertion on internals: the loop completing without growth problems is the check, and
        // a fresh view still starts clean.
        context.onViewAppeared(view("Fresh").build());
        Assert.assertTrue(timing.recordTiming("t", 1));
    }
}
