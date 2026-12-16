/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android;


import android.content.Context;
import android.text.TextUtils;

import com.newrelic.agent.android.agentdata.AgentDataController;
import com.newrelic.agent.android.analytics.AnalyticsAttribute;
import com.newrelic.agent.android.analytics.AnalyticsControllerImpl;
import com.newrelic.agent.android.analytics.EventListener;
import com.newrelic.agent.android.analytics.EventManager;
import com.newrelic.agent.android.analytics.EventManagerImpl;
import com.newrelic.agent.android.api.common.TransactionData;
import com.newrelic.agent.android.distributedtracing.DistributedTracing;
import com.newrelic.agent.android.distributedtracing.TraceContext;
import com.newrelic.agent.android.distributedtracing.TraceListener;
import com.newrelic.agent.android.harvest.Harvest;
import com.newrelic.agent.android.hybrid.JSErrorDataController;
import com.newrelic.agent.android.harvest.HarvestTimer;
import com.newrelic.agent.android.logging.AgentLog;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.logging.AndroidAgentLog;
import com.newrelic.agent.android.logging.LogLevel;
import com.newrelic.agent.android.logging.LogReporting;
import com.newrelic.agent.android.logging.NullAgentLog;
import com.newrelic.agent.android.measurement.HttpTransactionMeasurement;
import com.newrelic.agent.android.metric.MetricNames;
import com.newrelic.agent.android.metric.MetricUnit;
import com.newrelic.agent.android.mobileview.MobileViewContext;
import com.newrelic.agent.android.mobileview.MobileViewTiming;
import com.newrelic.agent.android.mobileview.UiFramework;
import com.newrelic.agent.android.mobileview.ViewAppearance;
import com.newrelic.agent.android.rum.AppApplicationLifeCycle;
import com.newrelic.agent.android.sessionReplay.SessionReplay;
import com.newrelic.agent.android.sessionReplay.CompositeEventListener;
import com.newrelic.agent.android.sessionReplay.TextMaskingStrategy;
import com.newrelic.agent.android.stats.StatsEngine;
import com.newrelic.agent.android.tracing.TraceMachine;
import com.newrelic.agent.android.tracing.TracingInactiveException;
import com.newrelic.agent.android.util.Constants;
import com.newrelic.agent.android.util.NetworkFailure;
import com.newrelic.agent.android.util.OfflineStorage;

import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLConnection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;


/**
 * To bootstrap the New Relic Android agent, add the following line to the onCreate callback of your
 * {@code Application} subclass:
 * <code>
 * NewRelic.withApplicationToken("{your mobile app token}").start(this);
 * </code>
 * Starting the agent there means it is running before any {@code Activity} exists, whichever
 * {@code Activity} the app is launched into. Calling it from an {@code Activity}'s onCreate callback is still
 * supported. The call is idempotent: a second call while the agent is running is ignored.
 */
public final class NewRelic {
    private static final String UNKNOWN_HTTP_REQUEST_TYPE = "unknown";

    private static final AgentLog log = AgentLogManager.getAgentLog();
    protected static final AgentConfiguration agentConfiguration = AgentConfiguration.getInstance();
    protected static boolean started = false;
    protected static boolean isShutdown = false;

    boolean loggingEnabled = true;
    int logLevel = AgentLog.INFO;

    private NewRelic(String token) {
        agentConfiguration.setApplicationToken(token);
    }

    /**
     * Specifies your application token.  This is created through the New Relic application.
     */
    public static NewRelic withApplicationToken(String token) {
        return new NewRelic(token);
    }

