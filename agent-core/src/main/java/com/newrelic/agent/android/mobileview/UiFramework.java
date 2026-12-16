/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

/**
 * The closed set of uiFramework values (IDD 5.3). Values are added by IDD amendment and never renamed.
 */
public enum UiFramework {
    AndroidActivity("AndroidActivity"),
    AndroidFragment("AndroidFragment"),
    Compose("Compose"),
    Manual("Manual");

    private final String wireValue;

    UiFramework(String wireValue) {
        this.wireValue = wireValue;
    }

    public String getWireValue() {
        return wireValue;
    }

    /**
     * @return the matching framework, or null when the value is not in the closed set
     */
    public static UiFramework fromWireValue(String value) {
        for (UiFramework framework : values()) {
            if (framework.wireValue.equals(value)) {
                return framework;
            }
        }
        return null;
    }
}
