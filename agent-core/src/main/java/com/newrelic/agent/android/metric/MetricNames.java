/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.metric;

public class MetricNames {
    // Top-level metric spaces
    public static final String METRIC_ACTIVITY = "Mobile/Activity/";
    public static final String ACTIVITY_NETWORK_METRIC_COUNT_FORMAT = METRIC_ACTIVITY + "Network/<activity>/Count";
    public static final String ACTIVITY_NETWORK_METRIC_TIME_FORMAT = METRIC_ACTIVITY + "Network/<activity>/Time";

    public static final String METRIC_MOBILE = "Mobile/App/";
    public static final String MOBILE_APP_INSTALL = METRIC_MOBILE + "Install";
    public static final String MOBILE_APP_UPGRADE = METRIC_MOBILE + "Upgrade";
    public static final String METRIC_UUID_CREATED = METRIC_MOBILE + "UUID/Created";
    public static final String METRIC_UUID_RECOVERED = METRIC_MOBILE + "UUID/Recovered";
    public static final String METRIC_UUID_OVERRIDDEN = METRIC_MOBILE + "UUID/Overridden";
    public static final String METRIC_UUID_TRUNCATED = METRIC_MOBILE + "UUID/Truncated";

    public static final String METRIC_SESSION = "Session/";
    public static final String SESSION_START = METRIC_SESSION + "Start";
    public static final String SESSION_DURATION = METRIC_SESSION + "Duration";

    public static final String SUPPORTABILITY_EVENTS = "Supportability/Events/";
    public static final String SUPPORTABILITY_EVENT_ADDED = SUPPORTABILITY_EVENTS + "Added";
    public static final String SUPPORTABILITY_EVENT_OVERFLOW = SUPPORTABILITY_EVENTS + "Overflow";
    public static final String SUPPORTABILITY_EVENT_RECORDED = SUPPORTABILITY_EVENTS + "Recorded";
    public static final String SUPPORTABILITY_EVENT_EVICTED = SUPPORTABILITY_EVENTS + "Evicted";
    public static final String SUPPORTABILITY_EVENT_QUEUE_SIZE_EXCEEDED = SUPPORTABILITY_EVENTS + "Queue/Size/Exceeded";
    public static final String SUPPORTABILITY_EVENT_QUEUE_TIME_EXCEEDED = SUPPORTABILITY_EVENTS + "Queue/Time/Exceeded";
    public static final String SUPPORTABILITY_EVENT_SIZE_UNCOMPRESSED = SUPPORTABILITY_EVENTS + "Size/Uncompressed";

    public static final String SUPPORTABILITY_COLLECTOR = "Supportability/AgentHealth/Collector/";
    public static final String SUPPORTABILITY_COLLECTOR_CONNECTION_ERRORS = SUPPORTABILITY_COLLECTOR + "Connection/Errors";
    public static final String SUPPORTABILITY_COLLECTOR_CONNECT = SUPPORTABILITY_COLLECTOR + "Connect";
    public static final String SUPPORTABILITY_COLLECTOR_RESPONSE_ERROR_CODES = SUPPORTABILITY_COLLECTOR + "ResponseErrorCodes/";
    public static final String SUPPORTABILITY_COLLECTOR_HARVEST = SUPPORTABILITY_COLLECTOR + "Harvest";
    public static final String SUPPORTABILITY_COLLECTOR_HARVEST_ERROR_UNKNOWN = SUPPORTABILITY_COLLECTOR + "Harvest/Error/UNKNOWN";
    public static final String SUPPORTABILITY_COLLECTOR_HARVEST_BACKGROUND = SUPPORTABILITY_COLLECTOR + "Harvest/Background";
    public static final String SUPPORTABILITY_COLLECTOR_HARVEST_CONNECT_ERROR = SUPPORTABILITY_COLLECTOR + "Harvest/Connect/Error/";
    public static final String SUPPORTABILITY_COLLECTOR_HARVEST_ERROR_BACKGROUND = SUPPORTABILITY_COLLECTOR + "Harvest/Error/Background/";
    public static final String SUPPORTABILITY_COLLECTOR_HARVEST_ERROR = SUPPORTABILITY_COLLECTOR + "Harvest/Error/";
    public static final String SUPPORTABILITY_COLLECTOR_HARVEST_OFFLINE_STORAGE = SUPPORTABILITY_COLLECTOR + "Harvest/OfflineStorage/";