    /**
     * Specifies the address of the New Relic data collectors.
     */
    public NewRelic usingCollectorAddress(String address) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "usingCollectorAddress"));

        agentConfiguration.setCollectorHost(address);
        return this;
    }

    public NewRelic usingCrashCollectorAddress(String address) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "usingCrashCollectorAddress"));

        agentConfiguration.setCrashCollectorHost(address);
        return this;
    }

    /**
     * Enables and disables agent logging.  Logging is enabled by default.
     */
    public NewRelic withLoggingEnabled(boolean enabled) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "withLoggingEnabled/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, Boolean.toString(enabled)));

        this.loggingEnabled = enabled;

        return this;
    }

    /**
     * Specifies the log level.
     *
     * @param level One of:
     *              AgentLog.AUDIT
     *              AgentLog.DEBUG
     *              AgentLog.INFO
     *              AgentLog.WARNING
     *              AgentLog.ERROR
     */
    public NewRelic withLogLevel(int level) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "withLogLevel/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, Integer.toString(level)));

        logLevel = level;

        return this;
    }

    /**
     * Enable custom application version strings.
     *
     * @param appVersion The custom application version string to be reported.
     */
    public NewRelic withApplicationVersion(String appVersion) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "withApplicationVersion/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, appVersion));

        if (appVersion != null) {
            agentConfiguration.setCustomApplicationVersion(appVersion);
        }
        return this;
    }

    /**
     * Enable reporting of a custom application framework.
     *
     * @param applicationFramework The custom application framework to be reported.
     * @param frameworkVersion     The version of the application framework (optional).
     */
    public NewRelic withApplicationFramework(ApplicationFramework applicationFramework, final String frameworkVersion) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "withApplicationFramework")
                .replace(MetricNames.TAG_FRAMEWORK, (applicationFramework != null ? applicationFramework.name() : "<missing>"))
                .replace(MetricNames.TAG_FRAMEWORK_VERSION, (frameworkVersion != null ? frameworkVersion : "")));

        if (applicationFramework != null) {
            agentConfiguration.setApplicationFramework(applicationFramework);
        }

        agentConfiguration.setApplicationFrameworkVersion(frameworkVersion);
        return this;
    }

    /**
     * Enable just-in-time crash reporting.
     * <p>
     * Determines whether the agent will try to upload a crash report before
     * the app terminates. Otherwise, it will be reported on the next app launch.
     * <p>
     * Default is disabled.
     *
     * @param enabled Whether to enable just-in-time crash reporting
     **/
    public NewRelic withCrashReportingEnabled(boolean enabled) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "withCrashReportingEnabled/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, Boolean.toString(enabled)));

        agentConfiguration.setReportCrashes(enabled);

        return this;
    }

    /**
     * Set app launch time target activity
     */
    public NewRelic withLaunchActivityName(String className) {
        agentConfiguration.setLaunchActivityClassName(className);
        AppApplicationLifeCycle.getAgentConfiguration().setLaunchActivityClassName(className);
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, MetricNames.METRIC_APP_LAUNCH + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, className));

        return this;
    }

    /**
     * Enable a NewRelic feature. Supported features are:
     * <p>
     * FeatureFlag.HttpResponseBodyCapture - Capture the HTTP response body for HTTP errors.
     *
     * @param featureFlag The FeatureFlag corresponding to the feature to enable.
     */
    public static void enableFeature(FeatureFlag featureFlag) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "enableFeature/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, featureFlag.name()));

        log.debug("Enable feature: " + featureFlag.name());
        FeatureFlag.enableFeature(featureFlag);
    }

    /**
     * Disable a NewRelic feature. Supported features are:
     * <p>
     * FeatureFlag.HttpResponseBodyCapture - Capture the HTTP response body for HTTP errors.
     *
     * @param featureFlag The FeatureFlag corresponding to the feature to disable.
     */
    public static void disableFeature(FeatureFlag featureFlag) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "disableFeature/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, featureFlag.name()));

        log.debug("Disable feature: " + featureFlag.name());
        FeatureFlag.disableFeature(featureFlag);
    }

    /**
     * Enable custom build identifier string.
     *
     * @param buildId The application build identifier string to be reported.
     */
    public NewRelic withApplicationBuild(String buildId) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "withApplicationBuild"));

        if (!TextUtils.isEmpty(buildId)) {
            agentConfiguration.setCustomBuildIdentifier(buildId);
        }
        return this;
    }

    /**
     * Inject a listener to Distributed Trace instrumentation.
     *
     * @param listener Implementation of Distributed Trace listener interface
     */
    public NewRelic withDistributedTraceListener(TraceListener listener) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "withDistributedTraceListener"));

        if (FeatureFlag.featureEnabled(FeatureFlag.DistributedTracing)) {
            DistributedTracing.setDistributedTraceListener(listener);
        }
        return this;
    }

    /**
     * Override assigned random device ID with specific string
     *
     * @param deviceID String that uniquely identifies this device (40-char max).
     *                 May be empty or null.
     */
    public NewRelic withDeviceID(final String deviceID) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "withDeviceID"));
        agentConfiguration.setDeviceID(deviceID);
        return this;
    }

    /**
     * Starts the agent.  Be sure to call this, otherwise the agent won't do anything!
     *
     * @param context The application context
     */
    public void start(Context context) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "start"));


        if (isShutdown) {
            log.error("NewRelic agent has shut down, relaunch your application to restart the agent.");
            return;
        }

        if (started) {
            log.debug("NewRelic is already running.");
            return;
        }

        try {
            AgentLogManager.setAgentLog(loggingEnabled ? new AndroidAgentLog() : new NullAgentLog());
            log.setLevel(logLevel);

            boolean instantApp = InstantApps.isInstantApp(context);

            if (instantApp || isInstrumented()) {
                AndroidAgentImpl.init(context, agentConfiguration);
                started = true;

                if (log.getLevel() >= AgentLog.DEBUG) {
                    StackTraceElement[] stack = Thread.currentThread().getStackTrace();
                    // the frame we're looking for is 3 levels up from current
                    if (stack.length > 3) {
                        StackTraceElement elem = stack[3];
                        log.debug("Agent started from " + elem.getClassName() + "." + elem.getMethodName() + ":" + elem.getLineNumber());
                    }
                }

            } else {
                logRecourse();
            }
        } catch (Throwable e) {
            log.error("Error occurred while starting the New Relic agent!", e);
            logRecourse();
        }
    }

    private void logRecourse() {
        log.error("Failed to detect New Relic instrumentation. " +
                "The current runtime variant may be excluded from instrumentation, " +
                "or instrumentation failed during your build process. " +
                "Please visit http://support.newrelic.com.");
    }

    /**
     * Check if the agent is currently running.
     *
     * @return true if the agent is running.
     */
    public static boolean isStarted() {
        return started;
    }

    /**
     * Shut down the agent until the app is restarted or start() is called.
     */
    public static void shutdown() {
        //Clear StatsEngine and only add shutdown metric
        StatsEngine.reset();
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "shutdown"));

        if (started) {
            try {
                isShutdown = true;
                Agent.getImpl().stop();
            } finally {
                Agent.setImpl(NullAgentImpl.instance);
                started = false;
                log.warn("Agent is shut down.");
            }
        }
    }

    /*
     * This method is used to test if instrumentation was run successfully at
     * compile time. If successful, this method will simply be re-written to
     * return true.
     */
    private boolean isInstrumented() {
        log.info("isInstrumented: checking for Mono instrumentation flag - " + Agent.getMonoInstrumentationFlag());
        return Agent.getMonoInstrumentationFlag().equals("YES");
    }

    /****** Public APIs ******/

    /** Interaction traces **/

    /**
     * Starts tracing a custom interaction from an arbitrary point within the client app.
     * Note that slashes will be converted to periods in the name.
     *
     * @param actionName The name for this custom interaction trace.
     * @return The id of the interaction.
     */
    public static String startInteraction(String actionName) {
        checkNull(actionName, "startInteraction: actionName must be an action/method name.");
        log.debug("NewRelic.startInteraction invoked with actionName: " + actionName);

        TraceMachine.startTracing(actionName.replace("/", "."), true, FeatureFlag.featureEnabled(FeatureFlag.InteractionTracing));

        try {
            return TraceMachine.getActivityTrace().getId();
        } catch (TracingInactiveException e) {
            return null;
        }
    }

    /**
     * Starts tracing an interaction from an arbitrary point within an Activity.  Note that slashes
     * will be converted to periods in the name.
     *
     * @param activityContext The current Activity object.
     * @param actionName      The name for this custom interaction trace.  It will appear
     *                        as ActivityClassname#actionName.
     * @return The id of the interaction.
     */
    public static String startInteraction(Context activityContext, String actionName) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_DEPRECATED
                .replace(MetricNames.TAG_NAME, "startInteraction"));

        checkNull(activityContext, "startInteraction: context must be an Activity instance.");
        checkNull(actionName, "startInteraction: actionName must be an action/method name.");

        log.debug("NewRelic.startInteraction invoked with actionName: " + actionName);

        TraceMachine.startTracing(activityContext.getClass().getSimpleName() + "#" + actionName.replace("/", "."), false, FeatureFlag.featureEnabled(FeatureFlag.InteractionTracing));

        try {
            return TraceMachine.getActivityTrace().getId();
        } catch (TracingInactiveException e) {
            return null;
        }
    }

    /**
     * Ends an interaction trace.  This has no effect if no trace is currently running.
     *
     * @param id The id of the interaction you wish to end.  This ensures one doesn't end a new
     *           interaction started more recently.
     */
    public static void endInteraction(String id) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "endInteraction"));

        log.debug("NewRelic.endInteraction invoked. id: " + id);
        TraceMachine.endTrace(id);
    }

    /**
     * Sets and thus overrides the default interaction name derived from the current Activity class
     * name.  Make sure to call this at the beginning of your Activity's onCreate() method to ensure
     * it propagates to all subsequent trace segments.
     *
     * @param name The new name for this interaction.
     */
    public static void setInteractionName(String name) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "setInteractionName"));

        TraceMachine.setRootDisplayName(name);
    }

    /**
     * Starts tracing a method interaction from an arbitrary point within an Activity.
     * Note that slashes will be converted to periods in the name.
     *
     * @param actionName The name for this custom method interaction trace.
     */
    public static void startMethodTrace(String actionName) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "startMethodTrace"));

        checkNull(actionName, "startMethodTrace: actionName must be an action/method name.");
        TraceMachine.enterMethod(actionName);
    }

    /**
     * Ends an interaction trace.  This has no effect if no trace is currently running.
     **/
    public static void endMethodTrace() {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "endMethodTrace"));

        log.debug("NewRelic.endMethodTrace invoked.");
        TraceMachine.exitMethod();
    }


    /**
     * Custom metrics
     */
    public static void recordMetric(String name, String category, int count, double totalValue, double exclusiveValue, MetricUnit countUnit, MetricUnit valueUnit) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "recordMetric"));

        if (log.getLevel() == AgentLog.AUDIT) {
            StringBuilder logString = new StringBuilder();
            log.audit(logString.append("NewRelic.recordMetric invoked for name ").append(name).append(", category: ").append(category)
                    .append(", count: ").append(count).append(", totalValue ").append(totalValue).append(", exclusiveValue: ").append(exclusiveValue)
                    .append(", countUnit: ").append(countUnit).append(", valueUnit: ").append(valueUnit).toString());
        }

        checkNull(category, "recordMetric: category must not be null. If no MetricCategory is applicable, use MetricCategory.NONE.");
        checkEmpty(name, "recordMetric: name must not be empty.");

        if (!checkNegative(count, "recordMetric: count must not be negative.")) {
            Measurements.addCustomMetric(name, category, count, totalValue, exclusiveValue, countUnit, valueUnit);
        }
    }

    public static void recordMetric(String name, String category, double value) {
        recordMetric(name, category, 1, value, value, null, null);
    }

    public static void recordMetric(String name, String category) {
        recordMetric(name, category, 1f);
    }


    /**
     * Network Requests
     */

    /**
     * Record HTTP transaction passing arguments as a map of attributes
     *
     * @param attributes Map of attributes
     */
    @SuppressWarnings("unchecked")
    public static void noticeHttpTransaction(Map<String, Object> attributes) {

        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "noticeHttpTransaction(Map Attribute)"));
        try {
            noticeHttpTransaction(
                    (String) attributes.get("url"),
                    (String) attributes.get("httpMethod"),
                    Integer.parseInt((String) attributes.get("statusCode")),
                    Long.parseLong((String) attributes.get("startTimeMs")),
                    Long.parseLong((String) attributes.get("endTimeMs")),
                    Long.parseLong((String) attributes.get("bytesSent")),
                    Long.parseLong((String) attributes.get("bytesReceived")),
                    (String) attributes.get("responseBody"),
                    null,
                    (String) attributes.get("appData"),
                    (Map<String, Object>) attributes.get("traceAttributes"));

        } catch (NumberFormatException e) {
            log.error(e.getMessage());
            recordHandledException(e);
        }
    }

    public static void noticeHttpTransaction(String url, String httpMethod, int statusCode, long startTimeMs, long endTimeMs, long bytesSent, long bytesReceived) {
        _noticeHttpTransaction(url, httpMethod, statusCode, startTimeMs, endTimeMs, bytesSent, bytesReceived, null, null, null);
    }

    public static void noticeHttpTransaction(String url, String httpMethod, int statusCode, long startTimeMs, long endTimeMs, long bytesSent, long bytesReceived, String responseBody) {
        _noticeHttpTransaction(url, httpMethod, statusCode, startTimeMs, endTimeMs, bytesSent, bytesReceived, responseBody, null, null);
    }

    public static void noticeHttpTransaction(String url, String httpMethod, int statusCode, long startTimeMs, long endTimeMs, long bytesSent, long bytesReceived, String responseBody, Map<String, String> params) {
        _noticeHttpTransaction(url, httpMethod, statusCode, startTimeMs, endTimeMs, bytesSent, bytesReceived, responseBody, params, null);
    }

    public static void noticeHttpTransaction(String url, String httpMethod, int statusCode, long startTimeMs, long endTimeMs, long bytesSent, long bytesReceived, String responseBody, Map<String, String> params, String appData) {
        _noticeHttpTransaction(url, httpMethod, statusCode, startTimeMs, endTimeMs, bytesSent, bytesReceived, responseBody, params, appData);
    }

    public static void noticeHttpTransaction(String url, String httpMethod, int statusCode, long startTimeMs, long endTimeMs, long bytesSent, long bytesReceived, String responseBody, Map<String, String> params, URLConnection urlConnection) {
        if (urlConnection != null) {
            final String header = urlConnection.getHeaderField(Constants.Network.CROSS_PROCESS_ID_HEADER);

            if (header != null && header.length() > 0) {
                _noticeHttpTransaction(url, httpMethod, statusCode, startTimeMs, endTimeMs, bytesSent, bytesReceived, responseBody, params, header);
                return;
            }
        }

        _noticeHttpTransaction(url, httpMethod, statusCode, startTimeMs, endTimeMs, bytesSent, bytesReceived, responseBody, params, null);
    }

    static void _noticeHttpTransaction(String url, String httpMethod, int statusCode, long startTimeMs, long endTimeMs, long bytesSent, long bytesReceived, String responseBody, Map<String, String> params, String appData) {
        noticeHttpTransaction(url, httpMethod, statusCode, startTimeMs, endTimeMs, bytesSent, bytesReceived, responseBody, params, appData, null);
    }

    public static void noticeHttpTransaction(
            String url,
            String httpMethod,
            int statusCode,
            long startTimeMs,
            long endTimeMs,
            long bytesSent,
            long bytesReceived,
            String responseBody,
            Map<String, String> params,
            String appData,
            Map<String, Object> traceAttributes) {

        checkEmpty(url, "noticeHttpTransaction: url must not be empty.");
        checkEmpty(httpMethod, "noticeHttpTransaction: httpMethod must not be empty.");

        try {
            new URL(url);
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException("noticeHttpTransaction: URL is malformed: " + url);
        }

        float totalTime = endTimeMs - startTimeMs;

        if (!checkNegative((int) totalTime, "noticeHttpTransaction: the startTimeMs is later than the endTimeMs, resulting in a negative total time.")) {

            // Convert to fractional seconds.
            totalTime /= 1000.0;

            TransactionData transactionData = new TransactionData(url, httpMethod, Agent.getActiveNetworkCarrier(),
                    totalTime, statusCode, 0, bytesSent, bytesReceived, appData, Agent.getActiveNetworkWanType(), null,
                    responseBody, params, traceAttributes);

            TaskQueue.queue(new HttpTransactionMeasurement(transactionData));
        }
    }

    /**
     * Network Failures
     */

    /**
     * Record network failure passing arguments as a map of attributes
     *
     * @param attributes
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void noticeNetworkFailure(Map<String, Object> attributes) {

        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "noticeNetworkFailure(Map Attribute)"));
        try {
            noticeNetworkFailure(
                    (String) attributes.get("url"),
                    (String) attributes.get("httpMethod"),
                    Long.parseLong((String) attributes.get("startTimeMs")),
                    Long.parseLong((String) attributes.get("endTimeMs")),
                    NetworkFailure.fromErrorCode(Integer.parseInt((String) attributes.get("errorCode"))),
                    (String) attributes.get("message"),
                    (Map<String, Object>) attributes.get("traceAttributes"));

        } catch (NumberFormatException e) {
            log.error(e.getMessage());
            recordHandledException(e);
        }
    }

    public static void noticeNetworkFailure(String url, String httpMethod, long startTime, long endTime, NetworkFailure failure, String message) {
        noticeNetworkFailure(url, httpMethod, startTime, endTime, failure, message, null);
    }

    public static void noticeNetworkFailure(String url, String httpMethod, long startTime, long endTime, NetworkFailure failure) {
        noticeNetworkFailure(url, httpMethod, startTime, endTime, failure, "", null);
    }

    public static void noticeNetworkFailure(String url, String httpMethod, long startTime, long endTime, Exception e) {
        checkEmpty(url, "noticeHttpException: url must not be empty.");

        NetworkFailure failure = NetworkFailure.exceptionToNetworkFailure(e);
        noticeNetworkFailure(url, httpMethod, startTime, endTime, failure, e.getMessage());
    }

    /**
     * Deprecated Network Failure methods (no httpMethod)
     */
    @Deprecated
    public static void noticeNetworkFailure(String url, long startTime, long endTime, NetworkFailure failure) {
        noticeNetworkFailure(url, UNKNOWN_HTTP_REQUEST_TYPE, startTime, endTime, failure);
    }

    @Deprecated
    public static void noticeNetworkFailure(String url, long startTime, long endTime, Exception e) {
        noticeNetworkFailure(url, UNKNOWN_HTTP_REQUEST_TYPE, startTime, endTime, e);
    }

    public static void noticeNetworkFailure(String url,
                                            String httpMethod,
                                            long startTimeMs,
                                            long endTimeMs,
                                            NetworkFailure failure,
                                            String message, Map<String, Object> traceAttributes) {

        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "_noticeNetworkFailure"));

        float totalTime = endTimeMs - startTimeMs;

        if (!checkNegative((int) totalTime, "_noticeNetworkFailure: the startTimeMs is later than the endTimeMs, resulting in a negative total time.")) {

            // Convert to fractional seconds.
            totalTime /= 1000.0f;

            Map<String, String> params = new HashMap<String, String>();
            params.put(Constants.Transactions.CONTENT_LENGTH, "0");
            params.put(Constants.Transactions.CONTENT_TYPE, "text/html");

            TransactionData transactionData = new TransactionData(url, httpMethod, Agent.getActiveNetworkCarrier(),
                    totalTime, NetworkFailure.Unknown.getErrorCode(), failure.getErrorCode(),
                    0, 0, null, Agent.getActiveNetworkWanType(), null, message, params, traceAttributes);

            TaskQueue.queue(new HttpTransactionMeasurement(transactionData));
        }
    }

    /**
     * Create a trace context in preparation for un-instrumented network transactions and errors.
     * Clients should use the headers provided by the trace context:
     * <p>
     * TraceContext traceContext = TraceContext.createTraceContext(null);
     * Set<TraceHeader> headers = traceContext.getHeaders();
     * for(Iterator<TraceHeader> it = headers.iterator(); it.hasNext(); ) {
     * TraceHeader header = it.next();
     * header.getHeaderName();
     * header.getHeaderValue();
     * }
     * <p>
     * The use traceContext when recording the transaction in static
     * noticeHttpTransaction/noticeNetworkFailure methods that take TraceContext as parameter.
     *
     * @param requestAttributes
     * @return Set<TraceHeader> containing all headers used by trace context.
     */
    public static TraceContext noticeDistributedTrace(Map<String, String> requestAttributes) {

        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "noticeDistributedTrace"));

        return TraceContext.createTraceContext(requestAttributes);
    }


    /* Utility methods */

    private static void checkNull(Object object, String message) {
        if (object == null) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void checkEmpty(String string, String message) {
        checkNull(string, message);

        if (string.isEmpty()) {
            throw new IllegalArgumentException(message);
        }
    }

    private static boolean checkNegative(int number, String message) {
        if (number < 0) {
            log.error(message);
            if (FeatureFlag.featureEnabled(FeatureFlag.HandledExceptions)) {
                NewRelic.recordHandledException(new RuntimeException(message));
            }
            return true;
        }
        return false;
    }

    /**
     * Crashes the currently running app for crash reporting demonstration purposes.
     */
    public static void crashNow() {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "crashNow"));

        crashNow("This is a demonstration crash courtesy of New Relic");
    }

    /**
     * Crashes the currently running app for crash reporting demonstration purposes with a message.
     *
     * @param message The message with which to crash.
     */
    public static void crashNow(String message) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "crashNow(String)"));

        throw new RuntimeException(message);
    }


    /**
     * Sets a string attribute value.
     *
     * @param name  The attribute name
     * @param value The string attribute value
     * @return true if successful, false if the operation did not complete as anticipated.
     */
    public static boolean setAttribute(String name, String value) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "setAttribute(String,String)"));
        return AnalyticsControllerImpl.getInstance().setAttribute(name, value);
    }

    /**
     * Sets a numeric float attribute value.
     *
     * @param name  The attribute name
     * @param value The float attribute value
     * @return true if successful, false if the operation did not complete as anticipated.
     */
    public static boolean setAttribute(String name, double value) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "setAttribute(String,double)"));
        return AnalyticsControllerImpl.getInstance().setAttribute(name, value);
    }

    /**
     * Sets a boolean attribute value.
     *
     * @param name  The attribute name
     * @param value The boolean attribute value
     * @return true if successful, false if the operation did not complete as anticipated.
     */
    public static boolean setAttribute(String name, boolean value) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "setAttribute(String,boolean)"));
        return AnalyticsControllerImpl.getInstance().setAttribute(name, value);
    }

    /**
     * Increments the value of an attribute.
     *
     * @param name The attribute name
     * @return true if successful, false if the operation did not complete as anticipated.
     */
    public static boolean incrementAttribute(String name) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "incrementAttribute(String)"));
        return AnalyticsControllerImpl.getInstance().incrementAttribute(name, 1.00f);
    }

    /**
     * Increments the value of an attribute by a specified amount.
     *
     * @param name  The attribute name
     * @param value Amount by which to increment the value
     * @return true if successful, false if the operation did not complete as anticipated.
     */
    public static boolean incrementAttribute(String name, double value) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "incrementAttribute(String, double)"));
        return AnalyticsControllerImpl.getInstance().incrementAttribute(name, value);
    }

    /**
     * Removes an attribute.
     *
     * @param name The attribute name
     * @return true if successful, false if the operation did not complete as anticipated.
     */
    public static boolean removeAttribute(String name) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "removeAttribute"));
        return AnalyticsControllerImpl.getInstance().removeAttribute(name);
    }

    /**
     * Removes all accumulated attributes.
     *
     * @return true if successful, false if the operation did not complete as anticipated.
     */

    public static boolean removeAllAttributes() {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "removeAllAttribute"));

        return AnalyticsControllerImpl.getInstance().removeAllAttributes();
    }

    /**
     * Sets a user ID attribute.
     *
     * @param userId The user ID as string value
     * @return true if userId attribute as created or updated.
     */
    public static boolean setUserId(String userId) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "setUserId"));
        final AnalyticsControllerImpl controller = AnalyticsControllerImpl.getInstance();
        final AnalyticsAttribute userIdAttr = controller.getAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE);

        if (userIdAttr != null) {
            if (!Objects.equals(userIdAttr.getStringValue(), userId)) {
                // Finalize and harvest with the OLD session ID, then update to new session
                // in the post-harvest callback to avoid the race where onHarvest() reads
                // the new session ID before the old session's data is sent.
                Harvest.harvestNow(true, () -> {
                    HarvestTimer harvestTimer = Harvest.getInstance().getHarvestTimer();
                    harvestTimer.setTimeSinceStart(System.currentTimeMillis());
                    AnalyticsAttribute sessionAttr = controller.getAttribute(AnalyticsAttribute.SESSION_ID_ATTRIBUTE);
                    if (sessionAttr != null) {
                        sessionAttr.setStringValue(agentConfiguration.provideSessionId())
                                .setPersistent(false);
                    }
                    controller.removeAttribute(AnalyticsAttribute.SESSION_DURATION_ATTRIBUTE);
                    if (userId != null && !userId.isEmpty()) {
                        controller.setAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE, userId);
                    }
                    Harvest.notifySessionRestarted();
                });
            }
        } else {
            if (userId != null && !userId.isEmpty()) {
                controller.setAttribute(AnalyticsAttribute.USER_ID_ATTRIBUTE, userId);
            }
        }
        return true;
    }

    /**
     * Records a custom analytic event with a specified eventType.
     *
     * @param eventType       The name of the custom event type to be recorded. The name should be
     *                        comprised of alphanumeric, ' ', '.', ':', or '_' characters.
     * @param eventAttributes A map of key-value pairs holding the event attributes.  The values must
     *                        be of type String, Double, or Boolean.
     * @return Returns true if the event was successfully recorded
     */
    public static boolean recordCustomEvent(String eventType, Map<String, Object> eventAttributes) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "recordCustomEvent"));

        HashMap<String, Object> customEventAttributes;
        if (null == eventAttributes) {
            customEventAttributes = new HashMap<>();
        } else {
            customEventAttributes = new HashMap<>(eventAttributes);
        }

        return AnalyticsControllerImpl.getInstance().recordCustomEvent(eventType, customEventAttributes);
    }

    /**
     * Records a custom analytic event with a specified eventType and name.
     *
     * @param eventType       The name of the custom event type to be recorded. The name should be
     *                        comprised of alphanumeric, ' ', '.', ':', or '_' characters.
     * @param eventName       The name of the custom event to be recorded.
     * @param eventAttributes A map of key-value pairs holding the event attributes.  The values must
     *                        be of type String, Double, or Boolean.
     */
    public static boolean recordCustomEvent(String eventType, String eventName, Map<String, Object> eventAttributes) {
        HashMap<String, Object> customEventAttributes;

        if (null == eventAttributes) {
            customEventAttributes = new HashMap<>();
        } else {
            customEventAttributes = new HashMap<>(eventAttributes);
        }
        if (eventName != null && !eventName.isEmpty()) {
            customEventAttributes.put(AnalyticsAttribute.EVENT_NAME_ATTRIBUTE, eventName);
        }
        return recordCustomEvent(eventType, customEventAttributes);
    }

    /**
     * Records a MobileBreadcrumb event with a given name
     *
     * @param breadcrumbName Name of the breadcrumb to be recorded as a MobileBreadcrumb event.
     *                       The name should be comprised of alphanumeric, ' ', '.', ':', or '_' characters.
     * @return Returns true if the MobileBreadcrumb was successfully recorded
     */
    public static boolean recordBreadcrumb(String breadcrumbName) {
        return recordBreadcrumb(breadcrumbName, null);
    }


    /**
     * Records a MobileBreadcrumb event with a given name, and a map of key values
     *
     * @param breadcrumbName Name of the breadcrumb to be recorded as a MobileBreadcrumb event.
     *                       The name should be comprised of alphanumeric, ' ', '.', ':', or '_' characters.
     * @param attributes     A map of key-value pairs holding the event attributes. The values must
     *                       be of type String, Double, or Boolean.
     * @return Returns true if the MobileBreadcrumb was successfully recorded
     */
    public static boolean recordBreadcrumb(String breadcrumbName, Map<String, Object> attributes) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "recordBreadcrumb"));

        HashMap<String, Object> breadcrumbAttributes;
        if (null == attributes) {
            breadcrumbAttributes = new HashMap<>();
        } else {
            breadcrumbAttributes = new HashMap<>(attributes);
        }
        if (breadcrumbName != null && !breadcrumbName.isEmpty()) {
            breadcrumbAttributes.put(AnalyticsAttribute.EVENT_NAME_ATTRIBUTE, breadcrumbName);
        }
        return AnalyticsControllerImpl.getInstance().recordBreadcrumb(breadcrumbName, breadcrumbAttributes);
    }

    /**
     * Names the screen the user is on, for apps whose screens the agent cannot see on its own
     * (hybrid and custom navigation). Requires the {@link FeatureFlag#ManualMobileViews} feature
     * flag.
     * <p>
     * Browser route-change semantics: setting a new view ends the previous manual view and records
     * its time on screen as a MobileView event. A manual view is also ended, and not re-opened,
     * when the app goes to the background.
     *
     * @param name        Name of the screen. Required. Longer names are truncated to 128 characters.
     * @param viewClass   Class or type name of the screen. An empty value reports the name.
     * @param uiFramework One of AndroidActivity, AndroidFragment, Compose or Manual. An empty
     *                    value reports Manual, and so does an unrecognized one, with a warning.
     * @param attributes  Custom attributes for this screen's MobileView event. An attribute that
     *                    is part of the MobileView schema is ignored. Values must be of type
     *                    String, Double, or Boolean.
     * @return Returns true if the view was accepted. Returns false, and logs why, when the manual
     * feature flag is off or the name is empty.
     */
    public static boolean setCurrentView(String name, String viewClass, String uiFramework, Map<String, Object> attributes) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "setCurrentView"));

        if (!FeatureFlag.featureEnabled(FeatureFlag.ManualMobileViews)) {
            log.warn("NewRelic.setCurrentView: the ManualMobileViews feature flag is disabled, ignoring.");
            return false;
        }

        if (name == null || name.isEmpty()) {
            log.warn("NewRelic.setCurrentView: the view name must not be null or empty, ignoring.");
            return false;
        }

        try {
            return MobileViewContext.getInstance().onManualViewSet(ViewAppearance.builder(name)
                    .viewClass(viewClass)
                    .uiFramework(toUiFramework(uiFramework))
                    .attributes(attributes)
                    .build()) != null;
        } catch (Exception e) {
            log.error("NewRelic.setCurrentView: ", e);
            return false;
        }
    }

    /**
     * Declares that construction of the next view named with
     * {@link #setCurrentView(String, String, String, Map)} starts now, so that view reports a load
     * time. Optional. Call it as the screen starts to build; the next {@code setCurrentView} uses
     * it. Calling it again before then replaces the earlier call. It is cleared when the app goes
     * to the background and on a new session, and a start more than 10 minutes old is ignored. A
     * declared start that is never used records nothing. Requires the
     * {@link FeatureFlag#ManualMobileViews} feature flag.
     */
    public static void beginViewLoad() {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "beginViewLoad"));

        if (!FeatureFlag.featureEnabled(FeatureFlag.ManualMobileViews)) {
            log.warn("NewRelic.beginViewLoad: the ManualMobileViews feature flag is disabled, ignoring.");
            return;
        }

        try {
            MobileViewContext.getInstance().beginManualViewLoad();
        } catch (Exception e) {
            log.error("NewRelic.beginViewLoad: ", e);
        }
    }

    /**
     * Standard timing name for the moment a screen is fully loaded and no longer showing
     * placeholders. The same string on every New Relic mobile agent, so dashboards line up across
     * apps. Not reserved.
     */
    public static final String TIME_TO_FULL_DISPLAY = MobileViewTiming.TIME_TO_FULL_DISPLAY;

    /**
     * Standard timing name for the moment a screen responds to touches. The same string on every
     * New Relic mobile agent. Not reserved.
     */
    public static final String TIME_TO_INTERACTIVE = MobileViewTiming.TIME_TO_INTERACTIVE;

    /**
     * Records how long something took on the current view, as a MobileViewTiming event. The agent
     * measures the duration, from when the view's construction began (or, if that was not
     * observed, from when it appeared) until this call, so the mark shares its origin with the
     * agent's own timeToInitialDisplay.
     * <p>
     * Fails, returning false, when no view is currently tracked: with no zero point, a wrong number
     * is worse than none. Use {@link #recordViewTiming(String, double)} to supply the duration
     * yourself. Active when either Mobile Views feature flag is on.
     *
     * @param name Name of the timing, up to 128 characters. "timeToInitialDisplay" is reserved for
     *             the agent. At most 16 timings are recorded per view instance.
     * @return Returns true if the timing was recorded. Every rejection is logged with its reason.
     */
    public static boolean markViewTiming(String name) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "markViewTiming"));

        try {
            return MobileViewContext.getInstance().getTiming().markTiming(name);
        } catch (Exception e) {
            log.error("NewRelic.markViewTiming: ", e);
            return false;
        }
    }

    /**
     * Records a timing with a duration you measured, as a MobileViewTiming event. Use it when the
     * view's construction start is the wrong zero point, for example a prefetch that began before
     * navigation. Unlike {@link #markViewTiming(String)} it succeeds with no view current: the
     * event is then recorded without view identity. Active when either Mobile Views feature flag
     * is on.
     *
     * @param name         Name of the timing, up to 128 characters. "timeToInitialDisplay" is
     *                     reserved for the agent. At most 16 timings are recorded per view instance.
     * @param milliseconds Duration in milliseconds: finite, not negative, and at most 600000.
     * @return Returns true if the timing was recorded. Every rejection is logged with its reason.
     */
    public static boolean recordViewTiming(String name, double milliseconds) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "recordViewTiming"));

        try {
            return MobileViewContext.getInstance().getTiming().recordTiming(name, milliseconds);
        } catch (Exception e) {
            log.error("NewRelic.recordViewTiming: ", e);
            return false;
        }
    }

    // Empty reports Manual. A value outside the closed set reports Manual too, with a warning.
    private static UiFramework toUiFramework(String uiFramework) {
        if (uiFramework == null || uiFramework.isEmpty()) {
            return UiFramework.Manual;
        }
        final UiFramework framework = UiFramework.fromWireValue(uiFramework);
        if (framework == null) {
            log.warn("NewRelic.setCurrentView: unknown uiFramework [" + uiFramework + "], reporting Manual.");
            return UiFramework.Manual;
        }
        return framework;
    }

    /**
     * Records a handled exception.
     *
     * @param exception Exception
     * @return Returns true if the exception was queued for delivery
     */
    public static boolean recordHandledException(Exception exception) {
        return recordHandledException(exception, null);
    }

    /**
     * Records a handled exception.
     *
     * @param exception           Exception
     * @param exceptionAttributes A map of key-value pairs containing optional exception attributes.
     *                            The values must be of type String, Double, or Boolean.
     * @return Returns true if the exception was queued for delivery
     */
    public static boolean recordHandledException(Exception exception, Map<String, Object> exceptionAttributes) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "recordHandledException"));

        HashMap<String, Object> handledExceptionAttributes;
        if (null == exceptionAttributes) {
            handledExceptionAttributes = new HashMap<>();
        } else {
            handledExceptionAttributes = new HashMap<>(exceptionAttributes);
        }

        return recordHandledException((Throwable) exception, handledExceptionAttributes);
    }

    /**
     * Records a throwable exception.
     *
     * @param throwable Throwable class instance
     * @return Returns true if the exception was queued for delivery
     */
    public static boolean recordHandledException(Throwable throwable) {
        return recordHandledException(throwable, null);
    }

    /**
     * Records a throwable exception.
     *
     * @param throwable  Throwable class instance
     * @param attributes A map of key-value pairs containing optional exception attributes.
     *                   The values must be of type String, Double, or Boolean.
     * @return Returns true if the exception was queued for delivery
     */
    public static boolean recordHandledException(Throwable throwable, Map<String, Object> attributes) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "recordThrowable"));

        HashMap<String, Object> handledExceptionAttributes;
        if (null == attributes) {
            handledExceptionAttributes = new HashMap<>();
        } else {
            handledExceptionAttributes = new HashMap<>(attributes);
        }

        boolean accepted = AgentDataController.sendAgentData(throwable, handledExceptionAttributes);

        // Only notify SessionReplay once the exception has been accepted — gating on
        // sendAgentData() ensures rejected exceptions (HandledExceptions/NativeReporting
        // disabled, reporter failure) do not switch SR mode or activate logging.
        if (accepted && agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled()) {
            AndroidAgentImpl.activateLoggingForSessionReplay();
            SessionReplay.onError();
        }

        return accepted;
    }

    /**
     * Set the maximum size of the event buffer.  When the limit is reached, the agent will transmit
     * the queue contents on the next harvest cycle.
     *
     * @param maxSize Maximum event buffer size
     */
    public static void setMaxEventPoolSize(int maxSize) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "setMaxEventPoolSize"));

        AnalyticsControllerImpl.getInstance().setMaxEventPoolSize(maxSize);
    }

    /**
     * Sets the maximum time (in seconds) that the agent will store events in memory.
     * Once the oldest event in the queue exceeds this age, the entire queue will be transmitted
     * on the following harvest cycle.
     *
     * @param maxBufferTimeInSec Maximum Buffer time in seconds
     */
    public static void setMaxEventBufferTime(int maxBufferTimeInSec) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "setMaxEventBufferTime"));

        AnalyticsControllerImpl.getInstance().setMaxEventBufferTime(maxBufferTimeInSec);
    }

    /**
     * Set callback interface to be invoked at key times by the event manager
     *
     * @param eventListener implementation
     */
    public static void setEventListener(EventListener eventListener) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "setEventListener"));

        EventManager eventManager = AnalyticsControllerImpl.getInstance().getEventManager();
        EventListener currentListener = ((EventManagerImpl) eventManager).getListener();

        if (!agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled()) {
            // SessionReplay disabled/stripped: set the user listener directly
            eventManager.setEventListener(eventListener);
            return;
        }

        // If current listener is a CompositeEventListener, update its user listener
        if (currentListener instanceof CompositeEventListener) {
            ((CompositeEventListener) currentListener).setUserListener(eventListener);
        } else {
            // Otherwise, create a new CompositeEventListener with SessionReplay and user listener
            // Note: This handles the case where user sets a listener before SessionReplay initializes
            EventListener sessionReplayListener = currentListener;
            CompositeEventListener composite = new CompositeEventListener(sessionReplayListener);
            composite.setUserListener(eventListener);
            eventManager.setEventListener(composite);
        }
    }

    /**
     * Returns the ID for the current session.
     *
     * @return the current session ID.
     */
    public static String currentSessionId() {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "currentSessionId"));

        return agentConfiguration.getSessionID();
    }

    /**
     * Records a JSError exception.
     * <p>
     * Gated by {@link FeatureFlag#JSError} (enabled by default). Call
     * {@link NewRelic#disableFeature(FeatureFlag)} with {@link FeatureFlag#JSError}
     * before {@link NewRelic#start(Context)} to opt out — when disabled this is a
     * no-op and no MobileJSError data is stored, harvested, or sent.
     *
     * @param stackTrace Stack trace of the exception
     * @return {@code true} if the error was queued for delivery; {@code false} if
     * the JSError feature is disabled or the input is invalid.
     */
    public static boolean recordJavaScriptError(String name, String message, String stackTrace, boolean isFatal, Map<String, Object> additionalAttributes) {
        boolean accepted = JSErrorDataController.getInstance().sendJSErrorData(name, message, stackTrace, isFatal, additionalAttributes);

        // Only notify SessionReplay once the JS error has been accepted — gating on
        // sendJSErrorData() ensures rejected errors (feature disabled, invalid name)
        // do not switch SR mode or activate logging.
        if (accepted && agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled()) {
            AndroidAgentImpl.activateLoggingForSessionReplay();
            SessionReplay.onError();
        }

        return accepted;
    }

    /**
     * Adds a set of request header instrumentation targets
     *
     * @param headers
     * @return true
     */
    public static boolean addHTTPHeadersTrackingFor(List<String> headers) {
        return HttpHeaders.getInstance().addHttpHeadersAsAttributes(headers);
    }


    /**
     * Remote Logging API
     */
    public static void logInfo(String message) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.INFO.name()));

        LogReporting.getLogger().log(LogLevel.INFO, message);
    }

    public static void logWarning(String message) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.WARN.name()));

        LogReporting.getLogger().log(LogLevel.WARN, message);
    }

    public static void logDebug(String message) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.DEBUG.name()));

        LogReporting.getLogger().log(LogLevel.DEBUG, message);
    }

    public static void logVerbose(String message) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.VERBOSE.name()));

        LogReporting.getLogger().log(LogLevel.VERBOSE, message);
    }

    public static void logError(String message) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, LogLevel.ERROR.name()));

        if (agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled()) {
            AndroidAgentImpl.activateLoggingForSessionReplay();
            SessionReplay.onError();
        }
        LogReporting.getLogger().log(LogLevel.ERROR, message);
    }

    /**
     * Remote Logging API
     *
     * @param logLevel defined in LogLevel as enum
     * @param message  log message
     */
    public static void log(LogLevel logLevel, String message) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "log/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, logLevel.name()));

        if (logLevel.equals(LogLevel.ERROR) && agentConfiguration.getSessionReplayConfiguration().isSessionReplayEnabled()) {
            AndroidAgentImpl.activateLoggingForSessionReplay();
            SessionReplay.onError();
        }
        if (LogReporting.isLevelEnabled(logLevel)) {
            LogReporting.getLogger().log(logLevel, message);
        }
    }

    /**
     * Log a Json-encoded log message constructed from a passed message and Throwable
     *
     * @param logLevel  Log level as enum
     * @param message   log message
     * @param throwable Throwable class instance
     */
    public static void logThrowable(LogLevel logLevel, String message, Throwable throwable) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "logThrowable/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, logLevel.name()));

        if (LogReporting.isLevelEnabled(logLevel)) {
            LogReporting.getLogger().logThrowable(logLevel, message, throwable);
        }
    }

    /**
     * Log a Json-encoded log message constructed from a passed attribute map
     * The attribute keys should not override NR reserved attribute names,
     * defined [here](https://source.datanerd.us/agents/agent-specs/blob/main/Application-Logging.md#log-record-attributes)
     *
     * @param attributes A map of key-value pairs containing optional exception attributes.
     *                   The values must be of type String, Double, or Boolean.
     *                   {"logLevel": xxx, //set a default value if not provided
     *                   "message": xxx, //optional
     *                   }
     */
    public static void logAttributes(Map<String, Object> attributes) {
        attributes = LogReporting.validator.validate(attributes);

        final String level = String.valueOf(attributes.getOrDefault("level", LogLevel.NONE.toString()));
        final LogLevel logLevel = LogLevel.valueOf(level.toUpperCase());

        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "logAttributes/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, logLevel.name()));

        if (LogReporting.isLevelEnabled(LogLevel.valueOf(level.toUpperCase()))) {
            LogReporting.getLogger().logAttributes(attributes);
        }
    }

    /**
     * Log a Json-encoded log message constructed from a passed throwable and attribute map
     *
     * @param throwable  Throwable class instance
     * @param attributes A map of key-value pairs containing optional exception attributes.
     *                   The values must be of type String, Double, or Boolean.
     *                   {"logLevel": xxx, //set a default value if not provided
     *                   "message": xxx, //optional
     *                   }
     */
    public static void logAll(Throwable throwable, Map<String, Object> attributes) {
        attributes = LogReporting.validator.validate(attributes);

        final String level = String.valueOf(attributes.getOrDefault("level", LogLevel.NONE.toString()));
        final LogLevel logLevel = LogLevel.valueOf(level.toUpperCase());

        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "logAll/" + MetricNames.TAG_STATE)
                .replace(MetricNames.TAG_STATE, logLevel.name()));

        if (LogReporting.isLevelEnabled(logLevel)) {
            throwable = LogReporting.validator.validate(throwable);
            LogReporting.getLogger().logAll(throwable, attributes);
        }
    }

    /**
     * Set the maximum size of the offline storage.  When the limit is reached, the agent will stop collecting offline data
     *
     * @param maxSize The maximum size of the offline storage
     */
    public static void setMaxOfflineStorageSize(int maxSize) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "setMaxOfflineStorageSize"));

        OfflineStorage.setMaxOfflineStorageSize(maxSize);
    }


    /**
     * Adds a view class to be masked during session replay.
     * <p>
     * /**
     * Adds a view class to be masked during session replay.
     * All instances of the specified class and its subclasses will have their text content masked.
     * <p>
     * Example: addSessionReplayMaskViewClass("android.widget.TextView")
     *
     * @param viewClassName The fully qualified class name of the view to mask
     * @return true if the view class was successfully added to the mask list
     */
    public static boolean addSessionReplayMaskViewClass(String viewClassName) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "addSessionReplayMaskViewClass"));

        if (viewClassName == null || viewClassName.isEmpty()) {
            log.error("addSessionReplayMaskViewClass: viewClassName must not be null or empty");
            return false;
        }

        if (agentConfiguration != null) {
            agentConfiguration.getSessionReplayLocalConfiguration().addMaskViewClass(viewClassName);
            return true;
        }

        return false;
    }

    /**
     * Adds a view class to be explicitly unmasked during session replay.
     * This is useful for excluding specific subclasses from a broader masking rule.
     * <p>
     * Example: addSessionReplayUnmaskViewClass("android.widget.RadioButton")
     *
     * @param viewClassName The fully qualified class name of the view to unmask
     * @return true if the view class was successfully added to the unmask list
     */
    public static boolean addSessionReplayUnmaskViewClass(String viewClassName) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "addSessionReplayUnmaskViewClass"));

        if (viewClassName == null || viewClassName.isEmpty()) {
            log.error("addSessionReplayUnmaskViewClass: viewClassName must not be null or empty");
            return false;
        }

        if (agentConfiguration != null) {
            agentConfiguration.getSessionReplayLocalConfiguration().addUnmaskViewClass(viewClassName);
            return true;
        }

        return false;
    }

    /**
     * Adds a view tag to be masked during session replay.
     * All views with the specified tag will have their text content masked.
     * <p>
     * Example: addSessionReplayMaskViewTag("sensitive_data")
     *
     * @param viewTag The tag value to mask
     * @return true if the view tag was successfully added to the mask list
     */
    public static boolean addSessionReplayMaskViewTag(String viewTag) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "addSessionReplayMaskViewTag"));

        if (viewTag == null || viewTag.isEmpty()) {
            log.error("addSessionReplayMaskViewTag: viewTag must not be null or empty");
            return false;
        }

        if (agentConfiguration != null) {
            agentConfiguration.getSessionReplayLocalConfiguration().addMaskViewTag(viewTag);
            return true;
        }

        return false;
    }

    /**
     * Adds a view tag to be explicitly unmasked during session replay.
     * This is useful for excluding specific views from a broader masking rule.
     * <p>
     * Example: addSessionReplayUnmaskViewTag("public_info")
     *
     * @param viewTag The tag value to unmask
     * @return true if the view tag was successfully added to the unmask list
     */
    public static boolean addSessionReplayUnmaskViewTag(String viewTag) {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "addSessionReplayUnmaskViewTag"));

        if (viewTag == null || viewTag.isEmpty()) {
            log.error("addSessionReplayUnmaskViewTag: viewTag must not be null or empty");
            return false;
        }

        if (agentConfiguration != null) {
            agentConfiguration.getSessionReplayLocalConfiguration().addUnmaskViewTag(viewTag);
            return true;
        }

        return false;
    }

    /**
     * Starts or transitions session replay to full recording mode programmatically.
     * This API allows developers to trigger session replay recording on-demand, even if not
     * enabled via configuration sampling.
     * <p>
     * Behavior:
     * - If SessionReplay is disabled in configuration: returns false
     * - If SessionReplay not yet initialized but enabled: initializes in FULL mode
     * - If initialized in ERROR mode: transitions to FULL mode
     * - If already in FULL mode: idempotent, returns true
     * - Sets hasReplay attribute on success
     *
     * @return true if recording is now active in FULL mode, false if disabled in configuration
     */
    public static boolean recordReplay() {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "recordReplay"));

        if (!agentConfiguration.getSessionReplayConfiguration().isEnabled()) {
            log.debug("recordReplay: SessionReplay is not enabled in configuration");
            return false;
        }

        return AndroidAgentImpl.recordReplay();
    }

    /**
     * Stops session replay recording programmatically.
     * This API allows developers to stop session replay collection and immediately send
     * any buffered data.
     * <p>
     * Behavior:
     * - Stops recording regardless of how it was started (via sampling or API)
     * - Immediately triggers a harvest cycle to send buffered data
     * - File is cleared after harvest completes
     * - hasReplay attribute remains true for the session
     *
     * @return true if recording was stopped and harvest triggered, false if already stopped or not recording
     */
    public static boolean pauseReplay() {
        StatsEngine.notice().inc(MetricNames.SUPPORTABILITY_API
                .replace(MetricNames.TAG_NAME, "pauseReplay"));

        if (!agentConfiguration.getSessionReplayConfiguration().isEnabled()) {
            log.debug("pauseReplay: SessionReplay is not enabled in configuration");
            return false;
        }

        try {
            return AndroidAgentImpl.pauseReplay();
        } catch (Exception e) {
            log.error("pauseReplay: Failed to stop recording: " + e.getMessage(), e);
            return false;
        }
    }

}
