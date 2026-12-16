/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

/** Derives the viewName and viewClass an automatic producer reports for a screen class. */
public final class ViewNames {
    private ViewNames() {
    }

    /**
     * The simple class name. Anonymous and synthetic classes have an empty simple name, which would
     * leave the event unnamed, so those fall back to the full class name.
     */
    public static String viewNameOf(Class<?> screenClass) {
        final String simpleName = screenClass.getSimpleName();
        return (simpleName == null || simpleName.isEmpty()) ? screenClass.getName() : simpleName;
    }
}