    public static final String SUPPORTABILITY_AGENT = "Supportability/AgentHealth/";
    public static final String SUPPORTABILITY_AGENT_EXCEPTION = SUPPORTABILITY_AGENT + "{0}/{1}/{2}/{3}";
    public static final String SUPPORTABILITY_TRANS_DROPPED = SUPPORTABILITY_AGENT + "TransactionsDropped";
    public static final String SUPPORTABILITY_TRACES_IGNORED = SUPPORTABILITY_AGENT + "IgnoredTraces";
    public static final String SUPPORTABILITY_TRACES_DROPPED = SUPPORTABILITY_AGENT + "BigActivityTracesDropped";
    public static final String SUPPORTABILITY_TRACES_HEALTHY = SUPPORTABILITY_AGENT + "HealthyActivityTraces";
    public static final String SUPPORTABILITY_TRACES_UNHEALTHY = SUPPORTABILITY_AGENT + "UnhealthyActivityTraces";
    public static final String SUPPORTABILITY_HARVEST_ON_MAIN_THREAD = SUPPORTABILITY_AGENT + "HarvestOnMainThread";
    public static final String SUPPORTABILITY_CONFIGURATION_CHANGED = SUPPORTABILITY_AGENT + "Configuration/Updated";
    public static final String SUPPORTABILITY_PAYLOAD_REMOVED_STALE = SUPPORTABILITY_AGENT + "Payload/Removed/Stale";
    public static final String SUPPORTABILITY_PAYLOAD_EVICTED = SUPPORTABILITY_AGENT + "Payload/Removed/Evicted";
    public static final String SUPPORTABILITY_PAYLOAD_REJECTED_DEVICE_OFFLINE = SUPPORTABILITY_AGENT + "Payload/Offline/Rejected";

    public static final String SUPPORTABILITY_PAYLOAD_CORRUPTED = SUPPORTABILITY_AGENT + "Payload/Corrupted";
    public static final String SUPPORTABILITY_JS_ERROR_EVICTED = SUPPORTABILITY_AGENT + "JSError/Removed/Evicted";
    public static final String SUPPORTABILITY_JS_ERROR_CORRUPTED = SUPPORTABILITY_AGENT + "JSError/Corrupted";
    public static final String SUPPORTABILITY_SESSION_CONTEXT_EVICTED = SUPPORTABILITY_AGENT + "SessionContext/Removed/Evicted";
    public static final String SUPPORTABILITY_SESSION_CONTEXT_CORRUPTED = SUPPORTABILITY_AGENT + "SessionContext/Corrupted";
    public static final String SUPPORTABILITY_SESSION_CONTEXT_MISSING = SUPPORTABILITY_AGENT + "SessionContext/Missing";
    public static final String SUPPORTABILITY_SESSION_REPLAY_RECOVERED = SUPPORTABILITY_AGENT + "SessionReplay/Recovered";
    public static final String SUPPORTABILITY_SESSION_REPLAY_RECOVER_SKIPPED = SUPPORTABILITY_AGENT + "SessionReplay/Recover/Skipped";
    public static final String SUPPORTABILITY_SESSION_REPLAY_RECOVER_STALE = SUPPORTABILITY_AGENT + "SessionReplay/Recover/Stale";
    public static final String SUPPORTABILITY_SESSION_REPLAY_RECOVER_CORRUPT = SUPPORTABILITY_AGENT + "SessionReplay/Recover/Corrupt";
    public static final String SUPPORTABILITY_EVENT_PERSISTENCE_REATTRIBUTED = SUPPORTABILITY_AGENT + "EventPersistence/Reattributed";
    public static final String SUPPORTABILITY_EVENT_PERSISTENCE_MANIFEST_MISSING = SUPPORTABILITY_AGENT + "EventPersistence/ManifestMissing";
    public static final String SUPPORTABILITY_EVENT_PERSISTENCE_DROPPED_APP_UPDATE = SUPPORTABILITY_AGENT + "EventPersistence/DroppedAppUpdate";
    public static final String SUPPORTABILITY_SESSION_INVALID_DURATION = SUPPORTABILITY_AGENT + "Session/InvalidDuration";
    public static final String SUPPORTABILITY_RESPONSE_TIME_INVALID_DURATION = SUPPORTABILITY_AGENT + "Network/Request/ResponseTime/InvalidDuration";

