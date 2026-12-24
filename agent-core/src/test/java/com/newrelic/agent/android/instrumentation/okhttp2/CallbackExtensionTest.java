/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.instrumentation.okhttp2;

import com.newrelic.agent.android.FeatureFlag;
import com.newrelic.agent.android.distributedtracing.DistributedTracing;
import com.newrelic.agent.android.distributedtracing.InFlightTraces;
import com.newrelic.agent.android.instrumentation.TransactionState;
import com.newrelic.agent.android.test.mock.Providers;
import com.newrelic.agent.android.test.mock.TestHarvest;
import com.squareup.okhttp.Callback;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.mockito.Mockito;

import java.io.IOException;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static com.newrelic.agent.android.harvest.type.HarvestErrorCodes.NSURLErrorDNSLookupFailed;
import static org.mockito.Mockito.mock;

public class CallbackExtensionTest {

    private TestHarvest testHarvest;
    private TransactionState transactionState;
    private CallbackExtension callbaackExtension;
    private Callback mockCallback;

    @Before
    public void setUp() throws Exception {
        testHarvest = new TestHarvest();
        transactionState = Providers.provideTransactionState();
        mockCallback = mock(Callback.class);
        callbaackExtension = new CallbackExtension(mockCallback, transactionState);
    }

    @After
    public void tearDown() throws Exception {
        testHarvest.shutdownHarvester();
        InFlightTraces.getInstance().reset();
        FeatureFlag.enableFeature(FeatureFlag.DistributedTracing);
    }

    @Test
    public void traceIsInFlightWhileTheAppHandlesAFailureAndEndedAfter() throws Exception {
        FeatureFlag.enableFeature(FeatureFlag.DistributedTracing);
        InFlightTraces.getInstance().reset();
        transactionState.setTrace(DistributedTracing.getInstance().startTrace(transactionState));

        final AtomicReference<Map<String, String>> seen = new AtomicReference<>();
        Mockito.doAnswer(invocation -> {
            seen.set(InFlightTraces.getInstance().currentTraceAttributes());
            return null;
        }).when(mockCallback).onFailure(Mockito.any(), Mockito.any());

        callbaackExtension.onFailure(null, new IOException("Error"));

        Assert.assertTrue(transactionState.isComplete());
        Assert.assertNotNull("The trace must be in flight inside the app callback", seen.get());
        Assert.assertNull("The trace must end once the callback returns", InFlightTraces.getInstance().currentTraceAttributes());
    }

    @Test
    public void error() throws Exception {
        callbaackExtension.error(new UnknownHostException());
        Assert.assertEquals(NSURLErrorDNSLookupFailed, transactionState.getErrorCode());
    }

}