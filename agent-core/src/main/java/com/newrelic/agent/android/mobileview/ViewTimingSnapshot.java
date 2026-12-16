/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

/**
 * An immutable copy of the current view's identity and timing origins, taken under the view
 * context's lock. Timing events are emitted from it after the lock is released, so a transition on
 * another thread can never attach a timing to a different view.
 */
public final class ViewTimingSnapshot {
    private static final ViewTimingSnapshot NO_VIEW = new ViewTimingSnapshot(null, null, null, 0L, null, false);

    private final String viewName;
    private final String viewInstanceId;
    private final String previousView;
    private final long appearNs;
    private final Long loadStartNs;
    private final boolean hasCurrentView;

    ViewTimingSnapshot(String viewName, String viewInstanceId, String previousView,
                       long appearNs, Long loadStartNs, boolean hasCurrentView) {
        this.viewName = viewName;
        this.viewInstanceId = viewInstanceId;
        this.previousView = previousView;
        this.appearNs = appearNs;
        this.loadStartNs = loadStartNs;
        this.hasCurrentView = hasCurrentView;
    }

    static ViewTimingSnapshot noView() {
        return NO_VIEW;
    }

    /** @return true while a visit is open: only then is there a zero point to measure from */
    public boolean hasCurrentView() {
        return hasCurrentView;
    }

    public String getViewName() {
        return viewName;
    }

    public String getViewInstanceId() {
        return viewInstanceId;
    }

    public String getPreviousView() {
        return previousView;
    }

    /** System.nanoTime() when the view became visible: the fallback zero point. */
    long getAppearNs() {
        return appearNs;
    }

    /**
     * System.nanoTime() when construction began, only when the producer vouched for it: the zero
     * point the baseline and every customer mark share.
     */
    Long getLoadStartNs() {
        return loadStartNs;
    }
}
