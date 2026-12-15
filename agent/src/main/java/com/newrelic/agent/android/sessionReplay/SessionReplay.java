package com.newrelic.agent.android.sessionReplay;

import static com.newrelic.agent.android.util.Constants.SessionReplay.FIRST_TIMESTAMP;
import static com.newrelic.agent.android.util.Constants.SessionReplay.LAST_TIMESTAMP;

import android.app.Application;
import android.os.Handler;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.newrelic.agent.android.AgentConfiguration;
import com.newrelic.agent.android.ApplicationFramework;
import com.newrelic.agent.android.sessioncontext.SessionContextStore;
import com.newrelic.agent.android.analytics.AnalyticsControllerImpl;
import com.newrelic.agent.android.analytics.AnalyticsEvent;
import com.newrelic.agent.android.analytics.EventListener;
import com.newrelic.agent.android.analytics.EventManager;
import com.newrelic.agent.android.analytics.EventManagerImpl;
import com.newrelic.agent.android.background.ApplicationStateEvent;
import com.newrelic.agent.android.background.ApplicationStateListener;
import com.newrelic.agent.android.background.ApplicationStateMonitor;
import com.newrelic.agent.android.harvest.Harvest;
import com.newrelic.agent.android.harvest.HarvestLifecycleAware;
import com.newrelic.agent.android.logging.AgentLog;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.metric.MetricNames;
import com.newrelic.agent.android.sessionReplay.capture.SessionReplayFileManager;
import com.newrelic.agent.android.sessionReplay.recovery.SessionReplayOrphanRecoverer;

import java.io.File;
import com.newrelic.agent.android.sessionReplay.capture.SessionReplayFrame;
import com.newrelic.agent.android.sessionReplay.capture.SessionReplayProcessor;
import com.newrelic.agent.android.sessionReplay.capture.ViewDrawInterceptor;
import com.newrelic.agent.android.sessionReplay.internal.OnFrameTakenListener;
import com.newrelic.agent.android.sessionReplay.viewMapper.ComposeImageThingy;
import com.newrelic.agent.android.sessionReplay.viewMapper.SessionReplayImageViewThingy;
import com.newrelic.agent.android.sessionReplay.touch.OnTouchRecordedListener;
import com.newrelic.agent.android.sessionReplay.touch.TouchTracker;
import com.newrelic.agent.android.sessionReplay.models.RRWebEvent;
import com.newrelic.agent.android.stats.StatsEngine;
import com.newrelic.agent.android.util.Constants;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import curtains.Curtains;

public class SessionReplay implements OnFrameTakenListener, HarvestLifecycleAware, OnTouchRecordedListener, ApplicationStateListener, EventListener {
    private static Application application;
    private static Handler uiThreadHandler;
    private static AgentConfiguration agentConfiguration;
    private static SessionReplayActivityLifecycleCallbacks sessionReplayActivityLifecycleCallbacks;
    private static SessionReplayProcessor processor;
    private static ViewDrawInterceptor viewDrawInterceptor;
    private static final SessionReplay instance = new SessionReplay();
    private SessionReplayFileManager fileManager;
    protected static final AgentLog log = AgentLogManager.getAgentLog();
    private static boolean isFirstChunk = true;
    private static final AtomicBoolean takeFullSnapshot = new AtomicBoolean(true);
    private static volatile SessionReplayModeManager modeManager;

