/*
 * Copyright (c) 2022-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.analytics;

import com.newrelic.agent.android.AgentConfiguration;
import com.newrelic.agent.android.FeatureFlag;
import com.newrelic.agent.android.logging.AgentLog;
import com.newrelic.agent.android.logging.AgentLogManager;
import com.newrelic.agent.android.logging.ConsoleAgentLog;
import com.newrelic.agent.android.metric.MetricNames;
import com.newrelic.agent.android.stats.StatsEngine;
import com.newrelic.agent.android.test.stub.StubAnalyticsAttributeStore;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

@RunWith(JUnit4.class)
public class EventManagerTests implements EventListener {

    private static ConsoleAgentLog log;
    private static AtomicLong seqNo = new AtomicLong(0);
    private static AgentConfiguration agentConfiguration;
    private EventManagerImpl manager = null;
    private AnalyticsValidator validator = new AnalyticsValidator();
    private AnalyticsEventStore eventStore;

    @BeforeClass
    public static void setupClass() {
        log = new ConsoleAgentLog();
        log.setLevel(5);
        AgentLogManager.setAgentLog(log);

        agentConfiguration = new AgentConfiguration();
        agentConfiguration.setEventStore(new TestEventStore());
        agentConfiguration.setEnableAnalyticsEvents(true);
        agentConfiguration.setAnalyticsAttributeStore(new StubAnalyticsAttributeStore());
    }

    @Before
    public void setUp() throws Exception {
        seqNo = new AtomicLong(0);
        manager = Mockito.spy(new TestEventManagerImpl());
        manager.initialize(agentConfiguration);
        manager.setEventListener(this);
        eventStore = agentConfiguration.getEventStore();
    }

    @After
    public void tearDown() throws Exception {
        eventStore.clear();
        manager.shutdown();
    }

    @Test
    public void persistedEventIsStampedButLiveEventIsNot() {
        // Capturing store records the serialized form at store() time (like FileEventStore on disk),
        // so we can assert the persisted snapshot independently of later in-memory mutations.
        final List<String> capturedJson = new ArrayList<String>();
        AnalyticsEventStore capturingStore = new AnalyticsEventStore() {
            @Override public boolean store(AnalyticsEvent e) { capturedJson.add(e.asJsonObject().toString()); return true; }
            @Override public List<AnalyticsEvent> fetchAll() { return new ArrayList<AnalyticsEvent>(); }
            @Override public int count() { return capturedJson.size(); }
            @Override public void clear() { capturedJson.clear(); }
            @Override public void delete(AnalyticsEvent e) { }
            @Override public String getRootPath() { return ""; }
        };

        AgentConfiguration cfg = new AgentConfiguration();
        cfg.setEnableAnalyticsEvents(true);
        cfg.setEventStore(capturingStore);
        cfg.setAnalyticsAttributeStore(new StubAnalyticsAttributeStore());

        EventManagerImpl localManager = new EventManagerImpl();
        localManager.initialize(cfg);

        FeatureFlag.enableFeature(FeatureFlag.EventPersistence);
        AnalyticsEvent event = new CustomEvent("persisted", null);
        localManager.addEvent(event);

        // The persisted (serialized) form carries the origin sessionId...
        Assert.assertEquals(1, capturedJson.size());
        Assert.assertTrue("persisted JSON must carry sessionId",
                capturedJson.get(0).contains(AnalyticsAttribute.SESSION_ID_ATTRIBUTE));
        // ...but the live in-memory event does not — the stamp is stripped after store().
        boolean liveHasSessionId = false;
        for (AnalyticsAttribute a : event.getAttributeSet()) {
            if (AnalyticsAttribute.SESSION_ID_ATTRIBUTE.equals(a.getName())) {
                liveHasSessionId = true;
                break;
            }
        }
        Assert.assertFalse("live event must not keep the inline sessionId", liveHasSessionId);

        localManager.shutdown();
    }

    @Test
    public void reloadedEventIsNotRepersistedAndKeepsOriginSessionId() {
        // A persisted event reloaded on the next launch already carries its origin sessionId and is
        // already on disk: it must NOT be re-stored (no duplicate write), and it must keep its
        // origin sessionId on the in-memory event so the next harvest can re-attribute it.
        final List<String> capturedJson = new ArrayList<String>();
        AnalyticsEventStore capturingStore = new AnalyticsEventStore() {
            @Override public boolean store(AnalyticsEvent e) { capturedJson.add(e.asJsonObject().toString()); return true; }
            @Override public List<AnalyticsEvent> fetchAll() { return new ArrayList<AnalyticsEvent>(); }
            @Override public int count() { return capturedJson.size(); }
            @Override public void clear() { capturedJson.clear(); }
            @Override public void delete(AnalyticsEvent e) { }
            @Override public String getRootPath() { return ""; }
        };

        AgentConfiguration cfg = new AgentConfiguration();
        cfg.setEnableAnalyticsEvents(true);
        cfg.setEventStore(capturingStore);
        cfg.setAnalyticsAttributeStore(new StubAnalyticsAttributeStore());

        EventManagerImpl localManager = new EventManagerImpl();
        localManager.initialize(cfg);

        FeatureFlag.enableFeature(FeatureFlag.EventPersistence);
        AnalyticsEvent reloaded = new CustomEvent("reloaded", null);
        Set<AnalyticsAttribute> origin = new HashSet<AnalyticsAttribute>();
        origin.add(new AnalyticsAttribute(AnalyticsAttribute.SESSION_ID_ATTRIBUTE, "S_OLD", false));
        reloaded.putAttributesUnchecked(origin);

        localManager.addEvent(reloaded);

        // Already on disk → must NOT be re-stored.
        Assert.assertEquals("reloaded event must not be re-persisted", 0, capturedJson.size());
        // Live event keeps its origin sessionId so the next harvest can re-attribute it.
        String liveSessionId = null;
        for (AnalyticsAttribute a : reloaded.getAttributeSet()) {
            if (AnalyticsAttribute.SESSION_ID_ATTRIBUTE.equals(a.getName())) {
                liveSessionId = a.getStringValue();
            }
        }
        Assert.assertEquals("S_OLD", liveSessionId);

        localManager.shutdown();
    }

    @Test
    public void testAddEvent() {
        eventStore.clear();
        Assert.assertEquals("EventQueue initial size should be 0", 0, manager.size());

        manager.addEvent(new CustomEvent("test", null));
        Assert.assertEquals("EventQueue size should be 1", 1, manager.size());

        manager.addEvent(new CustomEvent("test2", null));
        Assert.assertEquals("EventQueue size should be 2", 2, manager.size());

        FeatureFlag.disableFeature(FeatureFlag.EventPersistence);
        eventStore.clear();
        manager.addEvent(new CustomEvent("test", null));
        Assert.assertEquals("No event added to the store", 0, eventStore.fetchAll().size());

        manager.addEvent(new CustomEvent("test2", null));
        Assert.assertEquals("No event added to the store", 0, eventStore.fetchAll().size());

        FeatureFlag.enableFeature(FeatureFlag.EventPersistence);
        eventStore.clear();
        manager.addEvent(new CustomEvent("test", null));
        Assert.assertEquals("No event added to the store", 1, eventStore.fetchAll().size());

        manager.addEvent(new CustomEvent("test2", null));
        Assert.assertEquals("No event added to the store", 2, eventStore.fetchAll().size());

    }

    @Test
    public void testEmpty() {
        eventStore.clear();
        manager.initialize(agentConfiguration);
        manager.addEvent(new CustomEvent("test", null));
        manager.addEvent(new CustomEvent("test2", null));
        Assert.assertEquals("EventQueue initial size should be 2", 2, manager.size());

        manager.empty();
        Assert.assertEquals("EventQueue size should be 0", 0, manager.size());
    }

    @Test
    public void testMaxBufferTime() throws Exception {
        Map<String, AnalyticsAttribute> attrs = new HashMap<String, AnalyticsAttribute>();
        attrs.put(AnalyticsAttribute.EVENT_NAME_ATTRIBUTE, new AnalyticsAttribute(AnalyticsAttribute.EVENT_NAME_ATTRIBUTE, "test"));
        manager.addEvent(new CustomEvent("test"));

        manager.setMaxEventBufferTime(2);
        Assert.assertFalse("Maximum buffer time should not yet be exceeded", manager.isMaxEventBufferTimeExceeded());

        Thread.sleep(1000);
        Assert.assertFalse("Maximum buffer time should not yet be exceeded", manager.isMaxEventBufferTimeExceeded());

        Thread.sleep(1500);
        Assert.assertTrue("Maximum buffer time should be exceeded", manager.isMaxEventBufferTimeExceeded());
    }

    @Test
    public void testIsTransmitRequired() throws Exception {
        final int nDelayInSecs = 3;

        manager.setMaxEventBufferTime(nDelayInSecs);
        Assert.assertFalse("Should not trigger upload until events added", manager.isTransmitRequired());

        manager.addEvent(new CustomEvent("test", null));
        Assert.assertFalse("Should not trigger upload until timeout exceeded", manager.isTransmitRequired());

        Thread.sleep((nDelayInSecs + 1) * 1000);
        Assert.assertTrue("Should trigger upload on timeout", manager.isTransmitRequired());

        // flush the events
        manager.empty();
        Assert.assertFalse("Should not trigger upload once emptied", manager.isTransmitRequired());

        Thread.sleep(nDelayInSecs * 1000);
        Assert.assertFalse("Should not trigger upload after delay", manager.isTransmitRequired());

        // test trigger
        manager.setTransmitRequired();
        Assert.assertTrue("Should trigger on first evaluation", manager.isTransmitRequired());
        Assert.assertFalse("Should not trigger after evaluation", manager.isTransmitRequired());
    }

    @Test
    public void testValidateEventTypeName() throws Exception {
        Assert.assertTrue("Event type should only contain allowable characters", validator.isValidEventType("Alpha: 6 6 6 _ . :"));
        Assert.assertFalse("Should not record event types containing illegal characters", validator.isValidEventType("\t \n \r \b Alpha 6 6 6 : _"));
    }

    @Test
    public void testCountRecorded() {
        eventStore.clear();
        manager.initialize(agentConfiguration);
        Assert.assertEquals(0, manager.size());
        manager.setMaxEventPoolSize(2);
        manager.addEvent(new AnalyticsEvent("test"));
        Assert.assertEquals(1, manager.getEventsRecorded());
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        Assert.assertEquals((double) 2, (double) manager.getEventsRecorded(), 1);
        Assert.assertEquals(2, manager.getEventsDropped() + manager.getEventsEjected());
    }

    @Test
    public void testCountEjected() {
        eventStore.clear();
        Assert.assertEquals(0, manager.size());
        manager.setMaxEventPoolSize(3);
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        Assert.assertEquals((double) 3, (double) manager.getEventsRecorded(), 0);
        Assert.assertEquals(2, manager.getEventsDropped() + manager.getEventsEjected());
    }

    @Test
    public void testGetQueuedEvents() {
        eventStore.clear();
        manager.initialize(agentConfiguration);
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        Collection<AnalyticsEvent> queued = manager.getQueuedEvents();
        Assert.assertEquals(queued.size(), 3);
        Assert.assertEquals(manager.size(), 3);

        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        Assert.assertEquals(queued.size(), 5);
        Assert.assertEquals(manager.size(), 5);

        manager.shutdown();
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        Assert.assertEquals(5, manager.getEventsRecorded());
        Assert.assertEquals(2, manager.getEventsDropped());
    }

    @Test
    public void testGetQueuedEventsSnapshot() {
        eventStore.clear();
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        Collection<AnalyticsEvent> queued = manager.getQueuedEventsSnapshot();
        Assert.assertEquals(queued.size(), 3);
        Assert.assertEquals(manager.size(), 0);

        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        Assert.assertEquals(queued.size(), 3);
        Assert.assertEquals(manager.size(), 2);

        manager.shutdown();
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        Assert.assertEquals(5, manager.getEventsRecorded());
        Assert.assertEquals(2, manager.getEventsDropped());
    }

    @Test
    public void testSubmitAfterShutdown() {
        eventStore.clear();
        manager.initialize(agentConfiguration);
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        Assert.assertEquals(3, manager.getEventsRecorded());
        manager.shutdown();
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        manager.addEvent(new AnalyticsEvent("test"));
        Assert.assertEquals(3, manager.getEventsRecorded());
        Assert.assertEquals(3, manager.getEventsDropped());
    }


    Runnable runnable = new Runnable() {
        @Override
        public void run() {
            HashMap<String, Object> attrs = new HashMap<>();
            attrs.put("seqNo", seqNo.getAndIncrement());
            manager.addEvent(new AnalyticsEvent("test"));
        }
    };

    @Test
    public void testConcurrentEventSubmission() throws InterruptedException {
        eventStore.clear();
        manager.initialize(agentConfiguration);
        final ScheduledExecutorService executor = Executors.newScheduledThreadPool(4);
        final Collection<AnalyticsEvent> snapshot = manager.getQueuedEvents();

        Assert.assertTrue(snapshot.isEmpty());
        manager.setMaxEventPoolSize(567);

        // create some thread chaos
        try {
            executor.scheduleAtFixedRate(runnable, 10, 20, TimeUnit.MILLISECONDS);
            executor.scheduleAtFixedRate(runnable, 7, 27, TimeUnit.MILLISECONDS);
            executor.scheduleAtFixedRate(runnable, 13, 7, TimeUnit.MILLISECONDS);

            // inject the kill pill
            executor.schedule(new Runnable() {
                @Override
                public void run() {
                    manager.shutdown();
                    snapshot.addAll(manager.getQueuedEventsSnapshot());
                }
            }, (long) (Math.random() * 3000), TimeUnit.MILLISECONDS);

            // throw unpooled threads at it
            long count = (long) Math.ceil(Math.random() * 100);
            ArrayList<Thread> threads = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                Thread t = new Thread(runnable);
                threads.add(t);
                t.start();
                Thread.yield();
            }

            // now wait up to 5 seconds
            Thread.sleep(TimeUnit.MILLISECONDS.convert(5, TimeUnit.SECONDS));
            manager.shutdown();

            log.debug("Joining [" + threads.size() + "] threads:");
            for (Thread thread : threads) {
                thread.join();
            }

            executor.shutdown();

            Assert.assertEquals(seqNo.get(), snapshot.size() + manager.getQueuedEvents().size() + manager.getEventsEjected() + manager.getEventsDropped());
            Assert.assertEquals(seqNo.get(), manager.getEventsRecorded() + manager.getEventsDropped());

        } catch (Exception e) {
            Assert.fail(e.getLocalizedMessage());

        } finally {
            executor.awaitTermination(3, TimeUnit.SECONDS);
        }
    }

    @Test
    public void testOldEventHandoff() throws InterruptedException {
        eventStore.clear();
        manager.initialize(agentConfiguration);
        final ScheduledExecutorService executor = Executors.newScheduledThreadPool(8);
        final Collection<AnalyticsEvent> snapshot = manager.getQueuedEvents();
        Assert.assertTrue(snapshot.isEmpty());

        try {
            // create some thread chaos
            executor.scheduleAtFixedRate(runnable, 4, 24, TimeUnit.MILLISECONDS);
            executor.scheduleAtFixedRate(runnable, 7, 17, TimeUnit.MILLISECONDS);
            executor.scheduleAtFixedRate(runnable, 13, 7, TimeUnit.MILLISECONDS);

            // inject the kill pill
            executor.schedule(new Runnable() {
                @Override
                public void run() {
                    snapshot.addAll(manager.getQueuedEvents());
                    manager.empty();
                }
            }, (long) (Math.random() * 2000), TimeUnit.MILLISECONDS);


            // now wait up to 5 seconds
            Thread.sleep(TimeUnit.MILLISECONDS.convert(5, TimeUnit.SECONDS));

            executor.shutdown();
            manager.shutdown();

            Assert.assertNotEquals(seqNo.get(), snapshot.size() + manager.getQueuedEvents().size() + manager.getEventsEjected() + manager.getEventsDropped());

        } catch (Exception e) {
            Assert.fail(e.getLocalizedMessage());

        } finally {
            executor.awaitTermination(3, TimeUnit.SECONDS);
        }
    }

    @Test
    public void testEventTriggerGuards() {
        manager = Mockito.spy(new EventManagerImpl());
        manager.initialize(agentConfiguration);
        manager.setEventListener(this);

        manager.setMaxEventBufferTime(1);
        Assert.assertEquals("Should protect from too low a trigger", manager.getMaxEventBufferTime(), EventManagerImpl.DEFAULT_MIN_EVENT_BUFFER_TIME);
        manager.setMaxEventBufferTime(Integer.MAX_VALUE);
        Assert.assertEquals("Should protect from too high a trigger", manager.getMaxEventBufferTime(), EventManagerImpl.MAX_EVENT_BUFFER_TIME_LIMIT);
        manager.setMaxEventBufferTime(300);
        Assert.assertEquals("Should allow values within range", 300, manager.getMaxEventBufferTime());

        manager.setMaxEventPoolSize(1);
        Assert.assertEquals("Should protect from too small an event buffer", manager.getMaxEventPoolSize(), EventManagerImpl.DEFAULT_MIN_EVENT_BUFFER_SIZE);
        manager.setMaxEventPoolSize(Integer.MAX_VALUE);
        Assert.assertTrue("Should allow (for now) too large an event buffer", manager.getMaxEventPoolSize() > EventManagerImpl.DEFAULT_MAX_EVENT_BUFFER_SIZE);

    }

    @Test
    public void testEventBufferTimeBoundaries() {
        manager = Mockito.spy(new EventManagerImpl());
        manager.initialize(agentConfiguration);

        manager.setMaxEventBufferTime(59);
        Assert.assertEquals(60, manager.getMaxEventBufferTime());
        manager.setMaxEventBufferTime(60);
        Assert.assertEquals(60, manager.getMaxEventBufferTime());
        manager.setMaxEventBufferTime(61);
        Assert.assertEquals(61, manager.getMaxEventBufferTime());
        manager.setMaxEventBufferTime(600);
        Assert.assertEquals(600, manager.getMaxEventBufferTime());
        manager.setMaxEventBufferTime(601);
        Assert.assertEquals(600, manager.getMaxEventBufferTime());
        manager.setMaxEventBufferTime(-1);
        Assert.assertEquals(60, manager.getMaxEventBufferTime());
    }

    @Test
    public void testEventPoolSizeBoundaries() {
        manager = Mockito.spy(new EventManagerImpl());
        manager.initialize(agentConfiguration);

        manager.setMaxEventPoolSize(63);
        Assert.assertEquals(64, manager.getMaxEventPoolSize());
        manager.setMaxEventPoolSize(64);
        Assert.assertEquals(64, manager.getMaxEventPoolSize());
        manager.setMaxEventPoolSize(1000);
        Assert.assertEquals(1000, manager.getMaxEventPoolSize());
        manager.setMaxEventPoolSize(1001);
        Assert.assertEquals("Above 1000 is allowed with a warning", 1001, manager.getMaxEventPoolSize());
    }

    @Test
    public void eventListenerRemainsBetweenAppStates() {
        // presume agent has started
        Assert.assertEquals(this, manager.getListener());

        // set listener
        EventListener listener = new EventTransformAdapter();

        manager.setEventListener(listener);
        Assert.assertEquals(listener, manager.getListener());

        // b/g
        manager.shutdown();
        Assert.assertEquals(listener, manager.getListener());

        // f/g
        manager.initialize(agentConfiguration);
        Assert.assertEquals(listener, manager.getListener());

        // reset
        manager.setEventListener(null);     // reset the listener
        Assert.assertEquals(manager, manager.getListener());
    }

    @Test
    public void setEventListener() {
        // default listener is the manager itself
        Assert.assertEquals(this, manager.getListener());

        // set listener
        EventListener listener = new EventTransformAdapter();

        manager.setEventListener(listener);
        Assert.assertEquals(listener, manager.getListener());

        // replace
        EventTransformAdapter anotherListener = new EventTransformAdapter();
        manager.setEventListener(anotherListener);
        Assert.assertEquals(anotherListener, manager.getListener());

        // reset
        manager.setEventListener(null);
        Assert.assertEquals(manager, manager.getListener());
    }

    @Test
    public void testEventManagerInitWithEvents() {
        eventStore.clear();
        manager.initialize(agentConfiguration);
        eventStore.store(new AnalyticsEvent("event1"));
        eventStore.store(new AnalyticsEvent("event2"));
        Assert.assertEquals(2, eventStore.fetchAll().size());

        manager.initialize(agentConfiguration);
        Assert.assertEquals(2, manager.getQueuedEvents().size());
        Assert.assertEquals(2, manager.getEventsRecorded());
    }

    @Test
    public void testEventManagerInitDoesNotReloadWhenEventPersistenceDisabled() {
        eventStore.clear();
        eventStore.store(new AnalyticsEvent("event1"));
        eventStore.store(new AnalyticsEvent("event2"));
        Assert.assertEquals(2, eventStore.fetchAll().size());

        FeatureFlag.disableFeature(FeatureFlag.EventPersistence);
        try {
            manager.initialize(agentConfiguration);

            Assert.assertEquals("Persisted events must not be resurrected", 0, manager.getQueuedEvents().size());
            Assert.assertEquals("Orphaned persisted events must be cleared", 0, eventStore.fetchAll().size());
        } finally {
            FeatureFlag.enableFeature(FeatureFlag.EventPersistence);
        }
    }

    @Test
    public void testEventManagerInitUsesAsyncStoreHooks() {
        final List<AnalyticsEvent> asyncEvents = new ArrayList<AnalyticsEvent>();
        asyncEvents.add(new AnalyticsEvent("async-event-1"));
        asyncEvents.add(new AnalyticsEvent("async-event-2"));

        final boolean[] syncFetchCalled = {false};
        final boolean[] asyncFetchCalled = {false};
        final boolean[] syncClearCalled = {false};
        final boolean[] asyncClearCalled = {false};

        AnalyticsEventStore asyncStore = new AnalyticsEventStore() {
            @Override
            public boolean store(AnalyticsEvent event) {
                return true;
            }

            @Override
            public List<AnalyticsEvent> fetchAll() {
                syncFetchCalled[0] = true;
                return asyncEvents;
            }

            @Override
            public void fetchAll(LoadCallback callback) {
                asyncFetchCalled[0] = true;
                callback.onLoaded(asyncEvents);
            }

            @Override
            public int count() {
                return asyncEvents.size();
            }

            @Override
            public void clear() {
                syncClearCalled[0] = true;
            }

            @Override
            public void clearAsync() {
                asyncClearCalled[0] = true;
            }

            @Override
            public void delete(AnalyticsEvent event) {
            }

            @Override
            public String getRootPath() {
                return "";
            }
        };

        AgentConfiguration cfg = new AgentConfiguration();
        cfg.setEnableAnalyticsEvents(true);
        cfg.setEventStore(asyncStore);
        cfg.setAnalyticsAttributeStore(new StubAnalyticsAttributeStore());

        EventManagerImpl localManager = new EventManagerImpl();
        FeatureFlag.enableFeature(FeatureFlag.EventPersistence);
        localManager.initialize(cfg);

        Assert.assertTrue("initialize() should invoke fetchAll(LoadCallback)", asyncFetchCalled[0]);
        Assert.assertFalse("initialize() must not invoke synchronous fetchAll() directly", syncFetchCalled[0]);
        Assert.assertEquals(2, localManager.getQueuedEvents().size());

        FeatureFlag.disableFeature(FeatureFlag.EventPersistence);
        try {
            localManager.initialize(cfg);
            Assert.assertTrue("initialize() should invoke clearAsync() when EventPersistence is disabled", asyncClearCalled[0]);
            Assert.assertFalse("initialize() must not invoke synchronous clear() directly", syncClearCalled[0]);
        } finally {
            FeatureFlag.enableFeature(FeatureFlag.EventPersistence);
            localManager.shutdown();
        }
    }

    @Test
    public void fullQueueLogsOneSummaryPerHarvestInsteadOfPerEvent() {
        final List<String> warnings = new ArrayList<String>();
        AgentLogManager.setAgentLog(new AgentLog() {
            @Override public void audit(String message) { }
            @Override public void debug(String message) { }
            @Override public void verbose(String message) { }
            @Override public void info(String message) { }
            @Override public void warn(String message) { warnings.add(message); }
            @Override public void error(String message) { }
            @Override public void error(String message, Throwable cause) { }
            @Override public int getLevel() { return AgentLog.DEBUG; }
            @Override public void setLevel(int level) { }
        });

        try {
            StatsEngine.reset();
            EventManagerImpl smallQueue = new EventManagerImpl(2, 60);
            smallQueue.initialize(agentConfiguration);

            final int overflowing = 5;
            for (int i = 0; i < 2 + overflowing; i++) {
                smallQueue.addEvent(new CustomEvent("event-" + i, null));
            }

            Assert.assertTrue("a full queue must not warn per event: " + warnings, overflowWarnings(warnings).isEmpty());

            // The supportability metrics still count every occurrence
            Assert.assertEquals(overflowing,
                    StatsEngine.get().getStatsMap().get(MetricNames.SUPPORTABILITY_EVENT_OVERFLOW).getCount());
            Assert.assertEquals(overflowing,
                    StatsEngine.get().getStatsMap().get(MetricNames.SUPPORTABILITY_EVENT_EVICTED).getCount());

            // Harvest takes a snapshot of the queue: one summary, then the window resets
            smallQueue.empty();
            List<String> summaries = overflowWarnings(warnings);
            Assert.assertEquals(warnings.toString(), 1, summaries.size());
            Assert.assertTrue(summaries.get(0), summaries.get(0).contains("[" + overflowing + "] events overflowed"));
            Assert.assertTrue(summaries.get(0), summaries.get(0).contains("[" + overflowing + "] were evicted"));

            smallQueue.empty();
            Assert.assertEquals("no new overflow since last harvest, so no new summary", 1, overflowWarnings(warnings).size());

            smallQueue.shutdown();
        } finally {
            AgentLogManager.setAgentLog(log);
        }
    }

    private static List<String> overflowWarnings(List<String> warnings) {
        List<String> matching = new ArrayList<String>();
        for (String warning : warnings) {
            if (warning.contains("overflow") || warning.contains("evicted")) {
                matching.add(warning);
            }
        }
        return matching;
    }

    @Override
    public boolean onEventAdded(AnalyticsEvent eventToBeAdded) {
        return true;
    }

    @Override
    public boolean onEventOverflow(AnalyticsEvent eventToBeAdded) {
        return true;
    }

    @Override
    public boolean onEventEvicted(AnalyticsEvent eventToBeEvicted) {
        return true;
    }

    @Override
    public void onEventQueueSizeExceeded(int currentQueueSize) {
    }

    @Override
    public void onEventQueueTimeExceeded(int maxBufferTimeInSec) {
    }

    @Override
    public void onEventFlush() {
    }

    @Override
    public void onStart(EventManager eventManager) {
    }

    @Override
    public void onShutdown() {
    }

    private class TestEventManagerImpl extends EventManagerImpl {

        @Override
        public void setMaxEventPoolSize(int maxSize) {
            this.maxEventPoolSize = maxSize;
        }

        @Override
        public void setMaxEventBufferTime(int maxBufferTimeInSec) {
            this.maxBufferTimeInSec = maxBufferTimeInSec;
        }
    }
}
