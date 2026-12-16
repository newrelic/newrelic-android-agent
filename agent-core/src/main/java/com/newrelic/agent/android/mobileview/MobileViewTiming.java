/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

import com.newrelic.agent.android.FeatureFlag;
import com.newrelic.agent.android.analytics.AnalyticsAttribute;
import com.newrelic.agent.android.logging.AgentLog;
import com.newrelic.agent.android.logging.AgentLogManager;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * MobileViewTiming: timings that are only knowable after a view has appeared (IDD 5.7).
 * <p>
 * loadTimeMs is fixed when a screen becomes visible, so a screen that shows a skeleton in 80 ms and
 * real content in 900 ms reports 80 ms. Timings are therefore separate events, one per timing, sent
 * as soon as the value is known, each carrying the viewInstanceId that joins it to the visit.
 * <p>
 * This class owns admission: what may be recorded, and how often (IDD 6.3). Rejection rules apply in
 * this order, and each rejection is logged with its reason: both Mobile Views flags off; the name
 * empty or too long; the name reserved; a mark with no current view; the duration not finite,
 * negative or too large; the per-view cap reached.
 */
public final class MobileViewTiming {
    private static final AgentLog log = AgentLogManager.getAgentLog();

    /**
     * The agent-owned timing: construction start to the moment the screen became visible. Reserved:
     * the public API rejects it so the out-of-the-box series stays comparable across apps.
     */
    public static final String TIME_TO_INITIAL_DISPLAY = "timeToInitialDisplay";

    /** Standard names, the same string on every agent so dashboards line up across apps. */
    public static final String TIME_TO_FULL_DISPLAY = "timeToFullDisplay";
    public static final String TIME_TO_INTERACTIVE = "timeToInteractive";

    /**
     * Most customer timings per view instance. The event buffer is bounded (1000 by default), and an
     * unguarded mark inside a list-row callback would evict the customer's own real events.
     * Agent-owned timings do not count.
     */
    public static final int MAX_PER_VIEW_INSTANCE = 16;

    /** Longest timing name, to bound attribute cardinality. */
    public static final int MAX_NAME_LENGTH = 128;

    /**
     * Largest accepted duration (10 minutes). Catches seconds passed where milliseconds are expected
     * instead of recording a ten-hour screen load.
     */
    public static final double MAX_MILLISECONDS = 600000d;

    // Timings recorded with no view current share one bucket, so there is no uncapped path where no
    // view identity exists to key a cap on. It never goes away with a view, so it is emptied at
    // each session start, and is exempt from eviction.
    private static final String UNATTRIBUTED_BUCKET = "__unattributed__";

    // Upper bound on tracked view-instance buckets: without one, every visited view instance would
    // be remembered for the life of the process. The oldest are evicted first, as they belong to
    // views the user has long since left.
    private static final int MAX_TRACKED_BUCKETS = 64;

    private static final double NANOS_PER_MILLI = 1_000_000d;

    private final MobileViewContext context;
    private final NanoClock clock;

    private final Object lock = new Object();
    private final LinkedHashMap<String, Integer> buckets = new LinkedHashMap<>();
    private boolean warnedAboutCap;

    MobileViewTiming(MobileViewContext context, NanoClock clock) {
        this.context = context;
        this.clock = clock;
    }

    /**
     * Records a timing measured by the agent, from the current view's construction start to now. It
     * shares that origin with timeToInitialDisplay, so the mark encloses the baseline and
     * subtracting the two is a real interval. Falls back to the appear time when no construction
     * start was vouched for.
     *
     * @return true if recorded. False when no view is being tracked (there is no zero point, and a
     * wrong number is worse than none), or the timing is rejected.
     */
    public boolean markTiming(String name) {
        if (!enabled(name)) {
            return false;
        }
        if (!validName(name, false)) {
            return false;
        }

        final ViewTimingSnapshot snapshot = context.snapshotForTiming();
        if (!snapshot.hasCurrentView()) {
            log.warn("View timing [" + name + "] ignored: no view is currently being tracked. "
                    + "Use recordViewTiming to supply the duration yourself.");
            return false;
        }

        final long originNs = snapshot.getLoadStartNs() != null ? snapshot.getLoadStartNs() : snapshot.getAppearNs();
        return admitAndEmit(name, (clock.nanoTime() - originNs) / NANOS_PER_MILLI, snapshot, false);
    }

    /**
     * Records a timing with a caller-supplied duration in milliseconds. Unlike a mark, this succeeds
     * with no view current: the event is then recorded without view identity.
     *
     * @return true if recorded
     */
    public boolean recordTiming(String name, double milliseconds) {
        if (!enabled(name)) {
            return false;
        }
        if (!validName(name, false)) {
            return false;
        }

        return admitAndEmit(name, milliseconds, context.snapshotForTiming(), false);
    }

    /**
     * Emits timeToInitialDisplay for the view just made current: construction start to appear, both
     * read from the snapshot taken in the same lock as the transition. Takes no duration, so the
     * baseline and customer marks cannot drift onto different origins.
     * <p>
     * Does nothing unless the producer vouched for a construction start. Without one there is
     * nothing to time (the screen resurfaced without being rebuilt, or a manual view has no declared
     * load start), and a placeholder would be a real value in every percentile. Exempt from the
     * reserved-name check and from the cap: the baseline must never be the timing that gets dropped.
     */
    void recordInitialDisplay(ViewTimingSnapshot snapshot) {
        if (snapshot == null || !snapshot.hasCurrentView() || snapshot.getLoadStartNs() == null) {
            return;
        }
        if (!anyFlagEnabled()) {
            return;
        }

        admitAndEmit(TIME_TO_INITIAL_DISPLAY,
                (snapshot.getAppearNs() - snapshot.getLoadStartNs()) / NANOS_PER_MILLI, snapshot, true);
    }

