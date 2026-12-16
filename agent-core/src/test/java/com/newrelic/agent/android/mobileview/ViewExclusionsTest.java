/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

import org.junit.Assert;
import org.junit.Test;

public class ViewExclusionsTest {

    @Test
    public void libraryAndTrampolineScreensAreExcluded() {
        Assert.assertTrue(ViewExclusions.isExcluded("androidx.test.core.app.InstrumentationActivityInvoker$BootstrapActivity"));
        Assert.assertTrue(ViewExclusions.isExcluded("com.google.android.gms.auth.api.signin.internal.SignInHubActivity"));
        Assert.assertTrue(ViewExclusions.isExcluded("com.google.firebase.auth.internal.GenericIdpActivity"));
        Assert.assertTrue(ViewExclusions.isExcluded("androidx.navigation.fragment.NavHostFragment"));
        Assert.assertTrue(ViewExclusions.isExcluded("androidx.compose.ui.tooling.PreviewActivity"));
    }

    @Test
    public void anAppsOwnScreensAreNeverExcluded() {
        Assert.assertFalse(ViewExclusions.isExcluded("com.example.app.MainActivity"));
        Assert.assertFalse("New Relic's own apps are customers too", ViewExclusions.isExcluded("com.newrelic.mobile.HomeActivity"));
        Assert.assertFalse(ViewExclusions.isExcluded("com.newrelic.agent.android.testapp.MainActivity"));
    }

    @Test
    public void anUnnamedClassIsExcluded() {
        Assert.assertTrue(ViewExclusions.isExcluded(null));
        Assert.assertTrue(ViewExclusions.isExcluded(""));
    }
}
