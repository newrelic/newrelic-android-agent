/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

import com.newrelic.agent.android.analytics.AnalyticsAttribute;
import com.newrelic.agent.android.logging.AgentLog;
import com.newrelic.agent.android.logging.AgentLogManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * The single, thread-safe source of truth for the current view and its referrer. Every producer
 * (automatic and manual) funnels through it as a peer, so identity and ordering are consistent
 * whichever producer is active (IDD 5.1, 5.2).
 * <p>
 * One {@code MobileView} event is emitted per visit, at the moment the view ceases to be visible,
 * because that is the first moment timeVisible is knowable. loadTime and the referrer are
 * captured at appear time and carried on that single event.
 * <p>
 * The context assigns viewInstanceId, so it is unique per visible lifetime even when producers
 * overlap. It does not check the Mobile Views flags: producers gate on their own flag, and the
 * record call is a no-op when both flags are off.
 */
public class MobileViewContext {
    private static final AgentLog log = AgentLogManager.getAgentLog();
    private static final MobileViewContext instance = new MobileViewContext(new NanoClock() {
        @Override
        public long nanoTime() {
            return System.nanoTime();
        }
    });

    /** viewName, previousView and currentView are truncated at this many characters (IDD 5.3.5). */
    static final int MAX_VIEW_NAME_LENGTH = 128;

    /** Longest load time the agent vouches for (IDD 5.4, 6.3). */
    static final long MAX_LOAD_TIME_MS = 600000L;

    private static final long NANOS_PER_MILLI = 1_000_000L;

    /** Every IDD 5.3 attribute: reserved, customer attributes cannot overwrite them. */
    private static final Set<String> SCHEMA_KEYS = new HashSet<>(Arrays.asList(
            AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_CLASS_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_INSTANCE_ID_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_UI_FRAMEWORK_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_MS_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_UNAVAILABLE_REASON_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_TIME_VISIBLE_MS_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_PREVIOUS_VIEW_ATTRIBUTE,
            AnalyticsAttribute.MOBILE_VIEW_PREVIOUS_VIEW_INSTANCE_ID_ATTRIBUTE));

    /** Most automatic visits tracked at once. The oldest is closed (and reported) beyond this. */
    static final int MAX_OPEN_VISITS = 32;

    private final NanoClock clock;
    private final Object lock = new Object();
    // Runs the deferred resurface of a screen beneath one that is leaving: after whatever the
    // runtime shows next has had the chance to announce itself. The agent supplies the main thread.
    private volatile Executor deferredExecutor = new Executor() {
        @Override
        public void execute(Runnable task) {
            task.run();
        }
    };

    // The current and previous view. They outlive the visit: backgrounding ends visits but not the
    // view, so what is current is still what the user left the app on (it is what events recorded
    // in the background, and a crash there, must name).
    private String currentName;
    private String currentInstanceId;
    private boolean currentVisitOpen;
    private boolean currentIsManual;
    private String previousName;
    private String previousInstanceId;
    // The current view's timing origins: when it became visible, and when its construction began if
    // the producer vouched for that. Timing marks and the baseline measure from these.
    private long currentAppearNs;
    private Long currentLoadStartNs;

    /** Automatic visits that have appeared and not yet disappeared, oldest first, by instance id. */
    private final LinkedHashMap<String, Visit> open = new LinkedHashMap<>();
    /** The open manual visit, if any. At most one: setting a new manual view closes it. */
    private Visit manualOpen;
    /** Visits ended by backgrounding that are re-opened on foreground, oldest first. */
    private List<Visit> reopenOnForeground = Collections.emptyList();
    /** Bumped by every transition. */
    private long transitionGeneration;
    /** System.nanoTime() at which the customer declared the next manual view's construction began. */
    private Long pendingManualLoadStartNs;

    private final MobileViewTiming timing;

    // Messages raised while the lock is held. The logger can take locks of its own or write to a
    // file, which must not happen on a thread that is holding up every view transition, so they are
    // queued here and written once the lock is released.
    private final List<DeferredLog> deferredLogs = new ArrayList<>();

    MobileViewContext(NanoClock clock) {
        this.clock = clock;
        this.timing = new MobileViewTiming(this, clock);
    }

    MobileViewContext(NanoClock clock, Executor deferredExecutor) {
        this.clock = clock;
        this.deferredExecutor = deferredExecutor;
        this.timing = new MobileViewTiming(this, clock);
    }

