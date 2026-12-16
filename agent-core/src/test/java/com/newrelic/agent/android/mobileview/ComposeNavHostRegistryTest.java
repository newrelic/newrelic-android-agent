/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

import org.junit.Assert;
import org.junit.Test;

public class ComposeNavHostRegistryTest {

    @Test
    public void anActivityIsRegisteredUntilItIsUnregistered() {
        ComposeNavHostRegistry registry = ComposeNavHostRegistry.getInstance();
        Object activity = new Object();

        Assert.assertFalse(registry.isRegistered(activity));
        registry.register(activity);
        Assert.assertTrue(registry.isRegistered(activity));
        registry.unregister(activity);
        Assert.assertFalse(registry.isRegistered(activity));
    }

    @Test
    public void nullIsIgnoredEverywhere() {
        ComposeNavHostRegistry registry = ComposeNavHostRegistry.getInstance();

        registry.register(null);
        registry.unregister(null);
        Assert.assertFalse(registry.isRegistered(null));
    }

    @Test
    public void twoActivitiesAreTrackedIndependently() {
        ComposeNavHostRegistry registry = ComposeNavHostRegistry.getInstance();
        Object a = new Object();
        Object b = new Object();

        registry.register(a);

        Assert.assertTrue(registry.isRegistered(a));
        Assert.assertFalse(registry.isRegistered(b));
        registry.unregister(a);
    }
}
