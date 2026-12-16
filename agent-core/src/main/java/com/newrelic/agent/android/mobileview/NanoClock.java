/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

/**
 * Monotonic clock source, injectable so tests can control time. (java.util.function is not
 * available on all supported Android API levels.)
 */
interface NanoClock {
    long nanoTime();
}