    // Flutter captures and encodes its own replay and hands the rrweb events to
    // recordSessionReplayEvents(). One worker thread parses and appends them, so Dart's order is kept.
    // The gate is closed unless the framework is Flutter: an add-to-app host starts the agent itself, so
    // its framework stays Native, native capture stays on, and Dart's events would mix with native frames.
    private static final SessionReplayEventIngestor eventIngestor = new SessionReplayEventIngestor(
            () -> isExternalCaptureSource() ? getCurrentMode() : null,
            SessionReplayEventIngestor.singleThreadExecutor(),
            SessionReplayFileManager::appendRawEvents,
            // a lambda, not isHarvesting::get: the flag is declared further down, so a method reference
            // would read it while this field is initialized, when it is still null. The class name is
            // needed because javac rejects a simple-name reference to a field declared later.
            () -> SessionReplay.isHarvesting.get(),
            () -> StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_SESSION_REPLAY_INGEST_PARSE_FAILED),
            // read on the caller's thread to stamp a batch, and on the ingest thread to check the stamp
            () -> AgentConfiguration.getInstance().getSessionID());

    /**
     * True when another SDK captures and encodes the replay and hands the events to
     * {@link #recordSessionReplayEvents}. Flutter draws its own surface, so native capture would
     * record it as a blank screen and write native frames into the same file as Flutter's events.
     * <p>
     * Derived from the platform on every call, so a session restart re-evaluates it.
     */
    @VisibleForTesting
    static boolean isExternalCaptureSource() {
        AgentConfiguration configuration = agentConfiguration;
        return configuration != null
                && configuration.getApplicationFramework() == ApplicationFramework.Flutter;
    }

    /**
     * Whether an upload holds the Meta its player needs to start. A native capture writes a Meta
     * with every full snapshot, so native uploads keep reporting true. Only a Flutter upload, whose
     * later chunks hold incrementals alone, can lack one.
     */
    @VisibleForTesting
    static boolean hasMeta(JsonArray events) {
        return !isExternalCaptureSource() || RrwebEvents.containsMeta(events);
    }

    // Process-lifetime: listeners survive deInitialize() and session restarts (NR-645445).
    // The mode source is read under the notifier's lock, so it must not take other locks.
    private static final SessionReplayConfigNotifier configNotifier = new SessionReplayConfigNotifier(
            () -> {
                SessionReplayMode mode = getCurrentMode();
                return mode != null ? mode : SessionReplayMode.OFF;
            },
            SessionReplayConfigNotifier.mainThreadExecutor(),
            // also read under the notifier's lock: it takes no lock of its own while the id exists
            () -> AgentConfiguration.getInstance().getSessionID());

    // Guards against double-init. initSessionReplay is invoked from both agent boot and
    // onHarvestConnected; without this flag the second call would recreate the processor,
    // file manager, and re-register the Harvest listener (causing onHarvest() to fire twice
    // per cycle). Cleared in deInitialize() so onSessionRestarted can re-init normally.
    private static final AtomicBoolean isInitialized = new AtomicBoolean(false);
    private static final AtomicBoolean orphanRecoveryDone = new AtomicBoolean(false);

    // Registers `instance` with ApplicationStateMonitor exactly once for the process lifetime
    // (never unregistered, matching AndroidAgentImpl's own registration), so the
    // applicationBackgrounded()/applicationForegrounded() handlers below actually run.
    private static final AtomicBoolean listenerRegistered = new AtomicBoolean(false);

    // Buffer for queuing frames and touch data that arrive during harvest
    private static final AtomicBoolean isHarvesting = new AtomicBoolean(false);
    private final List<List<RRWebEvent>> frameBufferDuringHarvest =
            Collections.synchronizedList(new ArrayList<>());
    private final List<TouchTracker> touchBufferDuringHarvest =
            Collections.synchronizedList(new ArrayList<>());

    // Sliding window for ERROR mode
    private static final long SLIDING_WINDOW_MS = 15000L; // 15 seconds
    private static ScheduledExecutorService slidingWindowExecutor;
    private static ScheduledFuture<?> slidingWindowTask;

    /**
     * Sets whether the next snapshot should be a full snapshot or incremental.
     * This can be called from any class to force a full snapshot on the next capture.
     *
     * @param shouldTakeFullSnapshot true to take a full snapshot, false for incremental
     */
    public static void setTakeFullSnapshot(boolean shouldTakeFullSnapshot) {
        takeFullSnapshot.set(shouldTakeFullSnapshot);
        log.audit("SessionReplay: takeFullSnapshot set to " + shouldTakeFullSnapshot);
    }

    /**
     * Gets the current takeFullSnapshot value.
     *
     * @return true if the next snapshot will be a full snapshot, false otherwise
     */
    public static boolean shouldTakeFullSnapshot() {
        return takeFullSnapshot.get();
    }

    /**
     * Initializes the SessionReplay system with a specific recording mode.
     * This method sets up the necessary callbacks, handlers, and starts recording.
     * Should be called from the application's onCreate method.
     *
     * @param application     The application instance
     * @param uiThreadHandler Handler for the UI thread
     * @param agentConfiguration The agent configuration
     * @param mode The recording mode (FULL, ERROR, or OFF)
     */
    public static void initialize(Application application, Handler uiThreadHandler, AgentConfiguration agentConfiguration, SessionReplayMode mode) {
        if (application == null) {
            log.error("Cannot initialize with null application");
            return;
        }

        if (uiThreadHandler == null) {
            log.error("Cannot initialize with null UI thread handler");
            return;
        }

        if (mode == null) {
            log.error("Cannot initialize with null mode");
            return;
        }

        SessionReplay.application = application;
        SessionReplay.uiThreadHandler = uiThreadHandler;
        SessionReplay.agentConfiguration = agentConfiguration;

        // Initialize the singleton mode manager with the provided mode
        modeManager = SessionReplayModeManager.getInstance(agentConfiguration.getSessionReplayConfiguration());
        // Transition to the provided mode if not already in it
        modeManager.transitionTo(mode, "Initialization");

        if (isExternalCaptureSource()) {
            log.debug("SessionReplay: native capture is suppressed, the platform captures its own replay");
            sessionReplayActivityLifecycleCallbacks = null;
        } else {
            sessionReplayActivityLifecycleCallbacks = new SessionReplayActivityLifecycleCallbacks(instance,application,modeManager);
            registerCallbacks();
        }

        if (listenerRegistered.compareAndSet(false, true)) {
            ApplicationStateMonitor.getInstance().addApplicationStateListener(instance);
        }
    }

    /**
     * Deinitializes the SessionReplay system.
     * This method cleans up resources, unregisters callbacks, and stops recording.
     * Should be called when the application is being terminated or when session replay
     * functionality needs to be disabled.
     */
    public static void deInitialize() {
        if(application == null) {
            return;
        }
        unregisterCallbacks();
        Harvest.removeHarvestListener(instance);
        stopRecording();
        // The window belongs to the session that is ending; the next session starts its own, if it needs one
        stopSlidingWindowTimer();

        // Shutdown file manager
        SessionReplayFileManager.shutdown();

        // Release the ~8 MB (4 MB View + 4 MB Compose) of cached base64 image data. This path
        // (shutdown, session restart) doesn't necessarily coincide with the app being
        // backgrounded, so it can't rely on applicationBackgrounded() alone to free these.
        SessionReplayImageViewThingy.clearImageCache();
        ComposeImageThingy.clearImageCache();

        // Otherwise getCurrentMode()/isReplayRecording() would keep reporting the prior
        // session's mode until the next initialize() re-assigns it.
        modeManager = null;

        isInitialized.set(false);
        log.debug("Session replay deinitialized");
    }

    @Override
    public void onHarvestBefore() {
        // Only prepare for harvest when in FULL mode
        if (modeManager != null && modeManager.getCurrentMode() == SessionReplayMode.FULL) {
            // Mark that harvest is starting - pause frame writes to prevent race condition
            isHarvesting.set(true);
            log.debug("SessionReplay: Harvest started, pausing frame writes");
        }
    }

    @Override
    public void onHarvest() {
        // Only harvest when in FULL mode
        if (modeManager == null || modeManager.getCurrentMode() == SessionReplayMode.ERROR) {
            log.debug("SessionReplay: Skipping harvest - in Error mode (buffered data not ready)");
            return;
        }

        log.debug("Harvest started, reading frames and touch data from file as JSON array");

        // Read all events from the file as JsonArray
        JsonArray jsonArray = SessionReplayFileManager.readEventsAsJsonArray();

        if (jsonArray.isEmpty()) {
            log.debug("No events found in file to process.");
            return;
        }

        Map<String, Object> attributes = new HashMap<>();

        // Extract first timestamp from the first event in the JsonArray
        long firstTimestamp = System.currentTimeMillis();
        try {
            if (!jsonArray.isEmpty()) {
                JsonObject firstEvent = jsonArray.get(0).getAsJsonObject();
                if (firstEvent.has("timestamp")) {
                    long eventTimestamp = firstEvent.get("timestamp").getAsLong();
                    if (eventTimestamp > 0) {
                        firstTimestamp = eventTimestamp;
                    }
                }
            }
            log.debug("Using first event timestamp from file: " + firstTimestamp);
        } catch (Exception e) {
            log.warn("Failed to extract first event timestamp");
        }

        // Extract last timestamp from the last event in the JsonArray
        long lastTimestamp = System.currentTimeMillis();
        try {
            if (!jsonArray.isEmpty()) {
                JsonObject lastEvent = jsonArray.get(jsonArray.size() - 1).getAsJsonObject();
                if (lastEvent.has("timestamp")) {
                    long eventTimestamp = lastEvent.get("timestamp").getAsLong();
                    if (eventTimestamp > 0) {
                        lastTimestamp = eventTimestamp;
                    }
                }
            }
            log.debug("Using last event timestamp from file: " + lastTimestamp);
        } catch (Exception e) {
            log.warn("Failed to extract last event timestamp, using current time");
        }

        attributes.put(FIRST_TIMESTAMP, firstTimestamp);
        attributes.put(LAST_TIMESTAMP, lastTimestamp);
        attributes.put(Constants.SessionReplay.IS_FIRST_CHUNK, isFirstChunk);
        attributes.put(Constants.SessionReplay.HAS_META, hasMeta(jsonArray));

        log.info("SessionReplay harvest: " + jsonArray.size() + " events, timestamps [" + firstTimestamp + " - " + lastTimestamp + "], isFirstChunk=" + isFirstChunk);

        // Convert JsonArray to JSON string and report
        String jsonArrayString = new Gson().toJson(jsonArray);
        SessionReplayReporter.reportSessionReplayData(jsonArrayString.getBytes(), attributes);

        // Clear file after successful harvest
        fileManager.clearWorkingFileWhileRunningSession();
        isFirstChunk = false;
        persistSrState(true, false);
        takeFullSnapshot.set(true);

    }


    private static void registerCallbacks() {
        application.registerActivityLifecycleCallbacks(sessionReplayActivityLifecycleCallbacks);
    }

    private static void unregisterCallbacks() {
        // null when native capture is suppressed: nothing was registered
        if (sessionReplayActivityLifecycleCallbacks != null) {
            application.unregisterActivityLifecycleCallbacks(sessionReplayActivityLifecycleCallbacks);
        }
    }

    public static void initSessionReplay(SessionReplayMode mode) {
        if (!isInitialized.compareAndSet(false, true)) {
            log.debug("Session replay already initialized; skipping duplicate init for mode: " + mode);
            return;
        }
        // the draw interceptor only exists for native capture
        viewDrawInterceptor = isExternalCaptureSource() ? null : new ViewDrawInterceptor(instance,agentConfiguration);
        processor = new SessionReplayProcessor();
        // Initialize file manager
        instance.fileManager = new SessionReplayFileManager(processor);
        SessionReplayFileManager.initialize(application);

        if(mode == SessionReplayMode.ERROR) {
            // Register SessionReplay as event listener using composite pattern
            // This allows SessionReplay to always listen for NetworkRequestErrorEvent while also supporting user-provided listeners
            EventManager eventManager = AnalyticsControllerImpl.getInstance().getEventManager();
            EventListener currentListener = ((EventManagerImpl) eventManager).getListener();

            // Wrap current listener (or create new composite) to ensure SessionReplay is always included
            if (currentListener instanceof CompositeEventListener) {
                // If already a composite, set SessionReplay as the session replay listener
                ((CompositeEventListener) currentListener).setSessionReplayListener(instance);
            } else {
                // Create new composite with SessionReplay and current listener
                CompositeEventListener composite = new CompositeEventListener(instance);
                if (currentListener != eventManager) {
                    // Only preserve current listener if it's not the default EventManager itself
                    composite.setUserListener(currentListener);
                }
                eventManager.setEventListener(composite);
            }
        }

        StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_SESSION_REPLAY_INIT);
        startRecording(mode);
        isFirstChunk = true;
        log.debug("Session replay initialized successfully with mode: " + mode);
    }

    /**
     * Starts recording with the specified mode.
     *
     * @param mode The SessionReplayMode to use for recording (FULL or ERROR)
     */
    public static void startRecording(SessionReplayMode mode) {
        log.debug("Starting SessionReplay recording with mode: " + mode);
        Harvest.addHarvestListener(instance);
        takeFullSnapshot.set(true); // Force full snapshot when starting recording

        // Start sliding window timer if in ERROR mode. Any other mode must not inherit the previous
        // session's timer: it would keep pruning the new session's working file.
        if (mode == SessionReplayMode.ERROR) {
            startSlidingWindowTimer();
        } else {
            stopSlidingWindowTimer();
            if (mode == SessionReplayMode.FULL) {
                persistSrState(true, true);
            }
        }

        if (isExternalCaptureSource()) {
            // The harvest listener, snapshot flag, sliding window and persisted state above stay.
            // Only native capture is skipped: the Curtains listener, the draw interceptor and the touch interceptor.
            log.debug("SessionReplay: native capture is suppressed, not attaching view interceptors");
            return;
        }

        // curtains.Curtains is a main-thread-only, non-thread-safe API (NR-608999): every
        // access must happen inside this single post() so the calling thread never races
        // the main thread on Curtains' internal LazyThreadSafetyMode.NONE delegate. The
        // listener must be registered before the decorViews.length == 0 early return,
        // otherwise cold start (no root view yet) never registers a listener at all.
        uiThreadHandler.post(() -> {
            Curtains.getOnRootViewsChangedListeners().add((view, added) -> {
                if (added) {
                    viewDrawInterceptor.Intercept(new View[]{view});
                } else {
                    viewDrawInterceptor.removeIntercept(new View[]{view});
                }
            });

            View[] decorViews = Curtains.getRootViews().toArray(new View[0]);//WindowManagerSpy.windowManagerMViewsArray();

            // Check if decorViews is not empty before accessing
            if (decorViews.length == 0) {
                log.warn("No root views available, skipping initial recording setup");
                return;
            }

            viewDrawInterceptor.Intercept(decorViews);
            sessionReplayActivityLifecycleCallbacks.setupTouchInterceptorForWindow(decorViews[0]);
        });
    }


    public static void stopRecording() {
        if (isExternalCaptureSource()) {
            // startRecording() never attached anything, and Curtains is shared with the host app and
            // its libraries, so there is nothing of ours to clear
            return;
        }
        // See NR-608999: Curtains access must stay confined to the main thread.
        uiThreadHandler.post(() -> {
            if (viewDrawInterceptor != null) {
                viewDrawInterceptor.stopIntercept();
            }
            Curtains.getOnRootViewsChangedListeners().clear();
        });
    }

    @Override
    public void onFrameTaken(@NonNull SessionReplayFrame newFrame) {
        List<RRWebEvent> events = processor.processFrames(new ArrayList<>(List.of(newFrame)),takeFullSnapshot.get());

        // If harvest is in progress, buffer frames for later writing
        if (isHarvesting.get()) {
            log.audit("Frame received during harvest, buffering for later write");
            frameBufferDuringHarvest.add(events);
        } else {
            // Otherwise, write to file immediately
            if (fileManager != null) {
                fileManager.addFrameToFile(events);
            }
        }
        takeFullSnapshot.set(false);
    }

    @Override
    public void onTouchRecorded(TouchTracker touchTracker) {
        // If harvest is in progress, buffer touch data for later writing
        if (isHarvesting.get()) {
            log.audit("Touch data received during harvest, buffering for later write");
            touchBufferDuringHarvest.add(touchTracker);
        } else {
            // Otherwise, write to file immediately
            if (fileManager != null) {
                fileManager.addTouchToFile(touchTracker);
            }
        }
    }

    @Override
    public void applicationForegrounded(ApplicationStateEvent e) {

    }

    @Override
    public void applicationBackgrounded(ApplicationStateEvent e) {
        // delete the file if it exists
        log.debug("Deleting session replay working file on application backgrounded");
        if (fileManager != null) {
            fileManager.clearWorkingFile();
        }
        // Free the per-class image caches so a backgrounded process does not retain
        // up to ~8 MB (4 MB View + 4 MB Compose) of base64 image data until
        // process death. The next foreground capture will repopulate from drawables.
        SessionReplayImageViewThingy.clearImageCache();
        ComposeImageThingy.clearImageCache();
    }

    /**
     * Called when an event is about to be added to the analytics buffer.
     * Detects MobileRequestError events and switches SESSION REPLAY mode from ERROR to FULL.
     *
     * @param analyticsEvent The event about to be added
     * @return true to add the event, false to ignore
     */
    @Override
    public boolean onEventAdded(AnalyticsEvent analyticsEvent) {
        // Check if this is a mobile request error event

        //TODO: Uncomment when NetworkRequestErrorEvent Filter Functionality is available for mobile agents
//        if (analyticsEvent instanceof NetworkRequestErrorEvent) {
//            log.debug("SessionReplay: Mobile request error detected");
//            switchModeOnError();
//        }
        return true; // Always allow the event to be added
    }

    @Override
    public boolean onEventOverflow(AnalyticsEvent analyticsEvent) {
        return true;
    }

    @Override
    public boolean onEventEvicted(AnalyticsEvent analyticsEvent) {
        return true;
    }

    @Override
    public void onEventQueueSizeExceeded(int currentQueueSize) {
        // No-op
    }

    @Override
    public void onEventQueueTimeExceeded(int maxBufferTimeInSec) {
        // No-op
    }

    @Override
    public void onEventFlush() {
        // No-op
    }

    @Override
    public void onStart(EventManager eventManager) {
        // Register as a listener with the event manager
    }

    @Override
    public void onShutdown() {
        // No-op
    }

    @Override
    public void onHarvestFinalize() {
        // Resume frame/touch writes - allow buffered data to be written to file.
        // Runs after onHarvest() reads the file and before the network upload, so the
        // lock is released regardless of whether the upload later succeeds or fails.
        isHarvesting.set(false);
        log.debug("SessionReplay: Harvest finalized, resuming frame and touch writes");

        // Write the Flutter batches that were held during the harvest. This runs on the ingest thread,
        // so they land in order and ahead of any batch that arrives after the harvest.
        eventIngestor.flushAfterHarvest();

        // Flush any frames that were buffered during harvest
        if (!frameBufferDuringHarvest.isEmpty()) {
            log.debug("Flushing " + frameBufferDuringHarvest.size() + " buffered frames to file after harvest");
            for (List<RRWebEvent> bufferedEvents : frameBufferDuringHarvest) {
                if (fileManager != null) {
                    fileManager.addFrameToFile(bufferedEvents);
                }
            }
            frameBufferDuringHarvest.clear();
        }

        // Flush any touch data that was buffered during harvest
        if (!touchBufferDuringHarvest.isEmpty()) {
            log.debug("Flushing " + touchBufferDuringHarvest.size() + " buffered touch data to file after harvest");
            for (TouchTracker bufferedTouch : touchBufferDuringHarvest) {
                if (fileManager != null) {
                    fileManager.addTouchToFile(bufferedTouch);
                }
            }
            touchBufferDuringHarvest.clear();
        }
    }

    /**
     * Starts the sliding window timer for ERROR mode.
     * Every 15 seconds, triggers a full snapshot and prunes old data.
     */
    private static void startSlidingWindowTimer() {
        if (slidingWindowExecutor == null) {
            slidingWindowExecutor = Executors.newScheduledThreadPool(1, r -> {
                Thread t = new Thread(r, "SessionReplaySlidingWindow");
                t.setDaemon(true);
                return t;
            });
        }

        if (slidingWindowTask != null) {
            slidingWindowTask.cancel(false);
        }

        slidingWindowTask = slidingWindowExecutor.scheduleWithFixedDelay(
                SessionReplay::handleSlidingWindowTick,
                SLIDING_WINDOW_MS,
                SLIDING_WINDOW_MS,
                TimeUnit.MILLISECONDS
        );
        log.debug("SessionReplay: Sliding window timer started (15 second intervals)");
    }

    /**
     * Stops the sliding window timer for ERROR mode.
     * Called when transitioning from ERROR to FULL mode.
     */
    private static void stopSlidingWindowTimer() {
        if (slidingWindowTask != null) {
            slidingWindowTask.cancel(false);
            slidingWindowTask = null;
            log.debug("SessionReplay: Sliding window timer stopped");
        }
    }

    /**
     * Handles the 15-second sliding window tick.
     * Forces a full snapshot and prunes old data.
     */
    private static void handleSlidingWindowTick() {
        try {
            // The window only exists in ERROR mode. A tick that was already running when the mode
            // changed has nothing to prune; the prune task checks again when it runs.
            if (getCurrentMode() != SessionReplayMode.ERROR) {
                log.debug("SessionReplay: Sliding window tick skipped, not in ERROR mode");
                return;
            }
            log.debug("SessionReplay: Sliding window tick - forcing full snapshot and pruning old data");
            // Force full snapshot for next frame
            setTakeFullSnapshot(true);
            // Prune events older than 15 seconds. An external source (Flutter) takes its snapshots on
            // its own clock, so its window is cut at a Meta and not at the exact age.
            // The prune runs later on the file-write pool, so it re-checks the mode itself: after an
            // error the buffer has to reach the next harvest whole.
            SessionReplayFileManager.pruneEventsOlderThan(SLIDING_WINDOW_MS, isExternalCaptureSource(),
                    () -> getCurrentMode() == SessionReplayMode.ERROR);
        } catch (Exception e) {
            log.error("Error during sliding window tick", e);
        }
    }

    /**
     * Switches session replay mode from ERROR to FULL when an error is detected.
     * This ensures that when an error occurs during buffering, we capture full session context.
     *
     * @return true if mode was successfully transitioned to FULL, false otherwise
     */
    public static boolean switchModeOnError() {
        SessionReplayModeManager manager = modeManager;
        if (manager != null && manager.getCurrentMode() == SessionReplayMode.ERROR) {
            boolean modeChanged = manager.transitionTo(SessionReplayMode.FULL, "ErrorDetected");
            if (modeChanged) {
                // Stop the sliding window timer when switching to FULL mode
                stopSlidingWindowTimer();
                // Force a full snapshot to ensure we have complete data from this point forward
                setTakeFullSnapshot(true);
                persistSrState(true, true);
                notifyModeChanged();
                return true;
            }
        }
        return false;
    }

    /**
     * Called when an error is detected (handled exception or error log).
     * Public method that can be called from NewRelic API to notify about errors.
     * If session replay is in ERROR mode, switches to FULL mode.
     */
    public static void onError() {
        if (modeManager != null) {
            log.info("SessionReplay: Error detected, current mode: " + modeManager.getCurrentMode());
        } else {
            log.debug("SessionReplay: Error detected but session replay not initialized");
        }
        switchModeOnError();
    }

    /**
     * Persists the Session Replay state for the current session into the session manifest so a
     * next-launch recoverer can decide whether an orphaned {@code .tmp} buffer is worth uploading.
     */
    /**
     * Recover Session Replay buffers orphaned by a prior abnormal termination (force-close, ANR,
     * crash, OOM) and re-report eligible ones for upload. Runs once per launch. Must be invoked
     * after both {@code SessionReplayReporter} is initialized and the prior session's exit reasons
     * have been recorded into the manifests (i.e. after the AEI harvest on harvest-connect).
     */
    public static void recoverOrphans() {
        if (!orphanRecoveryDone.compareAndSet(false, true)) {
            return;
        }
        try {
            File srDir = SessionReplayFileManager.getSessionReplayDataStore();
            AgentConfiguration cfg = AgentConfiguration.getInstance();
            new SessionReplayOrphanRecoverer(
                    srDir, cfg.getSessionContextStore(),
                    SessionReplayReporter::reportSessionReplayData, cfg.getSessionID(),
                    cfg.getPayloadTTL(), isExternalCaptureSource())
                    .recover();
        } catch (Exception e) {
            log.error("SessionReplay: orphan recovery failed: " + e);
        }
    }

    private static void persistSrState(boolean reachedFullMode, boolean isFirstChunkValue) {
        try {
            SessionContextStore store = AgentConfiguration.getInstance().getSessionContextStore();
            if (store != null) {
                store.updateSessionReplayState(
                        AgentConfiguration.getInstance().getSessionID(), reachedFullMode, isFirstChunkValue);
            }
        } catch (Exception e) {
            log.error("SessionReplay: failed to persist SR state: " + e);
        }
    }

    /**
     * Pauses session replay recording via the public API.
     * This method allows developers to programmatically stop session replay collection.
     * Immediately triggers a harvest cycle to send any buffered data.
     *
     * Behavior:
     * - If SessionReplay is disabled or OFF: returns false
     * - If in ERROR mode: transitions to OFF, triggers harvest immediately
     * - If in FULL mode: transitions to OFF, triggers harvest immediately
     *
     * After this call:
     * - No new data is collected
     * - Buffered data up to pause point is sent immediately via harvest
     * - File is cleared after harvest completes
     *
     * Note: hasReplay attribute remains true for this session.
     *
     * @return true if recording was stopped and harvest triggered, false if already stopped/disabled
     */
    public static boolean pauseReplay() {
        SessionReplayModeManager manager = modeManager;
        if (manager == null) {
            return false;
        }
        boolean modeChanged = manager.transitionTo(SessionReplayMode.OFF, "APIPauseReplay");
        if (modeChanged) {
            stopSlidingWindowTimer();
            stopRecording();
            notifyModeChanged();
            return true;
        }
        return false;
    }

    /**
     * Stores rrweb events that were captured and encoded outside the agent, such as by the Flutter
     * plugin, for the agent's next upload.
     * <p>
     * Safe to call from any thread. On the calling thread this only runs the gate
     * ({@link #getCurrentMode()}: null and OFF are disabled, and so is every call when the
     * application framework is not Flutter), and the empty check. There is no size cap and the text is not scanned. The batch is parsed and written on a worker
     * thread. A batch that is not a JSON array of objects is dropped there, with a log line and a supportability metric, and gets no status.
     *
     * @param eventsJSON a JSON array of rrweb events, in play order
     * @return one of the {@code Constants.SessionReplay.INGEST_STATUS_*} values
     */
    public static String recordSessionReplayEvents(String eventsJSON) {
        return eventIngestor.record(eventsJSON);
    }

    /**
     * Gets the current session replay recording mode.
     * This allows developers to query the current state of session replay.
     *
     * @return The current SessionReplayMode (OFF, ERROR, or FULL), or null if not initialized
     */
    public static SessionReplayMode getCurrentMode() {
        SessionReplayModeManager manager = modeManager;
        if (manager == null) {
            return null;
        }
        return manager.getCurrentMode();
    }

    /**
     * Registers a listener for changes to the resolved Session Replay configuration and the
     * current recording mode. Each call receives an immutable map built by
     * {@link SessionReplayConfigMap}; see {@link SessionReplayConfigListener} for its keys and for
     * when it is called.
     * <p>
     * Listeners are called on the main thread, in the order the changes happened. May be called
     * before the agent starts. The listener stays registered across sessions until removed. If a
     * map was reported already, the listener is called once with the latest one. That replay is
     * also delivered asynchronously on the main thread, not inside this call.
     *
     * @param listener the listener; null is ignored, and adding the same instance twice is a no-op
     */
    public static void addConfigListener(@Nullable SessionReplayConfigListener listener) {
        configNotifier.add(listener);
    }

    /**
     * Unregisters a listener added with {@link #addConfigListener}. Unknown or null listeners are ignored.
     *
     * @param listener the listener to remove
     */
    public static void removeConfigListener(@Nullable SessionReplayConfigListener listener) {
        configNotifier.remove(listener);
    }

    /**
     * Registers a listener that is called once for each new session, right before the config
     * listeners hear that session's first configuration. See {@link SessionResetListener} for the
     * triggers, the threading and the ordering.
     * <p>
     * A listener that registers after the current session was announced is not called for it: it
     * hears the next session. Read {@code NewRelic.getSessionReplayConfiguration()} when starting.
     *
     * @param listener the listener; null is ignored, and adding the same instance twice is a no-op
     */
    public static void addSessionResetListener(@Nullable SessionResetListener listener) {
        configNotifier.addResetListener(listener);
    }

    /**
     * Unregisters a listener added with {@link #addSessionResetListener}. Unknown or null
     * listeners are ignored.
     *
     * @param listener the listener to remove
     */
    public static void removeSessionResetListener(@Nullable SessionResetListener listener) {
        configNotifier.removeResetListener(listener);
    }

    /**
     * Agent-internal: tells the listeners the configuration and recording mode as they are now.
     * Called by {@code AndroidAgentImpl} for the changes it coordinates.
     *
     * @param configuration the resolved configuration to report; null is ignored. The listeners
     *                      receive an immutable map snapshot built at the time of this call, so
     *                      later changes to this object are not seen.
     */
    public static void notifyConfigListeners(@Nullable SessionReplayConfiguration configuration) {
        if (configuration != null) {
            configNotifier.publish(configuration);
        }
    }

    @VisibleForTesting
    static void resetConfigListeners() {
        configNotifier.reset();
    }

    private static void notifyModeChanged() {
        SessionReplayModeManager manager = modeManager;
        AgentConfiguration configuration = agentConfiguration;
        if (manager == null || configuration == null) {
            return; // the session ended meanwhile; session end is silent
        }
        notifyConfigListeners(configuration.getSessionReplayConfiguration());
    }

    /**
     * Checks if session replay is currently recording (either ERROR or FULL mode).
     * This allows developers to check if session replay is active.
     *
     * @return true if recording in any mode (ERROR or FULL), false if OFF or not initialized
     */
    public static boolean isReplayRecording() {
        return modeManager != null && modeManager.isRecording();
    }

    /**
     * Transitions the session replay mode to a specified mode with a trigger reason.
     * Used internally by the API to transition between modes.
     * Handles stopping the sliding window timer when transitioning from ERROR to FULL.
     *
     * @param newMode The target SessionReplayMode
     * @param trigger The reason/trigger for the transition (for logging)
     * @return true if transition was successful, false otherwise
     */
    public static boolean transitionToMode(SessionReplayMode newMode, String trigger) {
        SessionReplayModeManager manager = modeManager;
        if (manager == null) {
            log.warn("SessionReplay: transitionToMode called but SessionReplay not initialized");
            return false;
        }

        SessionReplayMode currentMode = manager.getCurrentMode();

        // If transitioning from ERROR to FULL, stop the sliding window timer
        if (currentMode == SessionReplayMode.ERROR && newMode == SessionReplayMode.FULL) {
            stopSlidingWindowTimer();
            setTakeFullSnapshot(true);
        }

        boolean modeChanged = manager.transitionTo(newMode, trigger);
        if (modeChanged) {
            notifyModeChanged();
        }
        return modeChanged;
    }
}