    /** The timings recorded against the current view. */
    public MobileViewTiming getTiming() {
        return timing;
    }

    /**
     * Where a deferred resurface runs. The agent sets the main thread, so a screen leaving and the
     * next one appearing in the same pass are seen together. Until set, it runs at once.
     */
    public void setDeferredExecutor(Executor executor) {
        if (executor != null) {
            this.deferredExecutor = executor;
        }
    }

    public static MobileViewContext getInstance() {
        return instance;
    }

    /**
     * An automatic producer reports a view becoming visible. Overlapping visits are allowed (a
     * dialog over a screen leaves both visible), each ended by its own disappear. An open manual
     * view is replaced by this screen, so its visit ends here.
     *
     * @return the viewInstanceId assigned to this visit, or null if the appearance was rejected
     */
    public String onViewAppeared(ViewAppearance appearance) {
        final String viewName = validName(appearance);
        if (viewName == null) {
            return null;
        }

        final List<Map<String, Object>> events = new ArrayList<>(2);
        final String viewInstanceId;
        final ViewTimingSnapshot baseline;

        synchronized (lock) {
            viewInstanceId = appearLocked(appearance, viewName, clock.nanoTime(), events);
            baseline = timingSnapshotLocked();
        }

        flushDeferredLogs();
        emitAll(events);
        // From the snapshot taken inside the lock, so a concurrent transition cannot attach the
        // baseline to a different view.
        timing.recordInitialDisplay(baseline);
        return viewInstanceId;
    }

    /**
     * The manual producer names a view. Browser route-change semantics: the previous manual view
     * ends and emits its dwell. Open automatic visits are not touched. The new view records nothing
     * until it is replaced, or the app backgrounds.
     *
     * @return the viewInstanceId assigned to this visit, or null if the name was rejected
     */
    public String onManualViewSet(ViewAppearance appearance) {
        final String viewName = validName(appearance);
        if (viewName == null) {
            return null;
        }

        final List<Map<String, Object>> events = new ArrayList<>(1);
        final String viewInstanceId;
        final ViewTimingSnapshot baseline;

        synchronized (lock) {
            final long nowNs = clock.nanoTime();

            if (manualOpen != null) {
                events.add(closeLocked(manualOpen, nowNs));
                manualOpen = null;
            }

            // A manual view always shifts the referrer, even onto the same name.
            previousName = currentName;
            previousInstanceId = currentInstanceId;

            // A declared load start is consumed by this call, and ignored if it is older than the
            // longest load time the agent vouches for.
            Long loadStartNs = appearance.loadStartNanos;
            if (pendingManualLoadStartNs != null) {
                final double pendingMs = (nowNs - pendingManualLoadStartNs) / (double) NANOS_PER_MILLI;
                loadStartNs = (pendingMs >= 0 && pendingMs <= MAX_LOAD_TIME_MS) ? pendingManualLoadStartNs : null;
                pendingManualLoadStartNs = null;
            }

            final Visit visit = newVisitLocked(appearance, viewName, nowNs, true);
            resolveLoadTime(visit, loadStartNs, appearance.loadTimeUnavailableReason, nowNs,
                    LoadTimeUnavailableReason.noLoadStartDeclared);
            viewInstanceId = visit.viewInstanceId;

            setCurrentLocked(visit);
            transitionGeneration++;
            manualOpen = visit;
            baseline = timingSnapshotLocked();
        }

        flushDeferredLogs();
        emitAll(events);
        timing.recordInitialDisplay(baseline);
        return viewInstanceId;
    }

    /**
     * The customer declares that construction of the next manually-set view starts now. The next
     * {@link #onManualViewSet} consumes it. Calling it again before then replaces the pending
     * start (last call wins). It is cleared on background and on a new session, and a start older
     * than the longest accepted load time is ignored when consumed.
     */
    public void beginManualViewLoad() {
        synchronized (lock) {
            pendingManualLoadStartNs = clock.nanoTime();
        }
    }

    /** A new session began. Anything declared for the previous session no longer applies. */
    public void onSessionStarted() {
        synchronized (lock) {
            pendingManualLoadStartNs = null;
        }
        timing.resetUnattributedCapForNewSession();
    }

    /**
     * An automatic view stopped being visible, without saying why. If it was the one on top and
     * another view is still open beneath it, that view becomes current again at once. See
     * {@link #onViewDisappeared(String, ViewDeparture)}.
     *
     * @param viewInstanceId the id returned by {@link #onViewAppeared}
     */
    public void onViewDisappeared(String viewInstanceId) {
        onViewDisappeared(viewInstanceId, ViewDeparture.UNKNOWN);
    }