    public static final String SUPPORTABILITY_CRASH = SUPPORTABILITY_AGENT + "Crash/";
    public static final String SUPPORTABILITY_CRASH_RECURSIVE_HANDLER = SUPPORTABILITY_CRASH + "UncaughtExceptionHandler/Recursion";
    public static final String SUPPORTABILITY_CRASH_UNCAUGHT_HANDLER = SUPPORTABILITY_AGENT + "UncaughtExceptionHandler/<name>";
    public static final String SUPPORTABILITY_CRASH_UPLOAD_REJECTED_DEVICE_OFFLINE = SUPPORTABILITY_CRASH + "Offline/Rejected";
    public static final String SUPPORTABILITY_CRASH_UPLOAD_TIME = SUPPORTABILITY_CRASH + "UploadTime";
    public static final String SUPPORTABILITY_CRASH_UPLOAD_TIMEOUT = SUPPORTABILITY_CRASH + "UploadTimeOut";
    public static final String SUPPORTABILITY_CRASH_UPLOAD_THROTTLED = SUPPORTABILITY_CRASH + "UploadThrottled";
    public static final String SUPPORTABILITY_CRASH_FAILED_UPLOAD = SUPPORTABILITY_CRASH + "FailedUpload";
    public static final String SUPPORTABILITY_CRASH_REMOVED_STALE = SUPPORTABILITY_CRASH + "Removed/Stale";
    public static final String SUPPORTABILITY_CRASH_REMOVED_REJECTED = SUPPORTABILITY_CRASH + "Removed/Rejected";
    public static final String SUPPORTABILITY_CRASH_REMOVED_EVICTED = SUPPORTABILITY_CRASH + "Removed/Evicted";
    public static final String SUPPORTABILITY_CRASH_CORRUPTED = SUPPORTABILITY_CRASH + "Corrupted";
    public static final String SUPPORTABILITY_CRASH_SIZE_UNCOMPRESSED = SUPPORTABILITY_CRASH + "Size/Uncompressed";
    public static final String SUPPORTABILITY_CRASH_INVALID_BUILDID = SUPPORTABILITY_CRASH + "InvalidBuildId";

    public static final String SUPPORTABILITY_EVENT_STORE_EVICTED = SUPPORTABILITY_EVENTS + "Store/Removed/Evicted";
    public static final String SUPPORTABILITY_EVENT_STORE_CORRUPTED = SUPPORTABILITY_EVENTS + "Store/Corrupted";

    public static final String SUPPORTABILITY_HEX = SUPPORTABILITY_AGENT + "HEx/";
    public static final String SUPPORTABILITY_HEX_UPLOAD_TIME = SUPPORTABILITY_HEX + "UploadTime";
    public static final String SUPPORTABILITY_HEX_UPLOAD_TIMEOUT = SUPPORTABILITY_HEX + "UploadTimeOut";
    public static final String SUPPORTABILITY_HEX_UPLOAD_THROTTLED = SUPPORTABILITY_HEX + "UploadThrottled";
    public static final String SUPPORTABILITY_HEX_FAILED_UPLOAD = SUPPORTABILITY_HEX + "FailedUpload";

