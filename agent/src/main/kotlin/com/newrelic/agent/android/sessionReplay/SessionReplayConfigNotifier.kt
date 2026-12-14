/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

import android.os.Handler
import android.os.Looper
import com.newrelic.agent.android.logging.AgentLogManager
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executor

/** Reads the mode that is recording right now. Called while the notifier's lock is held. */
internal fun interface SessionReplayModeSource {
    fun currentMode(): SessionReplayMode
}

/**
 * The [SessionReplayConfigListener]s registered through [SessionReplay.addConfigListener], and
 * the [SessionResetListener]s registered through [SessionReplay.addSessionResetListener].
 * One instance lives for the process, so listeners stay registered across sessions and agent
 * restarts.
 *
 * [publish] builds the [SessionReplayConfigMap] from the configuration and the current mode,
 * remembers it as the latest state, and posts one delivery task to [executor], all under [lock].
 * Doing all three under one lock keeps delivery in publish order and makes the last notification
 * carry the final state, even when the harvest thread and the main thread change state at the
 * same time.
 *
 * The first publish that sees a session id other than the one announced last also delivers the
 * session-reset listeners, in the same task and before the config listeners. A reconnect within
 * a session publishes the same id, so it only reaches the config listeners.
 *
 * The map is the snapshot: later harvests update the live configuration in place, and delivery
 * happens later on the main thread.
 */
internal class SessionReplayConfigNotifier @JvmOverloads constructor(
    private val modeSource: SessionReplayModeSource,
    private val executor: Executor,
    private val sessionIdSource: SessionReplaySessionIdSource = SessionReplaySessionIdSource { null },
) {

    private class State(val configuration: Map<String, Any>)

    private val lock = Any()
    private val listeners = CopyOnWriteArraySet<SessionReplayConfigListener>()
    private val resetListeners = CopyOnWriteArraySet<SessionResetListener>()

    /** The latest published state, or null until the agent has resolved something. Guarded by [lock]. */
    private var last: State? = null

    /** The session id whose start was announced last, even if nobody was listening. Guarded by [lock]. */
    private var announcedSessionId: String? = null

    /**
     * @return true if [listener] was not already registered. If a state was published already,
     * [listener] is called once with it, through the same queue as every other notification.
     */
    fun add(listener: SessionReplayConfigListener?): Boolean {
        if (listener == null) return false
        return try {
            synchronized(lock) {
                if (listeners.add(listener)) {
                    try {
                        last?.let { state -> executor.execute { deliver(listener, state) } }
                    } catch (e: Exception) {
                        // the registration stands; only the replay is lost
                        log("could not replay the latest config to a new listener: $e")
                    }
                    true
                } else {
                    false
                }
            }
        } catch (e: Exception) {
            log("could not add config listener: $e")
            false
        }
    }

    /** @return true if [listener] was registered */
    fun remove(listener: SessionReplayConfigListener?): Boolean = listener != null && listeners.remove(listener)

    /**
     * @return true if [listener] was not already registered. Nothing is replayed: a listener that
     * registers after the current session was announced hears the next session's start.
     */
    fun addResetListener(listener: SessionResetListener?): Boolean = listener != null && resetListeners.add(listener)

    /** @return true if [listener] was registered */
    fun removeResetListener(listener: SessionResetListener?): Boolean =
        listener != null && resetListeners.remove(listener)

    /**
     * Records the current state and tells the listeners that are registered right now. A listener
     * that registers after this call hears this state through its replay, not through this
     * delivery, so nobody hears it twice.
     */
    fun publish(configuration: SessionReplayConfiguration) {
        try {
            synchronized(lock) {
                val state = State(SessionReplayConfigMap.create(configuration, modeSource.currentMode()))
                last = state
                // taken before the early return so a session is announced once even to no listeners
                val newSessionId = takeNewSessionId()
                val resetTargets = if (newSessionId != null) resetListeners.toList() else emptyList()
                val targets = listeners.toList()
                if (resetTargets.isEmpty() && targets.isEmpty()) return
                executor.execute {
                    if (newSessionId != null) {
                        resetTargets.forEach { deliverReset(it, newSessionId, state) }
                    }
                    targets.forEach { deliver(it, state) }
                }
            }
        } catch (e: Exception) {
            // publish() runs inside harvester callbacks; nothing may escape into them
            log("could not publish config change: $e")
        }
    }

    /** Forgets every listener, the latest state and the announced session. For tests. */
    fun reset() {
        synchronized(lock) {
            listeners.clear()
            resetListeners.clear()
            last = null
            announcedSessionId = null
        }
    }

    /**
     * The session id to announce, or null when there is none or it was announced already. Records
     * the id it returns. Called with [lock] held. A source that fails only costs the announcement:
     * the configuration is still delivered.
     */
    private fun takeNewSessionId(): String? {
        val sessionId = try {
            sessionIdSource.currentSessionId()
        } catch (e: Exception) {
            log("could not read the session id: $e")
            null
        }
        if (sessionId.isNullOrEmpty() || sessionId == announcedSessionId) return null
        announcedSessionId = sessionId
        return sessionId
    }

    /**
     * A throwing listener must not reach the caller: this runs on the main thread, and the
     * harvester wraps its whole listener loop in one try, so an escaping exception would also
     * skip every harvest listener after ours. [Throwable] is deliberate: a listener built against
     * an older agent can fail with a linkage error, which must not crash the host app either.
     */
    private fun deliver(listener: SessionReplayConfigListener, state: State) {
        if (!listeners.contains(listener)) return
        try {
            listener.onSessionReplayConfigChanged(state.configuration)
        } catch (t: Throwable) {
            AgentLogManager.getAgentLog().error("SessionReplay: config listener ${listener.javaClass.name} failed: $t")
        }
    }

    /** Same isolation as [deliver], for a session-reset listener. */
    private fun deliverReset(listener: SessionResetListener, sessionId: String, state: State) {
        if (!resetListeners.contains(listener)) return
        try {
            listener.onSessionReset(sessionId, state.configuration)
        } catch (t: Throwable) {
            AgentLogManager.getAgentLog().error(
                "SessionReplay: session reset listener ${listener.javaClass.name} failed: $t"
            )
        }
    }

    private fun log(message: String) {
        AgentLogManager.getAgentLog().error("SessionReplay: $message")
    }

    companion object {
        /** An executor that runs work on the main thread, in the order it was posted. */
        @JvmStatic
        fun mainThreadExecutor(): Executor {
            // created on first use so loading SessionReplay never touches Looper
            val handler by lazy(LazyThreadSafetyMode.PUBLICATION) { Handler(Looper.getMainLooper()) }
            return Executor { handler.post(it) }
        }
    }
}