    /** A new session began: the bucket for timings with no view reopens. */
    void resetUnattributedCapForNewSession() {
        synchronized (lock) {
            buckets.remove(UNATTRIBUTED_BUCKET);
        }
    }

    /** Resets all cap state. Test use only. */
    void resetForTesting() {
        synchronized (lock) {
            buckets.clear();
            warnedAboutCap = false;
        }
    }

    private boolean enabled(String name) {
        if (!anyFlagEnabled()) {
            log.warn("View timing [" + name + "] ignored: Mobile Views is not enabled.");
            return false;
        }
        return true;
    }

    private static boolean anyFlagEnabled() {
        return FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews)
                || FeatureFlag.featureEnabled(FeatureFlag.ManualMobileViews);
    }

    private boolean validName(String name, boolean agentOwned) {
        if (name == null || name.isEmpty()) {
            log.warn("View timing ignored: the name must not be empty.");
            return false;
        }
        if (name.length() > MAX_NAME_LENGTH) {
            log.warn("View timing [" + name + "] ignored: the name exceeds " + MAX_NAME_LENGTH + " characters.");
            return false;
        }
        if (!agentOwned && TIME_TO_INITIAL_DISPLAY.equals(name)) {
            log.warn("View timing [" + name + "] ignored: that name is recorded by the agent and is reserved.");
            return false;
        }
        return true;
    }

    private boolean validDuration(double milliseconds, String name) {
        // Finite first: a NaN silently poisons every average and percentile computed over the event
        // type, and every comparison against NaN is false, so a range check alone would pass it.
        if (Double.isNaN(milliseconds) || Double.isInfinite(milliseconds)) {
            log.warn("View timing [" + name + "] ignored: the duration is not a finite number.");
            return false;
        }
        if (milliseconds < 0) {
            log.warn("View timing [" + name + "] ignored: the duration " + milliseconds + " is negative.");
            return false;
        }
        if (milliseconds > MAX_MILLISECONDS) {
            log.warn("View timing [" + name + "] ignored: the duration " + milliseconds + "ms exceeds the "
                    + (long) MAX_MILLISECONDS + "ms limit. Durations are milliseconds, not seconds.");
            return false;
        }
        return true;
    }

    private boolean admitAndEmit(String name, double milliseconds, ViewTimingSnapshot snapshot, boolean agentOwned) {
        if (!validDuration(milliseconds, name)) {
            return false;
        }
        // Agent-owned timings bypass the cap: a customer marking in a loop must not be able to
        // suppress the out-of-the-box baseline.
        if (!agentOwned && !admit(snapshot)) {
            return false;
        }

        final Map<String, Object> attributes = new HashMap<>();
        attributes.put(AnalyticsAttribute.MOBILE_VIEW_TIMING_NAME_ATTRIBUTE, name);
        attributes.put(AnalyticsAttribute.MOBILE_VIEW_TIMING_DURATION_MS_ATTRIBUTE, milliseconds);
        if (snapshot.hasCurrentView()) {
            attributes.put(AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE, snapshot.getViewName());
            attributes.put(AnalyticsAttribute.MOBILE_VIEW_INSTANCE_ID_ATTRIBUTE, snapshot.getViewInstanceId());
            if (snapshot.getPreviousView() != null && !snapshot.getPreviousView().isEmpty()) {
                attributes.put(AnalyticsAttribute.MOBILE_VIEW_PREVIOUS_VIEW_ATTRIBUTE, snapshot.getPreviousView());
            }
        }
        return MobileViewEventFacade.recordMobileViewTiming(attributes);
    }

    // Counts a timing against its view instance's bucket, or against the shared bucket when there is
    // no view, and says whether it is within the cap.
    private boolean admit(ViewTimingSnapshot snapshot) {
        final boolean unattributed = !snapshot.hasCurrentView()
                || snapshot.getViewInstanceId() == null || snapshot.getViewInstanceId().isEmpty();
        final String key = unattributed ? UNATTRIBUTED_BUCKET : snapshot.getViewInstanceId();

        boolean admitted;
        boolean warn = false;
        synchronized (lock) {
            if (!buckets.containsKey(key)) {
                buckets.put(key, 0);
                if (!unattributed) {
                    evictOldestBucketsLocked();
                }
            }

            final int count = buckets.get(key);
            if (count < MAX_PER_VIEW_INSTANCE) {
                buckets.put(key, count + 1);
                admitted = true;
            } else {
                admitted = false;
                if (!warnedAboutCap) {
                    warnedAboutCap = true;
                    warn = true;
                }
            }
        }

        // Logged outside the lock: the logger can take locks of its own.
        if (warn) {
            log.warn("View timing dropped: more than " + MAX_PER_VIEW_INSTANCE + " timings were recorded for a "
                    + "single view. Later timings for it are ignored. Is a mark being recorded from a list row or a loop?");
        }
        return admitted;
    }

    // Keeps the number of tracked view buckets bounded. The unattributed bucket is never evicted.
    private void evictOldestBucketsLocked() {
        int tracked = 0;
        for (String key : buckets.keySet()) {
            if (!UNATTRIBUTED_BUCKET.equals(key)) {
                tracked++;
            }
        }
        final Iterator<String> oldest = buckets.keySet().iterator();
        while (tracked > MAX_TRACKED_BUCKETS && oldest.hasNext()) {
            if (!UNATTRIBUTED_BUCKET.equals(oldest.next())) {
                oldest.remove();
                tracked--;
            }
        }
    }
}
