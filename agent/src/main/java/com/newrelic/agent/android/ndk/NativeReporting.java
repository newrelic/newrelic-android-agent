/**
 * Copyright 2021-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.ndk;

import android.content.Context;

import com.newrelic.agent.android.Agent;
import com.newrelic.agent.android.AgentConfiguration;
import com.newrelic.agent.android.ApplicationFramework;
import com.newrelic.agent.android.NewRelic;
import com.newrelic.agent.android.agentdata.AgentDataController;
import com.newrelic.agent.android.agentdata.AgentDataReporter;
import com.newrelic.agent.android.analytics.AnalyticsAttribute;
import com.newrelic.agent.android.analytics.AnalyticsControllerImpl;
import com.newrelic.agent.android.crash.CrashReporter;
import com.newrelic.agent.android.harvest.Harvest;
import com.newrelic.agent.android.harvest.HarvestAdapter;
import com.newrelic.agent.android.logging.AgentLog;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.metric.MetricNames;
import com.newrelic.agent.android.sessioncontext.SessionContextStore;
import com.newrelic.agent.android.sessioncontext.SessionManifest;
import com.newrelic.agent.android.stats.StatsEngine;
import com.newrelic.agent.android.util.NamedThreadFactory;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

public class NativeReporting extends HarvestAdapter {
    protected static final AgentLog log = AgentLogManager.getAgentLog();
    protected static AtomicReference<NativeReporting> instance = new AtomicReference<>(null);
    protected static AtomicReference<AgentNDK> agentNdk = new AtomicReference<>(null);

    // Background work for native reporting that must stay off the thread that called
    // NewRelic.start(), currently the root check. One thread at most, so a burst of foreground
    // transitions queues behind the work in flight rather than piling up, and no thread is kept
    // alive once it is done. Raise the maximum pool size here if more work needs to run concurrently.
    static final ThreadPoolExecutor nativeReportingExecutor = new ThreadPoolExecutor(0, 1,
            5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), new NamedThreadFactory("NativeReporting"));

    protected final NativeReportListener nativeReportListener;

    public static NativeReporting getInstance() {
        return instance.get();
    }


    public static NativeReporting initialize(Context context, AgentConfiguration agentConfiguration) {
        instance.compareAndSet(null, new NativeReporting(context, agentConfiguration));
        Harvest.addHarvestListener(instance.get());
        StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_NDK_INIT);
        return instance.get();
    }

    public static void shutdown() {
        if (isInitialized()) {
            Harvest.removeHarvestListener(instance.get());
            instance.get().stop();
        }
        instance.set(null);
    }

    public static boolean isInitialized() {
        if ((instance.get() == null || agentNdk.get() == null)) return false;
        AgentNDK.getInstance();
        return true;
    }

    public static void crashNow(final String message) {
        if (isInitialized()) {
            agentNdk.get().crashNow(message);
        }
    }

    public static boolean isRooted() {
        boolean isRooted = false;
        if (isInitialized()) {
            StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_NDK_ROOTED_DEVICE);
            try {
                isRooted = AgentNDK.getInstance().isRooted();
            } catch (Exception | LinkageError e) {
                // Root detection is best-effort. RootBeer (via AgentNDK) shells out to `mount`
                // and can throw unchecked exceptions on some OEM firmware (NR-641986), and
                // agent-ndk is resolved independently of this agent, so its method
                // descriptors can differ at runtime. Either would otherwise escape start() on
                // the app-state monitor thread and crash the host app, so treat the device as
                // not rooted and carry on.
                log.error("NativeReporting: unable to determine root status: " + e);
            }
        }
        return isRooted;
    }

    protected NativeReporting(Context context, AgentConfiguration agentConfiguration) {
        this.nativeReportListener = new NativeReportListener();
        agentNdk.compareAndSet(null,
                new AgentNDK.Builder(context)
                        .withBuildId(Agent.getBuildId())
                        .withANRMonitor(!agentConfiguration.getApplicationExitConfiguration().isEnabled())
                        .withSessionId(agentConfiguration.getSessionID())
                        .withReportListener(this.nativeReportListener)
                        .withLogger(AgentLogManager.getAgentLog())
                        .build());
    }

    public void start() {
        if (NativeReporting.isInitialized()) {
            try {
                agentNdk.get().start();
                StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_NDK_START);
            } catch (Exception e) {
                log.error(e.toString());
            }
            checkRootedAsync(NativeReporting::isRooted);
        } else {
            log.error("CrashReporter: Must first initialize native module.");
        }
    }

    /**
     * Runs the root check off the calling thread and sets the {@code rootedDevice} attribute when it
     * finds the device rooted. The check constructs RootBeer and shells out to {@code mount}, which
     * took 67-95 ms on the thread that called {@code NewRelic.start()} (NR-667844). Nothing waits on
     * the result, so start() does not either.
     * <p>
     * Anything the check throws is contained here: an uncaught exception on this thread would reach
     * the host app's uncaught exception handler and crash it.
     *
     * @param rootCheck the check to run; {@link #isRooted()} in production
     * @return the pending task, for tests
     */
    static Future<?> checkRootedAsync(final BooleanSupplier rootCheck) {
        try {
            return nativeReportingExecutor.submit(() -> {
                try {
                    if (rootCheck.getAsBoolean()) {
                        NewRelic.setAttribute(AnalyticsAttribute.NATIVE_ROOTED_DEVICE_ATTRIBUTE, true);
                    }
                } catch (Throwable t) {
                    log.error("NativeReporting: root check failed: " + t);
                }
            });
        } catch (RuntimeException e) {
            // e.g. RejectedExecutionException; the attribute is best-effort
            log.error("NativeReporting: unable to schedule root check: " + e);
            return null;
        }
    }

    void stop() {
        if (NativeReporting.isInitialized()) {
            try {
                agentNdk.get().stop();
            } catch (Exception | LinkageError e) {
                // AgentNDK.stop()/nativeStop() have changed return type across agent-ndk
                // releases (void <-> boolean). agent-ndk is a compileOnly dependency whose
                // version the host app resolves independently (often via a dynamic "1.+"
                // range), so the method descriptor this agent was compiled against can differ
                // from the AgentNDK class loaded at runtime. That surfaces here as a
                // NoSuchMethodError (a LinkageError, not an Exception). The return value is
                // unused, so degrade gracefully on shutdown instead of crashing the app.
                log.error(e.toString());
            }
            StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_NDK_STOP);
            agentNdk.set(null);
        }
    }

    @Override
    public void onHarvestStart() {
        agentNdk.get().flushPendingReports();
        StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_NDK_REPORTS_FLUSH);
    }

    /**
     * The platform to report on native crashes, exceptions and ANRs: the app's configured
     * application framework, spelled the same way as the session's platform attribute.
     */
    static String platformAttributeValue() {
        final ApplicationFramework framework = AgentConfiguration.getInstance().getApplicationFramework();

        return (framework != null ? framework : ApplicationFramework.Native).toString();
    }

    static class NativeCrashException extends NativeException {
        public NativeCrashException(String crashAsString) {
            super(crashAsString);
        }
    }

    static class NativeUnhandledException extends NativeException {
        public NativeUnhandledException(String exceptionAsString) {
            super(exceptionAsString);
        }
    }

    static class ANRException extends NativeException {
        public ANRException(String anrAsString) {
            super(anrAsString);
        }
    }

    static class NativeReportListener implements AgentNDKListener {
        @Override
        public boolean onNativeCrash(String crashAsString) {
            StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_NDK_REPORTS_CRASH);

            final AnalyticsControllerImpl analyticsController = AnalyticsControllerImpl.getInstance();
            // A native crash is captured in the crashing session but flushed on the next launch
            // (after the process dies). Attribute it to the session that actually crashed — its
            // sessionId is embedded in the native report ("backtrace.sessionid") — by resolving
            // that session's frozen attributes from the SessionContextStore rather than stamping
            // the current (relaunched) session's attributes.
            final String originSessionId = extractNativeSessionId(crashAsString);
            final boolean fromPriorSession = originSessionId != null
                    && !originSessionId.equals(AgentConfiguration.getInstance().getSessionID());
            final SessionManifest originManifest = fromPriorSession ? lookupSessionManifest(originSessionId) : null;
            final Set<AnalyticsAttribute> sessionAttributes = new HashSet<>(
                    originManifest != null ? originManifest.getAttributes()
                            : analyticsController.getSessionAttributes());

            // sessionDuration (NR-487823): Java crashes record it but NDK crashes did not. Attach
            // the crashed session's elapsed time so MobileCrash carries sessionDuration for NDK too.
            addCrashSessionDuration(sessionAttributes, crashAsString, fromPriorSession, originManifest);

            NativeException exceptionToHandle = new NativeCrashException(crashAsString);

            // A fallback only: AnalyticsAttribute equality is by name and a Set keeps the first of two equal
            // elements, so a platform the crashed session already recorded wins over the configured framework.
            // That is intended: a crash flushed on the next launch keeps the platform of the session that crashed.
            sessionAttributes.add(new AnalyticsAttribute(AnalyticsAttribute.APPLICATION_PLATFORM_ATTRIBUTE, platformAttributeValue()));
            sessionAttributes.add(new AnalyticsAttribute(AnalyticsAttribute.NATIVE_CRASH, true));
            sessionAttributes.add(new AnalyticsAttribute(AnalyticsAttribute.NATIVE_EXCEPTION_MESSAGE_ATTRIBUTE, exceptionToHandle.getNativeStackTrace().getExceptionMessage()));

            if (null != exceptionToHandle.getNativeStackTrace().getCrashedThread()) {
                sessionAttributes.add(new AnalyticsAttribute(AnalyticsAttribute.NATIVE_CRASHING_THREAD_ID_ATTRIBUTE, exceptionToHandle.getNativeStackTrace().getCrashedThread().getThreadId()));
            }

            NativeCrash crash = new NativeCrash(exceptionToHandle,
                    sessionAttributes,
                    analyticsController.getEventManager().getQueuedEvents());

            if (null != CrashReporter.getInstance()) {
                 CrashReporter.getInstance().storeAndReportCrash(crash,true);
                return true;
            } else {
                log.error("Could not report native crash: CrashReporter is disabled.");
            }

            return false;
        }

        @Override
        public boolean onNativeException(String exceptionAsString) {
            StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_NDK_REPORTS_EXCEPTION);

            Map<String, Object> exceptionAttributes = new HashMap<String, Object>() {{
                put(AnalyticsAttribute.APPLICATION_PLATFORM_ATTRIBUTE, platformAttributeValue());
                put(AnalyticsAttribute.UNHANDLED_NATIVE_EXCEPTION, true);
            }};

            NativeException exceptionToHandle = new NativeUnhandledException(exceptionAsString);
            exceptionAttributes.put(AnalyticsAttribute.NATIVE_THREADS_ATTRIBUTE, exceptionToHandle.getNativeStackTrace().getThreads());
            exceptionAttributes.put(AnalyticsAttribute.NATIVE_EXCEPTION_MESSAGE_ATTRIBUTE, exceptionToHandle.getNativeStackTrace().getExceptionMessage());

            if (null != exceptionToHandle.getNativeStackTrace().getCrashedThread()) {
                exceptionAttributes.put(AnalyticsAttribute.NATIVE_CRASHING_THREAD_ID_ATTRIBUTE, exceptionToHandle.getNativeStackTrace().getCrashedThread().getThreadId());
            }

            if (null != AgentDataReporter.getInstance()) {
                return AgentDataController.sendAgentData(exceptionToHandle, exceptionAttributes);
            } else {
                log.error("Could not report native exception: AgentDataReporter is disabled.");
            }

            return false;
        }

        @Override
        public boolean onApplicationNotResponding(String anrAsString) {
            StatsEngine.SUPPORTABILITY.inc(MetricNames.SUPPORTABILITY_NDK_REPORTS_ANR);

            Map<String, Object> exceptionAttributes = new HashMap<String, Object>() {{
                put(AnalyticsAttribute.APPLICATION_PLATFORM_ATTRIBUTE, platformAttributeValue());
                put(AnalyticsAttribute.ANR, true);
            }};

            NativeException exceptionToHandle = new ANRException(anrAsString);
            exceptionAttributes.put("nativeThreads", exceptionToHandle.getNativeStackTrace().getThreads());
            exceptionAttributes.put("exceptionMessage", exceptionToHandle.getNativeStackTrace().getExceptionMessage());

            if (null != exceptionToHandle.getNativeStackTrace().getCrashedThread()) {
                exceptionAttributes.put("crashingThreadId", exceptionToHandle.getNativeStackTrace().getCrashedThread().getThreadId());
            }

            if (null != AgentDataReporter.getInstance()) {
                return AgentDataController.sendAgentData(exceptionToHandle, exceptionAttributes);
            } else {
                log.error("Could not report native exception: AgentDataReporter is disabled.");
            }

            return false;
        }

        /**
         * Look up the manifest of the prior session that produced a native crash. Returns null (and
         * logs) when none is stored — e.g. the session crashed before its first harvest — in which
         * case the caller falls back to the current session's attributes.
         */
        private SessionManifest lookupSessionManifest(String originSessionId) {
            final SessionContextStore store = AgentConfiguration.getInstance().getSessionContextStore();
            final SessionManifest manifest = (store != null) ? store.get(originSessionId) : null;
            if (manifest == null) {
                log.warn("NativeReporting: no session manifest for crash origin [" + originSessionId
                        + "]; using current session attributes");
            }
            return manifest;
        }

        /**
         * Attach {@code sessionDuration} (seconds) to a native crash. For a crash reported within the
         * current session, the live session duration applies. For one recovered from a prior session,
         * derive it from the native crash timestamp ({@code backtrace.timestamp}, epoch seconds) minus
         * that session's start ({@link SessionManifest#getSessionStartMs()}, epoch ms). No-op when it
         * cannot be determined (e.g. prior session with no manifest), so the crash still reports.
         */
        private void addCrashSessionDuration(Set<AnalyticsAttribute> sessionAttributes, String crashAsString,
                                             boolean fromPriorSession, SessionManifest originManifest) {
            float durationSec = -1f;
            if (!fromPriorSession) {
                final long ms = Harvest.getMillisSinceStart();
                if (ms != Harvest.INVALID_SESSION_DURATION) {
                    durationSec = ms / 1000.0f;
                }
            } else if (originManifest != null && originManifest.getSessionStartMs() > 0L) {
                final long crashSec = extractNativeTimestampSec(crashAsString);
                if (crashSec > 0L) {
                    // Subtract as longs (ms) before converting to float seconds. Subtracting at
                    // epoch scale (~1.7e9) in float arithmetic would lose precision — a 32-bit
                    // float's resolution there is ~128, so short durations would round to 0.
                    final long durationMs = (crashSec * 1000L) - originManifest.getSessionStartMs();
                    if (durationMs >= 0L) {
                        durationSec = durationMs / 1000.0f;
                    }
                }
            }
            if (durationSec >= 0f) {
                sessionAttributes.add(new AnalyticsAttribute(
                        AnalyticsAttribute.SESSION_DURATION_ATTRIBUTE, durationSec));
            }
        }

        /** @return the crash time from a native report ({@code backtrace.timestamp}, epoch seconds), or 0. */
        private long extractNativeTimestampSec(String crashAsString) {
            try {
                return new JSONObject(crashAsString).getJSONObject("backtrace").optLong("timestamp", 0L);
            } catch (Exception e) {
                return 0L;
            }
        }

        /** @return the originating sessionId from a native crash report ({@code backtrace.sessionid}), or null. */
        private String extractNativeSessionId(String crashAsString) {
            try {
                final String sessionId = new JSONObject(crashAsString)
                        .getJSONObject("backtrace")
                        .optString("sessionid", null);
                return (sessionId == null || sessionId.isEmpty()) ? null : sessionId;
            } catch (Exception e) {
                log.warn("NativeReporting: could not read sessionid from native report: " + e);
                return null;
            }
        }

    }
}