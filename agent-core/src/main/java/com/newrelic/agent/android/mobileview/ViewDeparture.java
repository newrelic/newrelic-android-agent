/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

/** Why an automatic view stopped being visible. */
public enum ViewDeparture {
    /** Not known. A view still open beneath becomes current again at once. */
    UNKNOWN,
    /**
     * Navigated away from: the next screen appears right after. A view still open beneath becomes
     * current again only if nothing else has appeared by then.
     */
    LEAVING
}
