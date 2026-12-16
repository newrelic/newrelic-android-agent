/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.mobileview;

import org.junit.Assert;
import org.junit.Test;

public class ViewNamesTest {

    static class Named {
    }

    @Test
    public void aNamedClassUsesItsSimpleName() {
        Assert.assertEquals("Named", ViewNames.viewNameOf(Named.class));
    }

    @Test
    public void anAnonymousClassFallsBackToItsFullNameSoTheEventIsNeverUnnamed() {
        Object anonymous = new Object() {
        };

        Assert.assertEquals("", anonymous.getClass().getSimpleName());
        Assert.assertEquals(anonymous.getClass().getName(), ViewNames.viewNameOf(anonymous.getClass()));
    }
}