    public static final String SUPPORTABILITY_MOBILE_ANDROID = "Supportability/Mobile/Android/";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_JETPACK_COMPOSE = SUPPORTABILITY_MOBILE_ANDROID + "JetPackCompose";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_HYBRID_PLATFORM_KMP = SUPPORTABILITY_MOBILE_ANDROID + "HybridPlatform/KMP";
    // The agent detected the application framework itself and used it: a hybrid app that sent no framework name
    public static final String SUPPORTABILITY_MOBILE_ANDROID_HYBRID_PLATFORM_DETECTED = SUPPORTABILITY_MOBILE_ANDROID + "HybridPlatform/Detected/<detectedFramework>";
    public static final String SUPPORTABILITY_NDK = SUPPORTABILITY_MOBILE_ANDROID + "NDK/";
    public static final String SUPPORTABILITY_NDK_INIT = SUPPORTABILITY_NDK + "Init";
    public static final String SUPPORTABILITY_NDK_START = SUPPORTABILITY_NDK + "Start";
    public static final String SUPPORTABILITY_NDK_STOP = SUPPORTABILITY_NDK + "Stop";
    public static final String SUPPORTABILITY_NDK_ROOTED_DEVICE = SUPPORTABILITY_NDK + "RootedDevice";
    public static final String SUPPORTABILITY_NDK_REPORTS_CRASH = SUPPORTABILITY_NDK + "Reports/NativeCrash";
    public static final String SUPPORTABILITY_NDK_REPORTS_ANR = SUPPORTABILITY_NDK + "Reports/ANR";
    public static final String SUPPORTABILITY_NDK_REPORTS_EXCEPTION = SUPPORTABILITY_NDK + "Reports/NativeException";
    public static final String SUPPORTABILITY_NDK_REPORTS_FLUSH = SUPPORTABILITY_NDK + "Reports/Flush";

    public static final String SUPPORTABILITY_LOG_REPORTING = SUPPORTABILITY_AGENT + "LogReporting/";
    public static final String SUPPORTABILITY_LOG_REPORTING_INIT = SUPPORTABILITY_LOG_REPORTING + "Init";
    public static final String SUPPORTABILITY_LOG_UPLOAD_TIME = SUPPORTABILITY_LOG_REPORTING + "UploadTime";
    public static final String SUPPORTABILITY_LOG_UPLOAD_TIMEOUT = SUPPORTABILITY_LOG_REPORTING + "UploadTimeOut";
    public static final String SUPPORTABILITY_LOG_UPLOAD_THROTTLED = SUPPORTABILITY_LOG_REPORTING + "UploadThrottled";
    public static final String SUPPORTABILITY_LOG_UPLOAD_REJECTED = SUPPORTABILITY_LOG_REPORTING + "UploadRejected";
    public static final String SUPPORTABILITY_LOG_FAILED_UPLOAD = SUPPORTABILITY_LOG_REPORTING + "FailedUpload";
    public static final String SUPPORTABILITY_LOG_REMOVED_REJECTED = SUPPORTABILITY_LOG_REPORTING + "Removed/Rejected";
    public static final String SUPPORTABILITY_LOG_UNCOMPRESSED = SUPPORTABILITY_LOG_REPORTING + "Size/Uncompressed";
    public static final String SUPPORTABILITY_LOG_EXPIRED = SUPPORTABILITY_LOG_REPORTING + "Expired";
    public static final String SUPPORTABILITY_LOG_SAMPLED = SUPPORTABILITY_LOG_REPORTING + "Sampled/";
    public static final String SUPPORTABILITY_LOG_SAMPLING_OVERRIDE = SUPPORTABILITY_LOG_REPORTING + "SamplingOverride";


