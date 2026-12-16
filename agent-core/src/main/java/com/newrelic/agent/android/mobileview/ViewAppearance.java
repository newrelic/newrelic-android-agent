/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * What a producer reports when a view becomes visible. The producer never supplies the
 * viewInstanceId (the context assigns it) or the referrer (the context owns it).
 */
public final class ViewAppearance {
    final String viewName;
    final String viewClass;
    final UiFramework uiFramework;
    final Map<String, Object> attributes;
    final Long loadStartNanos;
    final LoadTimeUnavailableReason loadTimeUnavailableReason;
    final boolean reopenOnForeground;

    private ViewAppearance(Builder builder) {
        this.viewName = builder.viewName;
        this.viewClass = builder.viewClass;
        this.uiFramework = builder.uiFramework;
        this.attributes = builder.attributes.isEmpty()
                ? Collections.<String, Object>emptyMap() : new HashMap<>(builder.attributes);
        this.loadStartNanos = builder.loadStartNanos;
        this.loadTimeUnavailableReason = builder.loadTimeUnavailableReason;
        this.reopenOnForeground = builder.reopenOnForeground;
    }

    public static Builder builder(String viewName) {
        return new Builder(viewName);
    }

    public static final class Builder {
        private final String viewName;
        private String viewClass;
        private UiFramework uiFramework;
        private final Map<String, Object> attributes = new HashMap<>();
        private Long loadStartNanos;
        private LoadTimeUnavailableReason loadTimeUnavailableReason;
        private boolean reopenOnForeground;

        private Builder(String viewName) {
            this.viewName = viewName;
        }

        /** Platform-native class or type name. Defaults to the view name when empty. */
        public Builder viewClass(String viewClass) {
            this.viewClass = viewClass;
            return this;
        }

        /** Null or an unrecognized value reports Manual. */
        public Builder uiFramework(UiFramework uiFramework) {
            this.uiFramework = uiFramework;
            return this;
        }

        /** Customer attributes. They can never overwrite a schema attribute. */
        public Builder attributes(Map<String, Object> attributes) {
            if (attributes != null) {
                this.attributes.putAll(attributes);
            }
            return this;
        }

        /**
         * System.nanoTime() at which construction of this view began. Only supply it when this
         * specific instance's construction was observed.
         */
        public Builder loadStartNanos(long loadStartNanos) {
            this.loadStartNanos = loadStartNanos;
            return this;
        }

        /** Why there is no load start, when the producer knows. Defaults to noConstructionObserved. */
        public Builder loadTimeUnavailableReason(LoadTimeUnavailableReason reason) {
            this.loadTimeUnavailableReason = reason;
            return this;
        }

        /**
         * True for a producer that does not see the app returning to the foreground itself, so the
         * context re-opens this view then. False for manual views, and for producers whose own
         * resume callback reports the view again (re-opening would double-count the visit).
         */
        public Builder reopenOnForeground(boolean reopenOnForeground) {
            this.reopenOnForeground = reopenOnForeground;
            return this;
        }

        public ViewAppearance build() {
            return new ViewAppearance(this);
        }
    }
}