    /**
     * An automatic view stopped being visible. Ignored unless it names an open visit, so a late
     * disappear for a view that is already closed cannot report it twice.
     * <p>
     * If the view that left was the one on top and another view is still open underneath it (a
     * dialog dismissed over a screen that never left), that view becomes current again so the next
     * referrer and any event recorded meanwhile name the screen the user is looking at. That records
     * nothing: the uncovered screen's visit is still open and reports itself when it ends.
     * <p>
     * A {@link ViewDeparture#LEAVING} view hands over to whatever the runtime shows next, so the
     * screen beneath only becomes current if nothing else has appeared by the time the deferred
     * executor runs. Otherwise a fragment replaced by another would be followed by its host.
     *
     * @param viewInstanceId the id returned by {@link #onViewAppeared}
     * @param departure      why the view stopped being visible
     */
    public void onViewDisappeared(String viewInstanceId, ViewDeparture departure) {
        if (viewInstanceId == null) {
            return;
        }

        final Map<String, Object> event;
        final Visit departed;
        final long generation;
        final boolean deferResurface;
        synchronized (lock) {
            final boolean wasTop = isTopLocked(viewInstanceId);
            departed = open.remove(viewInstanceId);
            if (departed == null) {
                event = null;
                generation = 0;
                deferResurface = false;
            } else {
                event = closeLocked(departed, clock.nanoTime());

                if (viewInstanceId.equals(currentInstanceId)) {
                    currentVisitOpen = false;
                }

                generation = transitionGeneration;
                deferResurface = wasTop && !currentIsManual && departure == ViewDeparture.LEAVING;
                if (wasTop && !currentIsManual && !deferResurface) {
                    resurfaceTopLocked(departed);
                }
            }
        }

        if (departed == null) {
            // Logged outside the lock: the logger can take locks of its own, or write to a file.
            log.debug("MobileViewContext.onViewDisappeared(): [" + viewInstanceId + "] is not an open visit, ignoring.");
            return;
        }

        emit(event);

        if (deferResurface) {
            deferredExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    synchronized (lock) {
                        // Something appeared meanwhile: it is the screen the user is on.
                        if (transitionGeneration == generation && !currentIsManual) {
                            resurfaceTopLocked(departed);
                        }
                    }
                }
            });
        }
    }

    /**
     * The app went to the background. Ends every open visit, so the last screens before
     * backgrounding are reported, but not the view: current and previous are unchanged, and the
     * current instance id stays that of the visit that just closed. Visits from a producer that
     * asked for it are re-opened by {@link #onAppForegrounded}; a manual view is not, since the
     * agent can observe that a customer named a screen, not that it is still up.
     */
    public void onAppBackgrounded() {
        final List<Map<String, Object>> events = new ArrayList<>();

        synchronized (lock) {
            pendingManualLoadStartNs = null;

            // Nothing is open: a repeated background callback. Keep what the first one set aside
            // to re-open, rather than replacing it with an empty list.
            if (open.isEmpty() && manualOpen == null) {
                return;
            }

            final long nowNs = clock.nanoTime();
            // Anything already waiting for the foreground stays waiting: another background
            // callback before it must not forget it. A screen reported again replaces its entry.
            final List<Visit> reopen = new ArrayList<>(reopenOnForeground);

            for (Visit visit : open.values()) {
                events.add(closeLocked(visit, nowNs));
                if (visit.reopenOnForeground) {
                    for (Iterator<Visit> waiting = reopen.iterator(); waiting.hasNext(); ) {
                        if (waiting.next().viewName.equals(visit.viewName)) {
                            waiting.remove();
                        }
                    }
                    reopen.add(visit);
                }
            }
            open.clear();

            if (manualOpen != null) {
                events.add(closeLocked(manualOpen, nowNs));
                manualOpen = null;
            }

            currentVisitOpen = false;
            reopenOnForeground = reopen;
        }

        emitAll(events);
    }

    /**
     * The app returned to the foreground. Starts a new visit, oldest first, for every visit that
     * backgrounding ended and asked to be re-opened: a fresh viewInstanceId and no loadTimeMs
     * (nothing was built, the app was merely resumed). Each goes through the same rule as any other
     * appearance, so the last one re-opened ends up current. A visit the producer has already
     * reported again is left alone, so it is not counted twice.
     */
    public void onAppForegrounded() {
        final List<Map<String, Object>> events = new ArrayList<>(1);

        synchronized (lock) {
            final List<Visit> candidates = reopenOnForeground;
            reopenOnForeground = Collections.emptyList();

            if (candidates.isEmpty()) {
                return;
            }

            final long nowNs = clock.nanoTime();
            for (Visit before : candidates) {
                if (isOpenByNameLocked(before.viewName)) {
                    continue;
                }

                final ViewAppearance reappearance = ViewAppearance.builder(before.viewName)
                        .viewClass(before.viewClass)
                        .uiFramework(before.uiFramework)
                        .attributes(before.attributes)
                        .reopenOnForeground(true)
                        .build();

                appearLocked(reappearance, before.viewName, nowNs, events);
            }
        }

        flushDeferredLogs();
        emitAll(events);
    }

    /**
     * The current and previous view as one consistent snapshot. The current view is the screen the
     * user is on, whether or not its visit is open: it stays after a background, and its instance
     * id is then that of the visit that closed. Null only before any view has been reported.
     */
    public ViewReferrer getReferrer() {
        synchronized (lock) {
            return new ViewReferrer(currentName, currentInstanceId, previousName, previousInstanceId);
        }
    }

    /**
     * The current view's identity and timing origins, for a timing recorded against it. There is no
     * current view in the background, where no visit is open: what a mark would measure from then
     * includes the time the app spent away.
     */
    public ViewTimingSnapshot snapshotForTiming() {
        synchronized (lock) {
            return timingSnapshotLocked();
        }
    }

    // Must be called with the lock held.
    private ViewTimingSnapshot timingSnapshotLocked() {
        if (!currentVisitOpen || currentName == null) {
            return ViewTimingSnapshot.noView();
        }
        return new ViewTimingSnapshot(currentName, currentInstanceId, previousName,
                currentAppearNs, currentLoadStartNs, true);
    }

    /** @return true if the visit with this instance id is still open (automatic or manual) */
    public boolean isVisitOpen(String viewInstanceId) {
        if (viewInstanceId == null) {
            return false;
        }
        synchronized (lock) {
            return open.containsKey(viewInstanceId)
                    || (manualOpen != null && manualOpen.viewInstanceId.equals(viewInstanceId));
        }
    }

    /** @return true while the current view's visit is open (false in the background) */
    public boolean isCurrentVisitOpen() {
        synchronized (lock) {
            return currentVisitOpen;
        }
    }

    /** Resets all state. Test use only. */
    public void reset() {
        timing.resetForTesting();
        synchronized (lock) {
            currentName = null;
            currentInstanceId = null;
            currentVisitOpen = false;
            currentIsManual = false;
            previousName = null;
            previousInstanceId = null;
            open.clear();
            manualOpen = null;
            reopenOnForeground = Collections.emptyList();
            transitionGeneration = 0;
            pendingManualLoadStartNs = null;
            currentAppearNs = 0;
            currentLoadStartNs = null;
            deferredLogs.clear();
        }
    }

    // An automatic view becomes visible. Must be called with the lock held; events collects what
    // that ends (an open manual view, or the oldest visit past the cap), to be emitted afterwards.
    private String appearLocked(ViewAppearance appearance, String viewName, long nowNs, List<Map<String, Object>> events) {
        if (manualOpen != null) {
            events.add(closeLocked(manualOpen, nowNs));
            manualOpen = null;
        }

        // A screen replacing itself (a new instance of the same view) keeps the referrer it
        // already had: shifting would make the screen its own previousView.
        if (!viewName.equals(currentName)) {
            previousName = currentName;
            previousInstanceId = currentInstanceId;
        }

        final Visit visit = newVisitLocked(appearance, viewName, nowNs, false);
        resolveLoadTime(visit, appearance.loadStartNanos, appearance.loadTimeUnavailableReason, nowNs, null);

        setCurrentLocked(visit);
        transitionGeneration++;

        open.put(visit.viewInstanceId, visit);
        while (open.size() > MAX_OPEN_VISITS) {
            final Iterator<Visit> oldest = open.values().iterator();
            events.add(closeLocked(oldest.next(), nowNs));
            oldest.remove();
        }
        return visit.viewInstanceId;
    }

    // Customer attributes minus every schema key: they can never overwrite one, and the caller is
    // told which were rejected.
    // Must be called with the lock held.
    private Map<String, Object> withoutSchemaKeys(Map<String, Object> attributes, String viewName) {
        if (attributes.isEmpty()) {
            return attributes;
        }
        final Map<String, Object> accepted = new HashMap<>();
        for (Map.Entry<String, Object> attribute : attributes.entrySet()) {
            if (SCHEMA_KEYS.contains(attribute.getKey())) {
                deferredLogs.add(DeferredLog.warn("MobileViewContext: attribute [" + attribute.getKey() + "] on view ["
                        + viewName + "] is reserved for the MobileView schema and was ignored."));
            } else {
                accepted.put(attribute.getKey(), attribute.getValue());
            }
        }
        return accepted;
    }

    private static String validName(ViewAppearance appearance) {
        if (appearance == null) {
            return null;
        }
        final String viewName = truncate(appearance.viewName);
        if (viewName == null || viewName.isEmpty()) {
            log.warn("MobileViewContext: view name is null or empty, ignoring.");
            return null;
        }
        return viewName;
    }

    // Must be called with the lock held.
    private Visit newVisitLocked(ViewAppearance appearance, String viewName, long nowNs, boolean manual) {
        final Visit visit = new Visit();
        visit.viewName = viewName;
        visit.viewInstanceId = UUID.randomUUID().toString();
        visit.viewClass = isEmpty(appearance.viewClass) ? viewName : appearance.viewClass;
        visit.uiFramework = resolveFramework(appearance.uiFramework);
        visit.attributes = withoutSchemaKeys(appearance.attributes, viewName);
        visit.manual = manual;
        visit.reopenOnForeground = !manual && appearance.reopenOnForeground;
        visit.appearedAtNs = nowNs;
        // Captured now and carried to the event at the end of the visit, by which time the
        // context has moved on.
        visit.previousView = previousName;
        visit.previousViewInstanceId = previousInstanceId;
        return visit;
    }

    // Must be called with the lock held.
    private void setCurrentLocked(Visit visit) {
        currentName = visit.viewName;
        currentInstanceId = visit.viewInstanceId;
        currentVisitOpen = true;
        currentIsManual = visit.manual;
        currentAppearNs = visit.appearedAtNs;
        currentLoadStartNs = visit.loadStartNs;
    }

    // Must be called with the lock held.
    private boolean isOpenByNameLocked(String viewName) {
        for (Visit visit : open.values()) {
            if (visit.viewName.equals(viewName)) {
                return true;
            }
        }
        return false;
    }

    // Must be called with the lock held.
    private boolean isTopLocked(String viewInstanceId) {
        String last = null;
        for (String id : open.keySet()) {
            last = id;
        }
        return viewInstanceId.equals(last);
    }

    // Makes the view now on top of the open stack current again. Must be called with the lock held,
    // after the departed visit was removed.
    private void resurfaceTopLocked(Visit departed) {
        Visit uncovered = null;
        for (Visit visit : open.values()) {
            uncovered = visit;
        }
        // Same name would emit an edge from a screen to itself.
        if (uncovered == null || uncovered.viewName.equals(departed.viewName)) {
            return;
        }

        previousName = departed.viewName;
        previousInstanceId = departed.viewInstanceId;
        currentName = uncovered.viewName;
        currentInstanceId = uncovered.viewInstanceId;
        currentVisitOpen = true;
        currentIsManual = false;
        // It was never rebuilt: marks measure from the moment it was uncovered, and it has no
        // construction start to time a baseline from.
        currentAppearNs = clock.nanoTime();
        currentLoadStartNs = null;
    }

    // Exactly one of loadTimeMs / loadTimeUnavailableReason is always set (IDD 5.3.4).
    // Must be called with the lock held.
    private void resolveLoadTime(Visit visit, Long loadStartNanos, LoadTimeUnavailableReason producerReason,
                                        long appearedAtNs, LoadTimeUnavailableReason defaultReason) {
        if (loadStartNanos != null) {
            final double loadTimeMs = (appearedAtNs - loadStartNanos) / (double) NANOS_PER_MILLI;

            // A measured 0 is sent as 0. Negative or implausibly long means the start does not
            // belong to this visit, so it is treated as unobserved.
            if (loadTimeMs >= 0 && loadTimeMs <= MAX_LOAD_TIME_MS) {
                visit.loadTimeMs = loadTimeMs;
                visit.loadStartNs = loadStartNanos;
                return;
            }
            deferredLogs.add(DeferredLog.debug("MobileViewContext: [" + visit.viewName + "] load time " + loadTimeMs
                    + "ms is out of range, omitting."));
            visit.loadTimeUnavailableReason = LoadTimeUnavailableReason.noConstructionObserved;
            return;
        }

        if (producerReason != null) {
            visit.loadTimeUnavailableReason = producerReason;
        } else {
            visit.loadTimeUnavailableReason = defaultReason != null
                    ? defaultReason : LoadTimeUnavailableReason.noConstructionObserved;
        }
    }

    // Builds the event for a visit that has ended. Must be called with the lock held. The event is
    // emitted after the lock is released.
    private Map<String, Object> closeLocked(Visit visit, long nowNs) {
        // Customer attributes go in first, so a schema attribute always wins.
        final Map<String, Object> event = new HashMap<>(visit.attributes);

        event.put(AnalyticsAttribute.MOBILE_VIEW_NAME_ATTRIBUTE, visit.viewName);
        event.put(AnalyticsAttribute.MOBILE_VIEW_CLASS_ATTRIBUTE, visit.viewClass);
        event.put(AnalyticsAttribute.MOBILE_VIEW_INSTANCE_ID_ATTRIBUTE, visit.viewInstanceId);
        event.put(AnalyticsAttribute.MOBILE_VIEW_UI_FRAMEWORK_ATTRIBUTE, visit.uiFramework.getWireValue());
        event.put(AnalyticsAttribute.MOBILE_VIEW_TIME_VISIBLE_MS_ATTRIBUTE,
                Math.max(0d, (nowNs - visit.appearedAtNs) / (double) NANOS_PER_MILLI));

        if (visit.loadTimeMs != null) {
            event.put(AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_MS_ATTRIBUTE, visit.loadTimeMs);
        } else {
            event.put(AnalyticsAttribute.MOBILE_VIEW_LOAD_TIME_UNAVAILABLE_REASON_ATTRIBUTE, visit.loadTimeUnavailableReason.name());
        }

        if (!isEmpty(visit.previousView)) {
            event.put(AnalyticsAttribute.MOBILE_VIEW_PREVIOUS_VIEW_ATTRIBUTE, visit.previousView);
            if (!isEmpty(visit.previousViewInstanceId)) {
                event.put(AnalyticsAttribute.MOBILE_VIEW_PREVIOUS_VIEW_INSTANCE_ID_ATTRIBUTE, visit.previousViewInstanceId);
            }
        }

        return event;
    }

    // Writes what was queued under the lock. Called after the lock is released.
    private void flushDeferredLogs() {
        final List<DeferredLog> pending;
        synchronized (lock) {
            if (deferredLogs.isEmpty()) {
                return;
            }
            pending = new ArrayList<>(deferredLogs);
            deferredLogs.clear();
        }
        for (DeferredLog entry : pending) {
            if (entry.warn) {
                log.warn(entry.message);
            } else {
                log.debug(entry.message);
            }
        }
    }

    private static final class DeferredLog {
        final boolean warn;
        final String message;

        private DeferredLog(boolean warn, String message) {
            this.warn = warn;
            this.message = message;
        }

        static DeferredLog warn(String message) {
            return new DeferredLog(true, message);
        }

        static DeferredLog debug(String message) {
            return new DeferredLog(false, message);
        }
    }

    private static void emitAll(List<Map<String, Object>> events) {
        for (Map<String, Object> event : events) {
            emit(event);
        }
    }

    private static void emit(Map<String, Object> event) {
        if (event != null) {
            MobileViewEventFacade.recordMobileView(event);
        }
    }

    private static UiFramework resolveFramework(UiFramework framework) {
        if (framework == null) {
            return UiFramework.Manual;
        }
        return framework;
    }

    private static boolean isEmpty(String value) {
        return value == null || value.isEmpty();
    }

    /** Cuts at {@link #MAX_VIEW_NAME_LENGTH} characters without splitting a surrogate pair. */
    static String truncate(String value) {
        if (value == null || value.length() <= MAX_VIEW_NAME_LENGTH) {
            return value;
        }
        int end = MAX_VIEW_NAME_LENGTH;
        if (Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }

    private static final class Visit {
        String viewName;
        String viewClass;
        String viewInstanceId;
        UiFramework uiFramework;
        Map<String, Object> attributes;
        boolean reopenOnForeground;
        boolean manual;
        long appearedAtNs;
        Double loadTimeMs;
        Long loadStartNs;
        LoadTimeUnavailableReason loadTimeUnavailableReason;
        String previousView;
        String previousViewInstanceId;
    }
}
