/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

/**
 * An immutable, internally consistent snapshot of the current and previous view, taken under the
 * view context's lock.
 */
public final class ViewReferrer {
    private final String currentView;
    private final String currentViewInstanceId;
    private final String previousView;
    private final String previousViewInstanceId;

    ViewReferrer(String currentView, String currentViewInstanceId, String previousView, String previousViewInstanceId) {
        this.currentView = currentView;
        this.currentViewInstanceId = currentViewInstanceId;
        this.previousView = previousView;
        this.previousViewInstanceId = previousViewInstanceId;
    }

    /** @return the visible view's name, or null when no visit is open */
    public String getCurrentView() {
        return currentView;
    }

    public String getCurrentViewInstanceId() {
        return currentViewInstanceId;
    }

    /** @return the screen navigated from, or null when unknown */
    public String getPreviousView() {
        return previousView;
    }

    public String getPreviousViewInstanceId() {
        return previousViewInstanceId;
    }
}
