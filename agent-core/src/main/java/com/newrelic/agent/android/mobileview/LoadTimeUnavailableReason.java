/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

/**
 * The closed set of loadTimeUnavailableReason values (IDD 5.3). New values only by amending the IDD.
 */
public enum LoadTimeUnavailableReason {
    /** No construction start was seen for this visit, or it was more than 600000 ms before the screen appeared. */
    noConstructionObserved,
    /** The view's identity was preserved, so nothing was rebuilt. */
    notRebuilt,
    /** A manual view without a declared load start (capability 9). */
    noLoadStartDeclared
}
