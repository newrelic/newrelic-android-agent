/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

import com.newrelic.agent.android.FeatureFlag;
import com.newrelic.agent.android.analytics.AnalyticsControllerImpl;
import com.newrelic.agent.android.analytics.AnalyticsEvent;
import com.newrelic.agent.android.analytics.AnalyticsEventCategory;

import java.util.Map;

/**
 * Records the agent-owned MobileView and MobileViewTiming events. It gates on the feature flags
 * here, at the facade level, and hands the event to the controller's internal path, the same gate
 * plus internalRecordEvent approach UserActionFacade uses, so the controller has no Mobile Views
 * methods of its own. Unlike UserActionFacade it is a static utility, not a singleton, so callers
 * cannot be handed a substitute: tests exercise it against the real controller. Both event types
 * are reserved, so recordCustomEvent cannot produce them.
 */
public final class MobileViewEventFacade {
    private MobileViewEventFacade() {
    }

    /**
     * @param attributes MobileView attributes, per IDD 5.3
     * @return true if the event was added to the event pool
     */
    public static boolean recordMobileView(Map<String, Object> attributes) {
        return record(AnalyticsEventCategory.MobileView, AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW, attributes);
    }

    /**
     * @param attributes MobileViewTiming attributes, per IDD 5.8
     * @return true if the event was added to the event pool
     */
    public static boolean recordMobileViewTiming(Map<String, Object> attributes) {
        return record(AnalyticsEventCategory.MobileViewTiming, AnalyticsEvent.EVENT_TYPE_MOBILE_VIEW_TIMING, attributes);
    }

    // Goal 5: with both Mobile Views flags off, nothing is recorded.
    private static boolean record(AnalyticsEventCategory category, String eventType, Map<String, Object> attributes) {
        if (!FeatureFlag.featureEnabled(FeatureFlag.AutomaticMobileViews)
                && !FeatureFlag.featureEnabled(FeatureFlag.ManualMobileViews)) {
            return false;
        }

        return AnalyticsControllerImpl.getInstance().internalRecordEvent(
                AnalyticsEvent.EVENT_NAME_IS_TYPE, category, eventType, attributes);
    }
}
