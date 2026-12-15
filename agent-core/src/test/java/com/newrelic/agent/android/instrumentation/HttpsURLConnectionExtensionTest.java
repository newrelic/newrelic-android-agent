/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.instrumentation;

import com.newrelic.agent.android.FeatureFlag;
import com.newrelic.agent.android.HttpHeaders;
import com.newrelic.agent.android.distributedtracing.TraceParent;
import com.newrelic.agent.android.distributedtracing.TracePayload;
import com.newrelic.agent.android.distributedtracing.TraceState;
import com.newrelic.agent.android.harvest.HarvestConfiguration;

import org.junit.Assert;
import org.junit.Test;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HttpsURLConnectionExtensionTest {

    final String requestUrl = "https://httpbin.org/status/418";
    final String headerName = "X-Custom-Header-1";

    final String header2Name = "X-Custom-Header-2";

    final String headerValue = "Custom-Value";

    final String header2Value = "Custom-Value-1";

    @Test
    public void testInjectDistributedTracePayload() {
        FeatureFlag.enableFeature(FeatureFlag.DistributedTracing);
        HarvestConfiguration.getDefaultHarvestConfiguration().setAccount_id("12345");
        try {
            URL url = new URL(requestUrl);
            HttpsURLConnection urlConnection = (HttpsURLConnection) url.openConnection();
            final HttpsURLConnectionExtension instrumentedConnection = new HttpsURLConnectionExtension(urlConnection);


            TransactionState transactionState = instrumentedConnection.getTransactionState();
            Assert.assertNotNull(transactionState.getTrace());

            Map<String, List<String>> requestPayload = instrumentedConnection.getRequestProperties();
            Assert.assertFalse(requestPayload.containsKey(TracePayload.TRACE_PAYLOAD_HEADER));
            Assert.assertTrue(requestPayload.containsKey(TraceState.TRACE_STATE_HEADER));
            Assert.assertTrue(requestPayload.containsKey(TraceParent.TRACE_PARENT_HEADER));
            HarvestConfiguration.getDefaultHarvestConfiguration().setAccount_id("");

        } catch (Exception e) {
            Assert.fail(e.getMessage());
        }

        FeatureFlag.disableFeature(FeatureFlag.DistributedTracing);
    }

    @Test
    public void testHeadersCaptureFromRequestForCustomAttribute() {


        List<String> httpHeaders = new ArrayList<>();
        httpHeaders.add(headerName);
        httpHeaders.add(header2Name);
        HttpHeaders.getInstance().addHttpHeadersAsAttributes(httpHeaders);

        try {
            URL url = new URL(requestUrl);
            HttpsURLConnection urlConnection = (HttpsURLConnection) url.openConnection();
            final HttpsURLConnectionExtension instrumentedConnection = new HttpsURLConnectionExtension(urlConnection);
            instrumentedConnection.setRequestProperty(headerName, headerValue);
            instrumentedConnection.setRequestProperty(header2Name, header2Value);
            TransactionState transactionState = instrumentedConnection.getTransactionState();
            Assert.assertNotNull(transactionState.getTrace());

            Assert.assertEquals(2, transactionState.getParams().size());
            Assert.assertTrue(transactionState.getParams().containsKey(headerName));
            Assert.assertTrue(transactionState.getParams().containsKey(header2Name));
        } catch (Exception e) {
            Assert.fail(e.getMessage());
        }

        FeatureFlag.disableFeature(FeatureFlag.DistributedTracing);
    }

    @Test
    public void testHeadersCaptureFromRequestForCustomAttributeWhenNoHeadersToCapture() {

        HttpHeaders.getInstance().removeHttpHeaderAsAttribute(headerName);
        try {
            URL url = new URL(requestUrl);
            HttpsURLConnection urlConnection = (HttpsURLConnection) url.openConnection();
            final HttpURLConnectionExtension instrumentedConnection = new HttpURLConnectionExtension(urlConnection);
            instrumentedConnection.setRequestProperty(headerName, headerValue);
            TransactionState transactionState = instrumentedConnection.getTransactionState();
            Assert.assertNotNull(transactionState.getTrace());

            Assert.assertEquals(0, transactionState.getParams().size());
        } catch (Exception e) {
            Assert.fail(e.getMessage());
        }

        HttpHeaders.getInstance().addHttpHeaderAsAttribute(headerName);

    }

    @Test
    public void setFixedLengthStreamingModeLongShouldBeForwardedToWrappedConnection() throws Exception {
        final HttpsURLConnection mockConnection = mockConnection();
        final HttpsURLConnectionExtension instrumentedConnection = new HttpsURLConnectionExtension(mockConnection);

        // larger than Integer.MAX_VALUE, so it can only be expressed through the long overload
        final long contentLength = Integer.MAX_VALUE + 1024L;
        instrumentedConnection.setFixedLengthStreamingMode(contentLength);

        verify(mockConnection).setFixedLengthStreamingMode(contentLength);
    }

    @Test
    public void setFixedLengthStreamingModeIntShouldBeForwardedToWrappedConnection() throws Exception {
        final HttpsURLConnection mockConnection = mockConnection();
        final HttpsURLConnectionExtension instrumentedConnection = new HttpsURLConnectionExtension(mockConnection);

        instrumentedConnection.setFixedLengthStreamingMode(1234);

        verify(mockConnection).setFixedLengthStreamingMode(1234);
    }

    @Test
    public void setChunkedStreamingModeShouldBeForwardedToWrappedConnection() throws Exception {
        final HttpsURLConnection mockConnection = mockConnection();
        final HttpsURLConnectionExtension instrumentedConnection = new HttpsURLConnectionExtension(mockConnection);

        instrumentedConnection.setChunkedStreamingMode(4096);

        verify(mockConnection).setChunkedStreamingMode(4096);
    }

    private HttpsURLConnection mockConnection() throws Exception {
        final HttpsURLConnection mockConnection = mock(HttpsURLConnection.class);
        when(mockConnection.getURL()).thenReturn(new URL(requestUrl));
        return mockConnection;
    }
}