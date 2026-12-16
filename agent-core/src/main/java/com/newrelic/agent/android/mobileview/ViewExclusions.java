/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

/**
 * Containers, system wrappers and library screens that are never reported as views. The list is
 * owned by the agent: there is deliberately no customer opt-out hook for it (IDD 6.1, capability 5
 * is post-GA).
 */
public final class ViewExclusions {
    private static final String[] EXCLUDED_CLASS_PREFIXES = {
            // Library and test scaffolding screens
            "androidx.test.",
            "androidx.compose.ui.tooling.",
            "androidx.fragment.app.",
            "androidx.navigation.",
            // Transparent hub and trampoline activities of Google and Firebase SDKs
            "com.google.android.gms.",
            "com.google.android.play.core.",
            "com.google.firebase.",
            // Debug tooling
            "leakcanary."
    };

    private ViewExclusions() {
    }

    /** @return true if a class with this fully qualified name must not be reported as a view */
    public static boolean isExcluded(String className) {
        if (className == null || className.isEmpty()) {
            return true;
        }
        for (String prefix : EXCLUDED_CLASS_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
