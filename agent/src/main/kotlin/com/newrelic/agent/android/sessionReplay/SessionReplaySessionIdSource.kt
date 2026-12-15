/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

/**
 * Reads the id of the session that is current right now. Null or empty means there is none.
 * Called while the notifier's lock is held, and from the ingest thread, so it must not take
 * other locks.
 */
internal fun interface SessionReplaySessionIdSource {
    fun currentSessionId(): String?
}