    public static final String SUPPORTABILITY_AEI = SUPPORTABILITY_AGENT + "ApplicationExitInfo/";
    public static final String SUPPORTABILITY_AEI_UNSUPPORTED_OS = SUPPORTABILITY_AEI + "unsupportedOS/";
    public static final String SUPPORTABILITY_AEI_EXIT_STATUS = SUPPORTABILITY_AEI + "status/";
    public static final String SUPPORTABILITY_AEI_EXIT_BY_REASON = SUPPORTABILITY_AEI + "reason/";
    public static final String SUPPORTABILITY_AEI_EXIT_BY_IMPORTANCE = SUPPORTABILITY_AEI + "importance/";
    public static final String SUPPORTABILITY_AEI_REMOTE_CONFIG = SUPPORTABILITY_AEI + "remoteConfiguration/";
    public static final String SUPPORTABILITY_AEI_VISITED = SUPPORTABILITY_AEI + "visited";
    public static final String SUPPORTABILITY_AEI_SKIPPED = SUPPORTABILITY_AEI + "skipped";
    public static final String SUPPORTABILITY_AEI_DROPPED = SUPPORTABILITY_AEI + "dropped";
    public static final String SUPPORTABILITY_AEI_UPLOAD_TIME = SUPPORTABILITY_AEI + "UploadTime";
    public static final String SUPPORTABILITY_AEI_FAILED_UPLOAD = SUPPORTABILITY_AEI + "FailedUpload";

    public static final String SUPPORTABILITY_OFFLINE_STORAGE = SUPPORTABILITY_AGENT + "OfflineStorage/";
    public static final String OFFLINE_STORAGE_HANDLED_EXCEPTION_COUNT = SUPPORTABILITY_OFFLINE_STORAGE + "HandledException/Count";
    public static final String OFFLINE_STORAGE_CRASH_COUNT = SUPPORTABILITY_OFFLINE_STORAGE + "Crash/Count";
    public static final String OFFLINE_STORAGE_EVENT_COUNT = SUPPORTABILITY_OFFLINE_STORAGE + "Event/Count";
    public static final String OFFLINE_STORAGE_SESSION_REPLAY_COUNT = SUPPORTABILITY_OFFLINE_STORAGE + "SessionReplay/Count";

    public static final String SUPPORTABILITY_BACKGROUND = SUPPORTABILITY_AGENT + "Background/";
    public static final String BACKGROUND_EVENT_COUNT = SUPPORTABILITY_BACKGROUND + "Event/Count";
    public static final String BACKGROUND_HANDLED_EXCEPTION_COUNT = SUPPORTABILITY_BACKGROUND + "HandledException/Count";
    public static final String BACKGROUND_CRASH_COUNT = SUPPORTABILITY_BACKGROUND + "Crash/Count";

    public static final String SUPPORTABILITY_DATA_TOKEN = SUPPORTABILITY_AGENT + "DataToken/";

    public static final String SUPPORTABILITY_INVALID_DATA_TOKEN = SUPPORTABILITY_DATA_TOKEN + "Invalid";

    public static final String SUPPORTABILITY_API = SUPPORTABILITY_MOBILE_ANDROID + "<framework>/<frameworkVersion>/API/<name>";
    public static final String SUPPORTABILITY_DEPRECATED = SUPPORTABILITY_MOBILE_ANDROID + "<framework>/<frameworkVersion>/API/Deprecated/<name>";

    public static final String METRIC_DATA_USAGE_COLLECTOR = "Collector";
    public static final String SUPPORTABILITY_OUTPUT_BYTES = "Output/Bytes";
    public static final String SUPPORTABILITY_DESTINATION_OUTPUT_BYTES = SUPPORTABILITY_MOBILE_ANDROID + "<framework>/<destination>/" + SUPPORTABILITY_OUTPUT_BYTES;
    public static final String SUPPORTABILITY_SUBDESTINATION_OUTPUT_BYTES = SUPPORTABILITY_MOBILE_ANDROID + "<framework>/<destination>/<subdestination>/" + SUPPORTABILITY_OUTPUT_BYTES;
    public static final String SUPPORTABILITY_MAXPAYLOADSIZELIMIT_ENDPOINT = SUPPORTABILITY_MOBILE_ANDROID + "<framework>/<destination>/MaxPayloadSizeLimit/<subdestination>";

