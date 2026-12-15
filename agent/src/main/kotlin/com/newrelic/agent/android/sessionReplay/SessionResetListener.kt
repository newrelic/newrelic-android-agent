/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

/**
 * Hears when the agent starts a new session, so a hybrid agent that captures its own replay
 * (the Flutter plugin) can restart its stream: fresh node ids, a Meta and a full snapshot.
 * Register with [SessionReplay.addSessionResetListener]; unregister with
 * [SessionReplay.removeSessionResetListener].
 *
 * Called once per new session, when:
 * - the agent starts;
 * - the app returns from the background into a new session;
 * - the 4-hour session limit starts a new session;
 * - `setUserId` starts a new session;
 * - a new session starts while the app is in the background and its recorder is not started
 *   (the configuration is then the off configuration).
 *
 * Not called when the session continues, including when the agent reconnects within the same
 * session. A same-session reconnect only reaches [SessionReplayConfigListener].
 *
 * Order: a listener is called right before the [SessionReplayConfigListener]s hear the first
 * configuration of that session, from the same main-thread task, so it always sees the
 * session's sampling result and every config notification stays in order.
 *
 * [configuration] is the same immutable map [SessionReplayConfigListener] receives and
 * `NewRelic.getSessionReplayConfiguration()` returns. It describes the new session after
 * sampling.
 *
 * A listener that registers after the current session was announced is not called for it. Read
 * `NewRelic.getSessionReplayConfiguration()` when you start, and listen for later resets.
 *
 * Threading: listeners are called on the main thread. Return quickly. A listener that throws is
 * logged and ignored. Listeners are held for the life of the process, so remove them when the
 * host detaches, and do not capture an Activity. A lambda cannot be removed by a second,
 * identical lambda, so keep a reference to the instance you registered.
 */
fun interface SessionResetListener {

    /**
     * @param sessionId the new session's id
     * @param configuration the resolved configuration and recording mode for the new session
     */
    fun onSessionReset(sessionId: String, configuration: @JvmSuppressWildcards Map<String, Any>)
}
