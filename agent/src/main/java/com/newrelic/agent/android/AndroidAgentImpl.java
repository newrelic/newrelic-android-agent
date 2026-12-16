/**
 * Copyright 2021-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android;

import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.StatFs;
import android.text.TextUtils;

import com.newrelic.agent.android.aei.ApplicationExitMonitor;
import com.newrelic.agent.android.analytics.AnalyticsAttribute;
import com.newrelic.agent.android.analytics.AnalyticsControllerImpl;
import com.newrelic.agent.android.analytics.AnalyticsEvent;
import com.newrelic.agent.android.analytics.EventManager;
import com.newrelic.agent.android.api.common.TransactionData;
import com.newrelic.agent.android.api.v1.ConnectionEvent;
import com.newrelic.agent.android.api.v1.ConnectionListener;
import com.newrelic.agent.android.api.v1.DeviceForm;
import com.newrelic.agent.android.api.v2.TraceMachineInterface;
import com.newrelic.agent.android.background.ApplicationStateEvent;
import com.newrelic.agent.android.background.ApplicationStateListener;
import com.newrelic.agent.android.background.ApplicationStateMonitor;
import com.newrelic.agent.android.distributedtracing.UserActionFacade;
import com.newrelic.agent.android.distributedtracing.UserActionType;
import com.newrelic.agent.android.harvest.AgentHealth;
import com.newrelic.agent.android.harvest.ApplicationInformation;
import com.newrelic.agent.android.harvest.ConnectInformation;
import com.newrelic.agent.android.harvest.DeviceInformation;
import com.newrelic.agent.android.harvest.EnvironmentInformation;
import com.newrelic.agent.android.harvest.Harvest;
import com.newrelic.agent.android.harvest.HarvestData;
import com.newrelic.agent.android.harvest.HarvestLifecycleAware;
import com.newrelic.agent.android.harvest.MachineMeasurements;
import com.newrelic.agent.android.instrumentation.MetricCategory;
import com.newrelic.agent.android.logging.AgentLog;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.logging.AndroidAgentLog;
import com.newrelic.agent.android.logging.ForwardingAgentLog;
import com.newrelic.agent.android.logging.LogLevel;
import com.newrelic.agent.android.logging.LogReporting;
import com.newrelic.agent.android.mobileview.MobileViewProducers;
import com.newrelic.agent.android.mobileview.MobileViewContext;
import com.newrelic.agent.android.logging.LogReportingConfiguration;
import com.newrelic.agent.android.measurement.MeasurementEngine;
import com.newrelic.agent.android.metric.Metric;
import com.newrelic.agent.android.metric.MetricNames;
import com.newrelic.agent.android.metric.MetricUnit;
import com.newrelic.agent.android.ndk.NativeReporting;
import com.newrelic.agent.android.hybrid.FileJSErrorStore;
import com.newrelic.agent.android.sessioncontext.FileSessionContextStore;
import com.newrelic.agent.android.sessioncontext.SessionContextManager;
import com.newrelic.agent.android.payload.FilePayloadStore;
import com.newrelic.agent.android.payload.PayloadController;
import com.newrelic.agent.android.sample.MachineMeasurementConsumer;
import com.newrelic.agent.android.sample.Sampler;
import com.newrelic.agent.android.sessionReplay.SessionReplay;
import com.newrelic.agent.android.sessionReplay.SessionReplayConfiguration;
import com.newrelic.agent.android.sessionReplay.SessionReplayMode;
import com.newrelic.agent.android.sessionReplay.SessionReplayModeManager;
import com.newrelic.agent.android.stats.StatsEngine;
import com.newrelic.agent.android.stores.FileCrashStore;
import com.newrelic.agent.android.stores.FileEventStore;
import com.newrelic.agent.android.stores.FileOfflineSessionReplayStore;
import com.newrelic.agent.android.stores.FileSessionReplayStore;
import com.newrelic.agent.android.stores.SharedPrefsAnalyticsAttributeStore;
import com.newrelic.agent.android.tracing.Sample;
import com.newrelic.agent.android.tracing.TraceMachine;
import com.newrelic.agent.android.util.ActivityLifecycleBackgroundListener;
import com.newrelic.agent.android.util.AndroidDecoder;
import com.newrelic.agent.android.util.AndroidEncoder;
import com.newrelic.agent.android.util.ApplicationFrameworkResolver;
import com.newrelic.agent.android.util.ComposeChecker;
import com.newrelic.agent.android.util.KmpChecker;
import com.newrelic.agent.android.util.Connectivity;
import com.newrelic.agent.android.util.Decoder;
import com.newrelic.agent.android.util.Encoder;
import com.newrelic.agent.android.util.OfflineStorage;
import com.newrelic.agent.android.util.PersistentUUID;
import com.newrelic.agent.android.util.ProcessUtils;
import com.newrelic.agent.android.util.Reachability;
import com.newrelic.agent.android.util.UiBackgroundListener;

import java.io.IOException;
import java.text.MessageFormat;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

public class AndroidAgentImpl implements
        AgentImpl,
        ConnectionListener,
        ApplicationStateListener,
        TraceMachineInterface,
        HarvestLifecycleAware {

    private static final AgentLog log = AgentLogManager.getAgentLog();

    // Must match NewRelicConfigTask.BUILD_ID_RESOURCE_NAME in the Gradle plugin
    // (plugins/gradle/src/main/groovy/com/newrelic/agent/android/NewRelicConfigTask.groovy).
    // Underscores, not periods - see newrelic_keep.xml for why.
    private static final String BUILD_ID_RESOURCE_NAME = "com_newrelic_android_buildId";

    // Stored for use by static API methods (recordReplay → log activation)
    private static Context savedContext;

    private final Context context;
    private SavedState savedState;

    private final Lock lock = new ReentrantLock();

    private final Encoder encoder = new AndroidEncoder();
    private final Decoder decoder = new AndroidDecoder();

    // Cached application and device information
    DeviceInformation deviceInformation;
    private ApplicationInformation applicationInformation;

    private final AgentConfiguration agentConfiguration;

    // Producers and consumers that are tightly coupled to Android implementations
    private MachineMeasurementConsumer machineMeasurementConsumer;
    private OfflineStorage offlineStorageInstance;
    public AndroidAgentImpl(final Context context, final AgentConfiguration agentConfiguration) throws AgentInitializationException {
        // We want an Application context, not an Activity context.
        this.context = appContext(context);
        this.agentConfiguration = agentConfiguration;

        // Work out the hybrid framework before anything reads it: device information, the analytics
        // system attributes, the saved connect information and supportability metric names all
        // capture it on first use.
        resolveApplicationFramework(this.context, this.agentConfiguration);

        resolveBuildId(this.context);

        this.savedState = new SavedState(this.context);
        this.offlineStorageInstance = new OfflineStorage(context);

        if (isDisabled()) {
            throw new AgentInitializationException("This version of the agent has been disabled");
        }

        // update with cached settings
        agentConfiguration.updateConfiguration(savedState.getHarvestConfiguration());

        initApplicationInformation();

        // Register ourselves with the TraceMachine
        TraceMachine.setTraceMachineInterface(this);

        FileCrashStore crashStore = new FileCrashStore(context, agentConfiguration);
        crashStore.migrateFromSharedPrefs(context, FileCrashStore.LEGACY_PREFS_NAME);
        context.deleteSharedPreferences(FileCrashStore.LEGACY_PREFS_NAME);
        agentConfiguration.setCrashStore(crashStore);

        agentConfiguration.setPayloadStore(new FilePayloadStore(context, agentConfiguration));
        context.deleteSharedPreferences("NRPayloadStore");

        agentConfiguration.setAnalyticsAttributeStore(new SharedPrefsAnalyticsAttributeStore(context));

        agentConfiguration.setEventStore(new FileEventStore(context, agentConfiguration));
        context.deleteSharedPreferences("NREventStore");

        context.deleteSharedPreferences("NRSessionReplayStore");

        agentConfiguration.setJsErrorStore(new FileJSErrorStore(context, agentConfiguration));
        context.deleteSharedPreferences("NRJSErrorStore");

        agentConfiguration.setSessionContextStore(new FileSessionContextStore(context, agentConfiguration));

        ApplicationStateMonitor.getInstance().addApplicationStateListener(this);
        // used to determine when app backgrounds
        final UiBackgroundListener backgroundListener;
        if (Agent.getMonoInstrumentationFlag().equals("YES")) {
            final boolean isHybridFramework =
                    agentConfiguration.getApplicationFramework() == ApplicationFramework.Xamarin
                            || agentConfiguration.getApplicationFramework() == ApplicationFramework.MAUI;
            backgroundListener = new ActivityLifecycleBackgroundListener(isHybridFramework);
            try {
                if (context.getApplicationContext() instanceof Application) {
                    Application application = (Application) context.getApplicationContext();
                    application.registerActivityLifecycleCallbacks((Application.ActivityLifecycleCallbacks) backgroundListener);
                    if (isHybridFramework) {
                        ApplicationStateMonitor.getInstance().activityStarted();
                    }
                }
            } catch (Exception e) {
                // ignore
            }
        } else {
            backgroundListener = new UiBackgroundListener();
        }

        context.registerComponentCallbacks(backgroundListener);

        startMobileViewProducers(context);

        setupSession();
    }

    /**
     * The automatic Mobile Views producers, started only while AutomaticMobileViews is enabled.
     */
    private static void startMobileViewProducers(final Context context) {
        try {
            if (FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews)
                    && context.getApplicationContext() instanceof Application) {
                MobileViewProducers.initialize((Application) context.getApplicationContext());
            }
        } catch (Exception e) {
            log.error("AndroidAgentImpl: unable to start the Mobile Views producers", e);
        }
    }

    /**
     * The build ID is generated at build time by NewRelicConfigTask and injected as a
     * generated Android string resource (not compiled Java source, so it doesn't bust
     * compile/R8 caching). Resolve it here, where a Context is available, and push it into
     * Agent (agent-core has no Android dependency and can't read resources itself). If the
     * resource isn't present (e.g. an older Gradle plugin version), leave Agent's build ID
     * unset so it falls back to its existing NewRelicConfig reflection path.
     */
    private static void resolveBuildId(final Context context) {
        try {
            Resources resources = context.getResources();
            int id = resources.getIdentifier(BUILD_ID_RESOURCE_NAME, "string", context.getPackageName());
            if (id != 0) {
                String buildId = resources.getString(id);
                if (buildId != null && !buildId.isEmpty()) {
                    Agent.setBuildId(buildId);
                }
            }
        } catch (Exception e) {
            log.debug("AndroidAgentImpl.resolveBuildId(): unable to resolve build ID resource: " + e);
        }
    }

    private static void startLogReporter(Context context, AgentConfiguration agentConfiguration) {
            if (!LogReporting.isRemoteLoggingEnabled()) {
                return;
            }
            LogReportingConfiguration logReportingConfiguration = agentConfiguration.getLogReportingConfiguration();
            LogReportingConfiguration.reseed();
             if (logReportingConfiguration.isSampled()) {
                try {
                    /*
                       LogReports are stored in the apps cache directory, rather than the persistent files directory. The o/s _may_
                       remove the oldest files when storage runs low, offloading some of the maintenance work from the reporter,
                       but potentially resulting in unreported log file deletions.

                      @see <a href="https://developer.android.com/reference/android/content/Context#getCacheDir()">getCacheDir()</a>
                     */
                    LogReporting.initialize(context.getCacheDir(), agentConfiguration);

                } catch (IOException e) {
                    AgentLogManager.getAgentLog().error("Log reporting failed to initialize: " + e);
                }

                if (logReportingConfiguration.getLogLevel().ordinal() >= LogLevel.DEBUG.ordinal()) {
                    AgentLogManager.setAgentLog(new ForwardingAgentLog(new AndroidAgentLog()));
                    log.warn("Agent log data will be forwarded with remote logs.");
                }
            }
    }

    protected void initialize() {
        // init this session's data
        setupSession();

        // Agent init now emits metrics and attributes,
        // so the analytics engine must be initialized first
        AnalyticsControllerImpl.initialize(agentConfiguration, this);

        Harvest.addHarvestListener(savedState);
        Harvest.initialize(agentConfiguration);
        Harvest.setHarvestConfiguration(savedState.getHarvestConfiguration());
        Harvest.setHarvestConnectInformation(savedState.getConnectInformation());
        Harvest.addHarvestListener(this);

        savedContext = context.getApplicationContext();

        // Capture the pre-existing uncaught exception handler (e.g. another crash SDK) before
        // PayloadController.initialize() below installs CrashReporter as the handler.
        StatsEngine.get().inc(MetricNames.SUPPORTABILITY_CRASH_UNCAUGHT_HANDLER
                .replace(MetricNames.TAG_NAME, getUnhandledExceptionHandlerName()));
        // Must run before initializeFeaturesWithCoordination(): that call starts Session Replay
        // recording, which needs SessionReplayReporter - created by PayloadController.initialize() -
        // already up, or it silently drops every captured chunk (NR-614098 follow-up).
        PayloadController.initialize(agentConfiguration);

        initializeFeaturesWithCoordination(context, agentConfiguration);
        Measurements.initialize();
        log.info(MessageFormat.format("New Relic Agent v{0}", Agent.getVersion()));
        log.verbose(MessageFormat.format("Application token: {0}", agentConfiguration.getApplicationToken()));

        machineMeasurementConsumer = new MachineMeasurementConsumer();
        Measurements.addMeasurementConsumer(machineMeasurementConsumer);

        SessionContextManager.initialize();

        // Set up the sampler
        Sampler.init(context);

        // Register a default-network callback so reachability checks avoid per-call Binder IPC.
        Reachability.init(context);

        if (isInstantApp()) {
            log.info("This appears to be an Instant App");
            final AnalyticsAttribute attribute = new AnalyticsAttribute(AnalyticsAttribute.INSTANT_APP_ATTRIBUTE, true);
            AnalyticsControllerImpl.getInstance().addAttributeUnchecked(attribute, false);
        }

        if (FeatureFlag.featureEnabled(FeatureFlag.NativeReporting)) {
            try {
                NativeReporting.initialize(context, agentConfiguration);
            } catch (NoClassDefFoundError e) {
                log.error("NativeReporting feature is enabled, but agent-ndk was not found (probably missing as a dependency).");
                log.error("Native reporting will not be enabled");
            }
        }

        //check if KMP is used for app
        if(KmpChecker.isKmpUsed()) {
            log.debug("KMP detected.");
            StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_MOBILE_ANDROID_HYBRID_PLATFORM_KMP);
        }

    }

    protected void setupSession() {
        //Don't preserve the previous session state!
        TraceMachine.clearActivityHistory();
        agentConfiguration.provideSessionId();
        runMobileViewsHook("session start", new Runnable() {
            @Override
            public void run() {
                MobileViewContext.getInstance().onSessionStarted();
            }
        });
        // Clear sampling override from previous session; will be re-evaluated during feature init
        agentConfiguration.getLogReportingConfiguration().setSamplingOverride(false);
    }

    protected void finalizeSession() {
        // no-op at present
    }

    @Override
    // Clear and re-save the savedState if it's out of date.
    // Returns true if an update was performed
    public boolean updateSavedConnectInformation() {
        final ConnectInformation savedConnectInformation = savedState.getConnectInformation();
        final ConnectInformation newConnectInformation = new ConnectInformation(getApplicationInformation(), getDeviceInformation());

        if (!(newConnectInformation.equals(savedConnectInformation) && savedState.hasConnectionToken(agentConfiguration.getApplicationToken()))) {
            // saved state changed.  clear and re-save.  Harvester will re-save harvestConfiguration

            // check versionCode for app update
            if (newConnectInformation.getApplicationInformation().isAppUpgrade(savedConnectInformation.getApplicationInformation())) {
                StatsEngine.get().inc(MetricNames.MOBILE_APP_UPGRADE);

                final AnalyticsAttribute attribute = new AnalyticsAttribute(AnalyticsAttribute.APP_UPGRADE_ATTRIBUTE,
                        savedConnectInformation.getApplicationInformation().getAppVersion());
                AnalyticsControllerImpl.getInstance().addAttributeUnchecked(attribute, false);
            }

            savedState.clear();
            savedState.saveConnectInformation(newConnectInformation);
            savedState.saveConnectionToken(agentConfiguration.getApplicationToken());

            return true;
        } else {
            return false;
        }
    }

    @Override
    public DeviceInformation getDeviceInformation() {
        if (deviceInformation == null) {
            DeviceInformation info = new DeviceInformation();

            info.setOsName("Android");
            info.setOsVersion(android.os.Build.VERSION.RELEASE);
            info.setOsBuild(android.os.Build.VERSION.INCREMENTAL);
            info.setModel(android.os.Build.MODEL);
            info.setAgentName("AndroidAgent");
            info.setAgentVersion(Agent.getVersion());
            info.setManufacturer(android.os.Build.MANUFACTURER);
            info.setDeviceId(getUUID());
            info.setArchitecture(System.getProperty("os.arch"));
            info.setRunTime(System.getProperty("java.vm.version"));
            info.setSize(deviceForm(context).name().toLowerCase(Locale.getDefault()));
            info.setApplicationFramework(agentConfiguration.getApplicationFramework());
            info.setApplicationFrameworkVersion(agentConfiguration.getApplicationFrameworkVersion());

            deviceInformation = info;
        }

        return deviceInformation;
    }

    @Override
    @SuppressWarnings("deprecation")
    public EnvironmentInformation getEnvironmentInformation() {
        final EnvironmentInformation envInfo = new EnvironmentInformation();
        final ActivityManager activityManager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);

        final long free[] = new long[2];
        try {
            final StatFs rootStatFs = new StatFs(Environment.getRootDirectory().getAbsolutePath());
            final StatFs externalStatFs = new StatFs(Environment.getExternalStorageDirectory().getAbsolutePath());

            free[0] = rootStatFs.getAvailableBlocksLong() * rootStatFs.getBlockSizeLong();
            free[1] = externalStatFs.getAvailableBlocksLong() * rootStatFs.getBlockSizeLong();
        } catch (Exception e) {
            AgentHealth.noticeException(e);
        } finally {
            // JSON serializer always expects some value for diskAvailable. Ensure they aren't negative.
            if (free[0] < 0)
                free[0] = 0;
            if (free[1] < 0)
                free[1] = 0;

            envInfo.setDiskAvailable(free);
        }

        // Safely sample memory usage, handling potential null returns
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        final Future<Sample> future = executor.submit(new Callable<Sample>() {
            @Override
            public Sample call() throws Exception {
                return Sampler.sampleMemory(activityManager);
            }
        });

        try {
            Sample memorySample = future.get(100, TimeUnit.MILLISECONDS);
            if (memorySample != null && memorySample.getSampleValue() != null) {
                envInfo.setMemoryUsage(memorySample.getSampleValue().asLong());
            } else {
                envInfo.setMemoryUsage(0L);
            }
        } catch (TimeoutException e) {
            log.warn("Timed out while sampling memory, returning 0.");
            future.cancel(true);
            envInfo.setMemoryUsage(0L);
        } catch (Exception e) {
            log.error("Exception while sampling memory", e);
            AgentHealth.noticeException(e);
            envInfo.setMemoryUsage(0L);
        } finally {
            executor.shutdownNow();
        }

        envInfo.setOrientation(context.getResources().getConfiguration().orientation);
        envInfo.setNetworkStatus(getNetworkCarrier());
        envInfo.setNetworkWanType(getNetworkWanType());

        return envInfo;
    }

    public void initApplicationInformation() throws AgentInitializationException {
        if (applicationInformation != null) {
            log.debug("attempted to reinitialize ApplicationInformation.");
            return;
        }

        final String packageName = context.getPackageName();
        final PackageManager packageManager = context.getPackageManager();

        PackageInfo packageInfo;
        try {
            packageInfo = packageManager.getPackageInfo(packageName, 0);
        } catch (PackageManager.NameNotFoundException e) {
            throw new AgentInitializationException("Could not determine package version: " + e.getMessage());
        }

        String appVersion = agentConfiguration.getCustomApplicationVersion();
        if (TextUtils.isEmpty(appVersion)) {
            if (packageInfo != null && packageInfo.versionName != null && !packageInfo.versionName.isEmpty()) {
                appVersion = packageInfo.versionName;
            } else {
                throw new AgentInitializationException("Your app doesn't appear to have a version defined. Ensure you have defined 'versionName' in your manifest.");
            }

        }
        log.debug("Using application version " + appVersion);

        String appName;
        try {
            final ApplicationInfo info = packageManager.getApplicationInfo(packageName, 0);
            appName = packageManager.getApplicationLabel(info).toString();
        } catch (PackageManager.NameNotFoundException | SecurityException e) {
            log.warn(e.toString());
            appName = packageName;
        }
        log.debug("Using application name " + appName);

        String build = agentConfiguration.getCustomBuildIdentifier();
        if (TextUtils.isEmpty(build)) {
            if (packageInfo != null) {
                // set the versionCode as the build by default
                build = getVersionCode(packageInfo) + "";
            } else {
                build = "";
                log.warn("Your app doesn't appear to have a version code defined. Ensure you have defined 'versionCode' in your manifest.");
            }
        }
        log.debug("Using build " + build);

        applicationInformation = new ApplicationInformation(appName, appVersion, packageName, build);
        applicationInformation.setVersionCode((int)getVersionCode(packageInfo));
    }

    /**
     * Gets the version code from a PackageInfo object, handling API differences.
     *
     * @param packageInfo The PackageInfo object containing version information
     * @return The version code as a long value, or 0 if packageInfo is null
     */
    private long getVersionCode(PackageInfo packageInfo) {
        if (packageInfo == null) {
            return 0;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // For API 28 (Android 9.0) and above
            return packageInfo.getLongVersionCode();
        } else {
            // For older Android versions
            @SuppressWarnings("deprecation")
            long versionCode = packageInfo.versionCode;
            return versionCode;
        }
    }

    @Override
    public ApplicationInformation getApplicationInformation() {
        return applicationInformation;
    }

    @Override
    public long getSessionDurationMillis() {
        return Harvest.getMillisSinceStart();
    }

    private static DeviceForm deviceForm(final Context context) {
        final int deviceSize = context.getResources().getConfiguration().screenLayout & android.content.res.Configuration.SCREENLAYOUT_SIZE_MASK;
        switch (deviceSize) {
            case android.content.res.Configuration.SCREENLAYOUT_SIZE_SMALL: {
                return DeviceForm.SMALL;
            }
            case android.content.res.Configuration.SCREENLAYOUT_SIZE_NORMAL: {
                return DeviceForm.NORMAL;
            }
            case android.content.res.Configuration.SCREENLAYOUT_SIZE_LARGE: {
                return DeviceForm.LARGE;
            }
            default: {
                //
                // Android 2.2 doesn't have the XLARGE constant.
                //
                if (deviceSize > android.content.res.Configuration.SCREENLAYOUT_SIZE_LARGE) {
                    return DeviceForm.XLARGE;
                } else {
                    return DeviceForm.UNKNOWN;
                }
            }
        }
    }

    private static Context appContext(final Context context) {
        if (!(context instanceof Application)) {
            return context.getApplicationContext();
        } else {
            return context;
        }
    }

    // never called
    @Deprecated
    @Override
    public void addTransactionData(TransactionData transactionData) {
    }

    // never called
    @Deprecated
    @Override
    public void mergeTransactionData(List<TransactionData> transactionDataList) {
    }

    // never called
    @Deprecated
    @Override
    public List<TransactionData> getAndClearTransactionData() {
        return null;
    }

    @Override
    public String getCrossProcessId() {
        lock.lock();
        try {
            return savedState.getCrossProcessId();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int getCurrentProcessId() {
        return Process.myPid();
    }

    @Override
    public int getStackTraceLimit() {
        lock.lock();
        try {
            return savedState.getStackTraceLimit();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int getResponseBodyLimit() {
        lock.lock();
        try {
            return savedState.getHarvestConfiguration().getResponse_body_limit();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void start() {
        if (!isDisabled()) {
            initialize();
            Harvest.start();

            if (FeatureFlag.featureEnabled(FeatureFlag.NativeReporting)) {
                try {
                    if (NativeReporting.isInitialized()) {
                        NativeReporting.getInstance().start();
                    }
                } catch (NoClassDefFoundError e) {
                    log.error("Native reporting is not enabled");
                }
            }

            // assume a user action caused the agent to start or return to foreground
            UserActionFacade.getInstance().recordUserAction(UserActionType.AppLaunch);

            //check if Compose is used for app or not
            if(ComposeChecker.isComposeUsed(context)) {
                StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_MOBILE_ANDROID_JETPACK_COMPOSE);
            }

        } else {
            stop(false);
        }
    }

    @Override
    public void stop() {
        stop(true);
    }

    void stop(boolean finalSendData) {


        // assume some user action caused the agent to go to background
         UserActionFacade.getInstance().recordUserAction(UserActionType.AppBackground);


        // clean up session data
        finalizeSession();

        Sampler.shutdown();
        TraceMachine.haltTracing();

        final AnalyticsControllerImpl analyticsController = AnalyticsControllerImpl.getInstance();
        final EventManager eventManager = analyticsController.getEventManager();

        if (!NewRelic.isShutdown) {
            // Emit a supportability metric that records the number of events recorded versus ejected
            // during this session
            int eventsRecorded = eventManager.getEventsRecorded();
            int eventsEjected = eventManager.getEventsEjected();

            Measurements.addCustomMetric(MetricNames.SUPPORTABILITY_EVENT_RECORDED, MetricCategory.NONE.name(),
                    eventsRecorded, eventsEjected, eventsEjected, MetricUnit.OPERATIONS, MetricUnit.OPERATIONS);
        }

        if (finalSendData) {
            if (isUIThread()) {
                StatsEngine.get().inc(MetricNames.SUPPORTABILITY_HARVEST_ON_MAIN_THREAD);
            }

            try {
                //clear all existing data during shutdown process
                if (NewRelic.isStarted() && NewRelic.isShutdown) {
                    clearExistingData();

                    //make sure to add shutdown supportability metrics
                    HarvestData harvestData = Harvest.getInstance().getHarvestData();
                    if (harvestData != null && harvestData.getMetrics() != null) {
                        MachineMeasurements metrics = Harvest.getInstance().getHarvestData().getMetrics();
                        for (ConcurrentHashMap.Entry<String, Metric> entry : StatsEngine.notice().getStatsMap().entrySet()) {
                            metrics.addMetric(entry.getValue());
                        }
                    }
                }
            } catch (Exception ex) {
                log.error("There is an error during shutdown process: " + ex.getLocalizedMessage());
            }

            Harvest.harvestNow(true, true);

            HarvestData harvestData = Harvest.getInstance().getHarvestData();
            log.debug("EventManager: recorded[" + eventManager.getEventsRecorded() + "] ejected[" + eventManager.getEventsEjected() + "]");
            if (harvestData != null && harvestData.isValid()) {
                Collection<AnalyticsEvent> events = harvestData.getAnalyticsEvents();
                if (!events.isEmpty()) {
                    log.warn("Agent stopped with " + events.size() + " events dropped from failed harvest.");
                }
                if (0 < eventManager.size()) {
                    log.warn("Agent stopped with " + eventManager.size() + " events left in event pool.");
                }
            }
        }

        if (FeatureFlag.featureEnabled(FeatureFlag.NativeReporting)) {
            try {
                NativeReporting.shutdown();
            } catch (NoClassDefFoundError e) {
                // ignored
            }
        }

        AnalyticsControllerImpl.shutdown();
        TraceMachine.clearActivityHistory();
        Harvest.shutdown();
        Measurements.shutdown();
        PayloadController.shutdown();
        if (agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled()) {
            SessionReplay.deInitialize();
        }

        if (LogReporting.isRemoteLoggingEnabled()) {
            LogReporting.shutdown();
        }
    }

    @Override
    public void disable() {
        log.warn("PERMANENTLY DISABLING AGENT v" + Agent.getVersion());
        try {
            savedState.saveDisabledVersion(Agent.getVersion());
        } finally {
            try {
                stop(false);
            } finally {
                Agent.setImpl(NullAgentImpl.instance);
            }
        }
    }

    public boolean isDisabled() {
        return Agent.getVersion().equals(savedState.getDisabledVersion());
    }

    public String getNetworkCarrier() {
        return Connectivity.carrierNameFromContext(context);
    }

    public String getNetworkWanType() {
        return Connectivity.wanType(context);
    }

    /**
     * Fails open even when the Kotlin runtime backing {@link ApplicationFrameworkResolver} cannot be
     * linked: undetected platform is a reporting gap, a failed start is no telemetry at all. A
     * failure reports the default platform, Native, unless a hybrid SDK already chose one.
     */
    private static void resolveApplicationFramework(final Context context, final AgentConfiguration agentConfiguration) {
        try {
            ApplicationFrameworkResolver.resolve(context, agentConfiguration);
        } catch (Throwable t) {
            log.error("Unable to resolve the application framework, reporting Native: " + t);
            if (!agentConfiguration.isApplicationFrameworkExplicit()) {
                agentConfiguration.applyDetectedApplicationFramework(ApplicationFramework.Native);
            }
        }
    }

    /**
     * Fails open even when the Kotlin runtime backing {@link ProcessUtils} cannot be linked:
     * a misfiring guard means no telemetry at all.
     */
    private static boolean isMainProcess(final Context context) {
        try {
            return ProcessUtils.isMainProcess(context);
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * Initialize & start the New Relic agent.
     * Does nothing when called from a secondary process; Agent.impl is left unchanged.
     *
     * @param context
     * @param agentConfiguration
     */
    public static void init(final Context context, final AgentConfiguration agentConfiguration) {
        if (!isMainProcess(context)) {
            log.info("NewRelic agent not started: not the main process.");
            return;
        }

        try {
            Agent.setImpl(new AndroidAgentImpl(context, agentConfiguration));
            Agent.start();
        } catch (AgentInitializationException e) {
            log.error("Failed to initialize the agent: " + e);
        }
    }

    /**
     * Starts or transitions session replay to FULL recording mode via API.
     * This is the internal implementation called from NewRelic.recordReplay().
     *
     * Behavior:
     * - If SessionReplay not enabled in configuration: returns false
     * - If SessionReplay not initialized but enabled: initializes in FULL mode
     * - If SessionReplay initialized in ERROR mode: transitions to FULL mode
     * - If already in FULL mode: idempotent, returns true
     * - Sets hasReplay attribute on success
     * - Returns true if now recording in FULL mode, false if disabled in config
     *
     * @return true if recording started/transitioned to FULL, false if disabled
     */
    protected static boolean recordReplay() {
        if (!AgentConfiguration.getInstance().getSessionReplayConfiguration().isSessionReplayEnabled()) {
            return false;
        }
        // Check current mode - single call instead of two
        SessionReplayMode currentMode = SessionReplay.getCurrentMode();

        if (currentMode == null || currentMode == SessionReplayMode.OFF) {
            // SessionReplay not yet initialized - initialize in FULL mode
            log.debug("recordReplay: Initializing SessionReplay in FULL mode");
            try {
                SessionReplayModeManager.getInstance().transitionTo(SessionReplayMode.FULL, "APIRecordReplay");
                SessionReplay.initSessionReplay(SessionReplayMode.FULL);
                AnalyticsControllerImpl.getInstance().setAttribute(AnalyticsAttribute.SESSION_REPLAY_ENABLED, true);
                activateLoggingForSessionReplay();
                log.info("recordReplay: SessionReplay initialized in FULL mode");
                return true;
            } catch (Exception e) {
                log.error("recordReplay: Failed to initialize SessionReplay: " + e.getMessage(), e);
                return false;
            }
        }

        // Handle based on current mode
        switch (currentMode) {
            case FULL:
                // Already in FULL mode, idempotent success
                log.debug("recordReplay: Already recording in FULL mode");
                activateLoggingForSessionReplay();
                return true;

            case ERROR:
                // Transition from ERROR to FULL
                boolean modeChanged = SessionReplay.switchModeOnError();
                if (modeChanged) {
                    AnalyticsControllerImpl.getInstance().setAttribute(AnalyticsAttribute.SESSION_REPLAY_ENABLED, true);
                    activateLoggingForSessionReplay();
                    log.info("recordReplay: Transitioned from ERROR to FULL mode");
                    return true;
                } else {
                    log.warn("recordReplay: Failed to transition from ERROR to FULL mode");
                    return false;
                }
            default:
                return false;
        }
    }

    protected static boolean pauseReplay() {
        if (!AgentConfiguration.getInstance().getSessionReplayConfiguration().isSessionReplayEnabled()) {
            return false;
        }
        // If SessionReplay is already recording (ERROR or FULL mode)
        if (SessionReplay.isReplayRecording()) {
                SessionReplay.pauseReplay();
                return true;
        }
        return false;

    }


    /**
     * Coordinates initialization of Session Replay and Remote Logging.
     * SR sampling is evaluated first; if SR is active and logging is globally enabled,
     * the logging sampling override is set so logs are captured even if not independently sampled.
     */
    private static void initializeFeaturesWithCoordination(Context context, AgentConfiguration agentConfiguration) {
        // 1. Determine SR sampling first
        SessionReplayConfiguration srConfig = agentConfiguration.getSessionReplayConfiguration();
        SessionReplayConfiguration.reseed();
        SessionReplayMode srMode = srConfig.isEnabled() ? determineRecordingMode(srConfig) : SessionReplayMode.OFF;

        // 2. Apply SR-to-Log override if SR is active and logging is globally enabled
        if (agentConfiguration.getLogReportingConfiguration().getLoggingEnabled()) {
            applyLoggingOverrideIfNeeded(srMode, agentConfiguration);
            // 3. Start logging (respects override via isSampled())
            startLogReporter(context, agentConfiguration);
        }

        // 4. Start SR with pre-computed mode (skip reseed)
        startSessionReplayRecorderWithMode(context, agentConfiguration, srConfig, srMode);
    }

    /**
     * Sets the logging sampling override when SR is active and logging is globally enabled.
     */
    private static void applyLoggingOverrideIfNeeded(SessionReplayMode srMode, AgentConfiguration agentConfiguration) {
        if (srMode == SessionReplayMode.FULL) {
            LogReportingConfiguration logConfig = agentConfiguration.getLogReportingConfiguration();
            if (logConfig.getLogLevel() != LogLevel.NONE) {
                logConfig.setSamplingOverride(true);
                StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_LOG_SAMPLING_OVERRIDE);
                log.debug("Sampling coordination: SR FULL mode active, overriding log sampling");
            }
        }
    }

    /**
     * Re-evaluates the logging sampling override after SR has been reseeded (e.g., on harvest connect).
     * Sets override if SR is now FULL; clears it if SR is no longer FULL.
     */
    private static void reconcileLoggingOverride(SessionReplayMode srMode, AgentConfiguration agentConfiguration) {
        LogReportingConfiguration logConfig = agentConfiguration.getLogReportingConfiguration();
        if (srMode == SessionReplayMode.FULL) {
            applyLoggingOverrideIfNeeded(srMode, agentConfiguration);
        } else if (logConfig.isSamplingOverridden()) {
            logConfig.setSamplingOverride(false);
            log.debug("Sampling coordination: SR no longer FULL after reseed, clearing log sampling override");
        }
    }

    /**
     * Activates logging when SR transitions to FULL mode (via API or error detection).
     * Called from recordReplay() and SessionReplay.onError() (ERROR→FULL transition).
     */
    public static void activateLoggingForSessionReplay() {
        LogReportingConfiguration logConfig = AgentConfiguration.getInstance().getLogReportingConfiguration();
        if (logConfig.getLoggingEnabled()
                && logConfig.getLogLevel() != LogLevel.NONE) {
            if (!logConfig.isSamplingOverridden()) {
                logConfig.setSamplingOverride(true);
                StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_LOG_SAMPLING_OVERRIDE);
                log.debug("Sampling coordination: SR API activated, overriding log sampling");
            }
            if (!LogReporting.isInitialized() && savedContext != null) {
                startLogReporter(savedContext, AgentConfiguration.getInstance());
            }
        }
    }

    private static void startSessionReplayRecorder(Context context, AgentConfiguration agentConfiguration) {
        SessionReplayConfiguration.reseed();
        SessionReplayConfiguration sessionReplayConfiguration = agentConfiguration.getSessionReplayConfiguration();
        SessionReplayMode mode = sessionReplayConfiguration.isEnabled()
                ? determineRecordingMode(sessionReplayConfiguration) : SessionReplayMode.OFF;
        startSessionReplayRecorderWithMode(context, agentConfiguration, sessionReplayConfiguration, mode);
    }

    private static void startSessionReplayRecorderWithMode(Context context, AgentConfiguration agentConfiguration,
                                                           SessionReplayConfiguration sessionReplayConfiguration,
                                                           SessionReplayMode mode) {
        if (ApplicationStateMonitor.isAppInBackground()) {
            // NR-614098: a session that begins (or is re-evaluated, e.g. on harvest-connect or
            // session restart) while the app is backgrounded can never capture a frame - there's
            // no resumed Activity, no attached window. Don't set hasReplay or start the recorder.
            log.debug("Skipping Session Replay bootstrap: application is in the background.");
            AnalyticsControllerImpl.getInstance().removeAttribute(AnalyticsAttribute.SESSION_REPLAY_ENABLED);
            return;
        }

        if(sessionReplayConfiguration.isEnabled()) {
            agentConfiguration.setSessionReplayStore(new FileSessionReplayStore(context));
            // Relocated out of the constructor: an unconditional allocation keeps
            // FileOfflineSessionReplayStore reachable, which anchors OfflineSessionReplayStore
            // and OfflineSessionReplayPayload in the sessionReplay package (NR-587343).
            // Only SessionReplayReporter reads this store, and that is itself gated now.
            agentConfiguration.setOfflineSessionReplayStore(new FileOfflineSessionReplayStore(context));

            sessionReplayConfiguration.processCustomMaskingRules();
            AnalyticsControllerImpl.getInstance().setAttribute(AnalyticsAttribute.SESSION_REPLAY_ENABLED, true);
            Handler uiHandler = new Handler(Looper.getMainLooper());
            SessionReplay.initialize(((Application) context.getApplicationContext()), uiHandler, agentConfiguration, mode);

            if(mode != SessionReplayMode.OFF) {
                // PayloadController.initialize() (called earlier in AndroidAgentImpl.initialize(),
                // before this boot-time call) only creates SessionReplayReporter if SR was already
                // enabled in whatever config existed at that moment. SR's own enablement is
                // re-checked here on every harvest-connect too, so if SR turns on only after that
                // point (e.g. a fresh install with no cached config yet), lazily create the
                // reporter now - otherwise recording starts with nothing to report to.
                PayloadController.ensureSessionReplayReporterInitialized(agentConfiguration);
                SessionReplay.initSessionReplay(mode);
            }
        } else {
            AnalyticsControllerImpl.getInstance().removeAttribute(AnalyticsAttribute.SESSION_REPLAY_ENABLED);
        }
    }

    /**
     * Determines the appropriate SessionReplay recording mode based on the sampling configuration.
     *
     * Logic:
     * - If isSampled() is true: use FULL mode (continuous recording and sending)
     * - Else if isErrorSampled() is true: use ERROR mode (buffering only, send on error)
     * - Otherwise: use OFF mode (no recording)
     *
     * @param config The SessionReplayConfiguration with sampling rates
     * @return The determined SessionReplayMode
     */
    private static SessionReplayMode determineRecordingMode(SessionReplayConfiguration config) {
        if (config.isSampled()) {
            return SessionReplayMode.FULL;
        } else if (config.isErrorSampled()) {
            return SessionReplayMode.ERROR;
        } else {
            return SessionReplayMode.OFF;
        }
    }

    /*
     * (non-Javadoc)
     * @see com.newrelic.agent.android.api.v1.ConnectionListener#connected(com.newrelic.agent.android.api.v1.ConnectionEvent)
     */
    // never called
    @Deprecated
    @Override
    public void connected(ConnectionEvent e) {
        log.error("AndroidAgentImpl: connected ");
    }

    /*
     * (non-Javadoc)
     * @see com.newrelic.agent.android.api.v1.ConnectionListener#disconnected(com.newrelic.agent.android.api.v1.ConnectionEvent)
     */
    // never called
    @Deprecated
    @Override
    public void disconnected(ConnectionEvent e) {
        savedState.clear();
    }


    // Goal 5: with both Mobile Views flags off, nothing here calls into the view subsystem.
    private static boolean mobileViewsEnabled() {
        return FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews)
                || FeatureFlag.featureEnabled(FeatureFlag.ManualMobileViews);
    }

    // Runs a view subsystem hook only when a Mobile Views flag is on, and never lets it throw:
    // these sit on the paths that stop the agent, send the session's data and start sessions, which
    // a view tracking bug must not be able to break.
    private static void runMobileViewsHook(String name, Runnable hook) {
        if (!mobileViewsEnabled()) {
            return;
        }
        try {
            hook.run();
        } catch (Exception e) {
            log.error("AndroidAgentImpl: Mobile Views " + name + " hook failed", e);
        }
    }

    @Override
    public void applicationForegrounded(ApplicationStateEvent e) {
        log.info("AndroidAgentImpl: application foregrounded");

        // BackgroundReporting
        if (FeatureFlag.featureEnabled(FeatureFlag.BackgroundReporting)) {
            if(NewRelic.isStarted()) {
                stop();
            }
        }
        if (!NewRelic.isShutdown) {
            start();
            AnalyticsControllerImpl.getInstance().removeAttribute(AnalyticsAttribute.BACKGROUND_ATTRIBUTE_NAME);

            runMobileViewsHook("foreground", new Runnable() {
                @Override
                public void run() {
                    MobileViewContext.getInstance().onAppForegrounded();
                }
            });
        }
    }

    @Override
    public void applicationBackgrounded(ApplicationStateEvent e) {
        log.info("AndroidAgentImpl: application backgrounded");

        // End the visits in progress first: stop() finalizes the session and sends what is queued,
        // so a visit closed after it would miss this session's last harvest.
        runMobileViewsHook("background", new Runnable() {
            @Override
            public void run() {
                MobileViewContext.getInstance().onAppBackgrounded();
            }
        });

            stop();
        // BackgroundReporting
        if (FeatureFlag.featureEnabled(FeatureFlag.BackgroundReporting)) {
            start();
            if (agentConfiguration.getLogReportingConfiguration().getLoggingEnabled()) {
                startLogReporter(context, agentConfiguration);
            }
            AnalyticsControllerImpl.getInstance().addAttributeUnchecked(new AnalyticsAttribute(AnalyticsAttribute.BACKGROUND_ATTRIBUTE_NAME,true), false);
        }
    }

    @Override
    public void setLocation(String countryCode, String adminRegion) {
        if (countryCode == null || adminRegion == null) {
            throw new IllegalArgumentException("Country code and administrative region are required.");
        }
    }


    /**
     * Android specific interface to set Location. Uses Geocoder to resolve
     * a Location to a country and region code.
     *
     * @param location An android.location.Location
     * @deprecated This method is deprecated due to reliance on Geocoder which may fail or be unavailable.
     *             Use {@link #setLocation(String, String)} instead to directly provide country code and
     *             administrative region. This allows for more reliable location tracking without
     *             dependency on the Geocoder service.
     */
    @Deprecated
    public void setLocation(Location location) {
        if (location == null) {
            throw new IllegalArgumentException("Location must not be null.");
        }

        final Geocoder coder = new Geocoder(context);
        List<Address> addresses = null;
        try {
            addresses = coder.getFromLocation(location.getLatitude(), location.getLongitude(), 1);
        } catch (IOException e) {
            log.error("Unable to geocode location: " + e);
        }

        if (addresses == null || addresses.isEmpty()) {
            // No addresses returned.
            return;
        }

        final Address address = addresses.get(0);
        if (address == null) {
            // Address list entry is null.
            return;
        }

        final String countryCode = address.getCountryCode();
        final String adminArea = address.getAdminArea();

        if (countryCode != null && adminArea != null) {
            setLocation(countryCode, adminArea);
        }
    }

    /**
     * Used to sort transactions in descending order by timestamp.
     */
    private static final Comparator<TransactionData> cmp = (lhs, rhs) -> {
        if (lhs.getTimestamp() > rhs.getTimestamp()) {
            return -1;
        } else if (lhs.getTimestamp() < rhs.getTimestamp()) {
            return 1;
        } else {
            return 0;
        }
    };

    /**
     * Get a UUID for the current device.
     *
     * @return A random UUID. This UUID is generated once and then stored in SharedPreferences.
     * This will be overridden by any value injected into the agent configuration.
     */
    String getUUID() {
        String uuid = savedState.getConnectInformation().getDeviceInformation().getDeviceId();

        if (TextUtils.isEmpty(uuid)) {
            PersistentUUID persistentUUID = new PersistentUUID(context);
            uuid = persistentUUID.getPersistentUUID();
            savedState.saveDeviceId(uuid);
            StatsEngine.get().inc(MetricNames.METRIC_UUID_CREATED);
        }

        // override the the UUID with any non-null present in configuration
        String configuredUUID = agentConfiguration.getDeviceID();
        if (configuredUUID != null) {
            uuid = configuredUUID;
            StatsEngine.get().inc(MetricNames.METRIC_UUID_OVERRIDDEN);
        }

        return uuid;
    }

    private String getUnhandledExceptionHandlerName() {
        try {
            return Thread.getDefaultUncaughtExceptionHandler().getClass().getName();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private void clearExistingData() {
        try {
            //clear harvestData
            if (Harvest.getInstance() != null && Harvest.getInstance().getHarvestData() != null) {
                HarvestData harvestData = Harvest.getInstance().getHarvestData();
                harvestData.reset();
            }

            //clear activity traces
            TraceMachine.clearActivityHistory();

            // NOTE: do NOT empty the EventManager here. Its buffered events must be included
            // in the final shutdown harvest; harvestNow(true, true) flushes them via
            // setTransmitRequired() -> onHarvest() -> getQueuedEventsSnapshot(). Emptying the
            // buffer here drops those events so only session attributes get sent.

            //clear measurementEngine
            MeasurementEngine measurementEngine = new MeasurementEngine();
            measurementEngine.clear();
        } catch (Exception ex) {
            log.error("There is an error while clean data during shutdown process: " + ex.getLocalizedMessage());
        }
    }

    public Encoder getEncoder() {
        return encoder;
    }

    public Decoder getDecoder() {
        return decoder;
    }

    // TraceMachineInterface methods
    @Override
    public long getCurrentThreadId() {
        return Thread.currentThread().getId();
    }

    @Override
    public boolean isUIThread() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    @Override
    public String getCurrentThreadName() {
        return Thread.currentThread().getName();
    }

    protected SavedState getSavedState() {
        return savedState;
    }

    protected void setSavedState(SavedState savedState) {
        this.savedState = savedState;
    }

    public boolean hasReachableNetworkConnection(String reachableHost) {
        return Reachability.hasReachableNetworkConnection(context, reachableHost);
    }

    @Override
    public boolean isInstantApp() {
        return InstantApps.isInstantApp(context);
    }

    @Override
    public void persistHarvestDataToDisk(String data) {
        offlineStorageInstance.persistHarvestDataToDisk(data);
    }

    @Override
    public Map<String, String> getAllOfflineData() {
        return offlineStorageInstance.getAllOfflineData();
    }

    /**
     * Called after connection has been made or configuration has been pulled from cache.
     */
    @Override
    public void onHarvestConnected() {
        // Feature enabled and RT >= SDK 30?
        if (FeatureFlag.featureEnabled(FeatureFlag.ApplicationExitReporting)) {
            // must be called after application information was gathered and AnalyticsController has been initialized
            if (agentConfiguration.getApplicationExitConfiguration().isEnabled()) {
                new ApplicationExitMonitor(context).harvestApplicationExitInfo();
            } else {
                // removing the session Map as the feature is disabled
                new ApplicationExitMonitor(context).resetSessionMap();
                log.debug("ApplicationExitReporting feature is enabled locally, but disabled in remote configuration.");
            }
        }

        if (agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled()) {
            startSessionReplayRecorder(context, agentConfiguration);

            // Recover orphaned SR buffers from a prior abnormal termination. Runs here (not at SR
            // init) so the reporter is initialized and the prior session's AEI exit reasons have
            // already been recorded into the manifests above.
            SessionReplay.recoverOrphans();

            // Re-coordinate logging override after SR reseed — mode may have changed
            SessionReplayMode currentSrMode = SessionReplay.getCurrentMode();
            reconcileLoggingOverride(currentSrMode, agentConfiguration);
        }

        if (FeatureFlag.featureEnabled(FeatureFlag.LogReporting)) {
            if (LogReporting.isRemoteLoggingEnabled() && !LogReporting.isInitialized()) {
                startLogReporter(context, agentConfiguration);
                StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_LOG_SAMPLED + agentConfiguration.getLogReportingConfiguration().isSampled());
            }
        }

        agentConfiguration.updateConfiguration(savedState.getHarvestConfiguration());
    }

    @Override
    public void onHarvestConfigurationChanged() {
        agentConfiguration.updateConfiguration(savedState.getHarvestConfiguration());
    }

    @Override
    public void onSessionRestarted() {
        runMobileViewsHook("session restart", new Runnable() {
            @Override
            public void run() {
                MobileViewContext.getInstance().onSessionStarted();
            }
        });

        // Shut down previous session's reporters before re-evaluating sampling
        if (agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled()) {
            SessionReplay.deInitialize();
        }

        if (LogReporting.isRemoteLoggingEnabled()) {
            LogReporting.shutdown();
        }

        // Clear sampling override from previous session so it can be re-evaluated
        agentConfiguration.getLogReportingConfiguration().setSamplingOverride(false);

        // Re-evaluate sampling decisions for Session Replay and Log Reporting
        if (savedContext != null) {
            initializeFeaturesWithCoordination(savedContext, agentConfiguration);
        }
    }
}