    public static final String SUPPORTABILITY_API_EVENT_BUFFER_SIZE = SUPPORTABILITY_MOBILE_ANDROID + "API/setMaxEventBufferTime";
    public static final String SUPPORTABILITY_API_EVENT_POOL_SIZE = SUPPORTABILITY_MOBILE_ANDROID + "API/setMaxEventPoolSize";

    public static final String SUPPORTABILITY_SESSION_START_COUNT_VALUE_OVERFLOW = SUPPORTABILITY_AGENT + "Session/Start/Count/ValueOverflow";

    public static final String METRIC_APP_LAUNCH = "AppLaunch/";
    public static final String APP_LAUNCH_COLD = METRIC_APP_LAUNCH + "Cold";
    public static final String APP_LAUNCH_HOT = METRIC_APP_LAUNCH + "Hot";

    public static final String TAG_NAME = "<name>";
    public static final String TAG_STATE = "<state>";
    public static final String TAG_FRAMEWORK = "<framework>";
    public static final String TAG_FRAMEWORK_VERSION = "<frameworkVersion>";
    // Unlike <framework>, this is filled in by the caller: StatsEngine.SUPPORTABILITY resolves <framework> from
    // the agent in use, which is not yet the real one while the framework is still being decided at start
    public static final String TAG_DETECTED_FRAMEWORK = "<detectedFramework>";
    public static final String TAG_DESTINATION = "<destination>";
    public static final String TAG_SUBDESTINATION = "<subdestination>";

    public static final String SUPPORTABILITY_SESSION_REPLAY = SUPPORTABILITY_AGENT + "SessionReplay/";
    public static final String SUPPORTABILITY_SESSION_REPLAY_URL_SIZE_LIMIT_EXCEEDED = SUPPORTABILITY_SESSION_REPLAY + "UrlTooLarge";
    public static final String SUPPORTABILITY_SESSION_REPLAY_INIT = SUPPORTABILITY_SESSION_REPLAY + "Init";
    public static final String SUPPORTABILITY_SESSION_REPLAY_UPLOAD_TIME = SUPPORTABILITY_SESSION_REPLAY + "UploadTime";
    public static final String SUPPORTABILITY_SESSION_REPLAY_UPLOAD_TIMEOUT = SUPPORTABILITY_SESSION_REPLAY + "UploadTimeOut";
    public static final String SUPPORTABILITY_SESSION_REPLAY_UPLOAD_THROTTLED = SUPPORTABILITY_SESSION_REPLAY + "UploadThrottled";
    public static final String SUPPORTABILITY_SESSION_REPLAY_UPLOAD_REJECTED = SUPPORTABILITY_SESSION_REPLAY + "UploadRejected";
    public static final String SUPPORTABILITY_SESSION_REPLAY_FAILED_UPLOAD = SUPPORTABILITY_SESSION_REPLAY + "FailedUpload";
    public static final String SUPPORTABILITY_SESSION_REPLAY_UNCOMPRESSED = SUPPORTABILITY_SESSION_REPLAY + "Size/Uncompressed";
    public static final String SUPPORTABILITY_SESSION_REPLAY_SAMPLED = SUPPORTABILITY_SESSION_REPLAY + "Sampled/";
    public static final String SUPPORTABILITY_SESSION_REPLAY_COMPRESSED = SUPPORTABILITY_SESSION_REPLAY + "Size/Compressed";
    public static final String SUPPORTABILITY_SESSION_REPLAY_MODE = SUPPORTABILITY_SESSION_REPLAY + "Mode/";
    public static final String SUPPORTABILITY_SESSION_REPLAY_MODE_TRANSITION = SUPPORTABILITY_SESSION_REPLAY + "ModeTransition/";
    public static final String SUPPORTABILITY_SESSION_REPLAY_OFFLINE_PERSISTED = SUPPORTABILITY_SESSION_REPLAY + "Offline/Persisted";
    public static final String SUPPORTABILITY_SESSION_REPLAY_OFFLINE_FLUSHED = SUPPORTABILITY_SESSION_REPLAY + "Offline/Flushed";
    public static final String SUPPORTABILITY_SESSION_REPLAY_OFFLINE_STALE_DROPPED = SUPPORTABILITY_SESSION_REPLAY + "Offline/StaleDropped";
    public static final String SUPPORTABILITY_SESSION_REPLAY_OFFLINE_EVICTED = SUPPORTABILITY_SESSION_REPLAY + "Offline/Evicted";
    public static final String SUPPORTABILITY_SESSION_REPLAY_OFFLINE_CORRUPTED = SUPPORTABILITY_SESSION_REPLAY + "Offline/Corrupted";
    public static final String SUPPORTABILITY_SESSION_REPLAY_OFFLINE_REJECTED = SUPPORTABILITY_SESSION_REPLAY + "Offline/Rejected";

