/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android;

import com.newrelic.agent.android.api.common.TransactionData;
import com.newrelic.agent.android.harvest.ApplicationInformation;
import com.newrelic.agent.android.harvest.DeviceInformation;
import com.newrelic.agent.android.harvest.EnvironmentInformation;
import com.newrelic.agent.android.util.Decoder;
import com.newrelic.agent.android.util.Encoder;

import java.util.List;
import java.util.Map;

public interface AgentImpl {
    /**
     * Receives the process memory usage, in MB, once it has been sampled.
     */
    interface MemorySampleCallback {
        void onMemorySample(double memoryUsageMb);
    }

    void addTransactionData(TransactionData transactionData);
    List<TransactionData> getAndClearTransactionData();
    void mergeTransactionData(List<TransactionData> transactionDataList);

    String getCrossProcessId();
    int getCurrentProcessId();
    int getStackTraceLimit();
    int getResponseBodyLimit();
	
    void start();
    void stop();
	
    void disable();
    boolean isDisabled();

    String getNetworkCarrier();
    String getNetworkWanType();
	
    void setLocation(String countryCode, String adminRegion);

    Encoder getEncoder();

    Decoder getDecoder();

    DeviceInformation getDeviceInformation();

    ApplicationInformation getApplicationInformation();

    EnvironmentInformation getEnvironmentInformation();

    /**
     * Samples process memory off the calling thread and reports it to the callback, which runs on
     * the sampling thread. The callback is not invoked if no valid sample could be taken.
     */
    void sampleMemoryAsync(MemorySampleCallback callback);

    boolean updateSavedConnectInformation();

    long getSessionDurationMillis();

    boolean hasReachableNetworkConnection(String reachableHost);

    boolean isInstantApp();

    void persistHarvestDataToDisk(String data);

    Map<String, String> getAllOfflineData();
}