    //WEBVIEW
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBVIEW = SUPPORTABILITY_MOBILE_ANDROID + "WebView/";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBVIEW_LOAD_URL = SUPPORTABILITY_MOBILE_ANDROID_WEBVIEW + "LoadUrl";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBVIEW_POST_URL= SUPPORTABILITY_MOBILE_ANDROID_WEBVIEW + "PostUrl";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBVIEW_PAGE_FINISHED = SUPPORTABILITY_MOBILE_ANDROID_WEBVIEW + "PageFinished";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBVIEW_BROWSER_AGENT_DETECTED = SUPPORTABILITY_MOBILE_ANDROID_WEBVIEW + "BrowserAgentDetected";

    //WEBSOCKET
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET = SUPPORTABILITY_MOBILE_ANDROID + "WebSocket/";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET_OPEN = SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET + "Open";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET_CLOSE = SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET + "Close";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET_MESSAGE_RECEIVED = SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET + "MessageReceived";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET_FAILED_CONNECTION = SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET + "FailedConnection";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET_CLOSING = SUPPORTABILITY_MOBILE_ANDROID_WEBSOCKET + "Closing";

    //JSError
    public static final String SUPPORTABILITY_JSERROR = SUPPORTABILITY_AGENT + "JSError/";
    public static final String SUPPORTABILITY_JSERROR_UPLOAD_TIME = SUPPORTABILITY_JSERROR + "UploadTime";
    public static final String SUPPORTABILITY_JSERROR_UPLOAD_TIMEOUT = SUPPORTABILITY_JSERROR + "UploadTimeOut";
    public static final String SUPPORTABILITY_JSERROR_UPLOAD_THROTTLED = SUPPORTABILITY_JSERROR + "UploadThrottled";
    public static final String SUPPORTABILITY_JSERROR_FAILED_UPLOAD = SUPPORTABILITY_JSERROR + "FailedUpload";
    //Session Replay
    public static final String SUPPORTABILITY_MOBILE_ANDROID_CONFIG_SESSIONREPLAY = SUPPORTABILITY_MOBILE_ANDROID + "Config/SessionReplay/";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_CONFIG_SESSIONREPLAY_ENABLED = SUPPORTABILITY_MOBILE_ANDROID_CONFIG_SESSIONREPLAY + "Enabled";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_CONFIG_SESSIONREPLAY_SAMPLING_RATE_VALUE = SUPPORTABILITY_MOBILE_ANDROID_CONFIG_SESSIONREPLAY + "SamplingRate/Value";
    public static final String SUPPORTABILITY_MOBILE_ANDROID_CONFIG_SESSIONREPLAY_ERROR_SAMPLING_RATE_VALUE = SUPPORTABILITY_MOBILE_ANDROID_CONFIG_SESSIONREPLAY + "ErrorSamplingRate/Value";

    //Distributed Tracing
    public static final String SUPPORTABILITY_TRACE_CONTEXT_CREATED = "Supportability/TraceContext/Create/Success";
    public static final String SUPPORTABILITY_TRACE_CONTEXT_EXCEPTION = "Supportability/TraceContext/Create/Exception/%s";
}
