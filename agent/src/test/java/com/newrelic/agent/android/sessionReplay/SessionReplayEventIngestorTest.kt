/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.sessionReplay

import com.newrelic.agent.android.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

class SessionReplayEventIngestorTest {

    /** Holds posted work until the test drains it, standing in for the ingest thread. */
    private class QueueExecutor : Executor {
        private val queue = java.util.ArrayDeque<Runnable>()

        @Synchronized
        override fun execute(command: Runnable) {
            queue.add(command)
        }

        @Synchronized
        fun size(): Int = queue.size

        fun drain() {
            while (true) {
                val next = synchronized(this) { queue.poll() } ?: return
                next.run()
            }
        }
    }

    private class Sink : SessionReplayIngestSink {
        val appended = mutableListOf<List<String>>()
        var result = true

        override fun append(lines: List<String>): Boolean {
            appended.add(lines)
            return result
        }
    }

    private lateinit var executor: QueueExecutor
    private lateinit var sink: Sink
    private var parseFailures = 0
    private var mode: SessionReplayMode? = SessionReplayMode.FULL
    private var harvesting = false
    private var session: String? = "session-a"
    private lateinit var ingestor: SessionReplayEventIngestor

    @Before
    fun setUp() {
        executor = QueueExecutor()
        sink = Sink()
        parseFailures = 0
        mode = SessionReplayMode.FULL
        harvesting = false
        session = "session-a"
        ingestor = SessionReplayEventIngestor(
            { mode },
            executor,
            sink,
            { harvesting },
            { parseFailures++ },
            { session },
        )
    }

    // ---- gate ----

    @Test
    fun gate_nullAndOffModesAreDisabled() {
        for (closed in listOf(null, SessionReplayMode.OFF)) {
            mode = closed
            assertEquals("mode=$closed", Constants.SessionReplay.INGEST_STATUS_DROPPED_DISABLED, ingestor.record("[]"))
        }
        assertEquals("nothing is queued for a disabled gate", 0, executor.size())
    }

    @Test
    fun gate_errorModeIsAcceptedAndWrittenToTheSink() {
        mode = SessionReplayMode.ERROR

        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record("""[{"type":4,"timestamp":1}]"""))
        executor.drain()

        assertEquals(listOf(listOf("""{"type":4,"timestamp":1}""")), sink.appended)
    }

    @Test
    fun gate_fullModeIsAccepted() {
        mode = SessionReplayMode.FULL
        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record("[]"))
    }

    @Test
    fun gate_disabledWinsOverEmpty() {
        mode = SessionReplayMode.OFF
        assertEquals(Constants.SessionReplay.INGEST_STATUS_DROPPED_DISABLED, ingestor.record(""))
        assertEquals(Constants.SessionReplay.INGEST_STATUS_DROPPED_DISABLED, ingestor.record(null))
    }

    // ---- validation ----

    @Test
    fun emptyNullAndBlankAreInvalid() {
        assertEquals(Constants.SessionReplay.INGEST_STATUS_DROPPED_INVALID, ingestor.record(null))
        assertEquals(Constants.SessionReplay.INGEST_STATUS_DROPPED_INVALID, ingestor.record(""))
        assertEquals(Constants.SessionReplay.INGEST_STATUS_DROPPED_INVALID, ingestor.record("   \n\t"))
        assertEquals(0, executor.size())
    }

    @Test
    fun emptyArrayIsAcceptedAndAppendsNothing() {
        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record("[]"))
        executor.drain()
        assertTrue(sink.appended.isEmpty())
        assertEquals(0, parseFailures)
    }

    @Test
    fun thereIsNoSizeCap() {
        // the reporter's 1 MB limit applies after gzip, at upload time; nothing is capped when a batch comes in
        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record("a".repeat(2_000_000)))
        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record("中".repeat(1_000_000)))
    }

    @Test
    fun wellFormedTextIsAcceptedIncludingSurrogatePairs() {
        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record("""[{"t":"aé中"}]"""))
        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record("[{\"t\":\"😀\"}]"))
    }

    @Test
    fun anUnpairedSurrogateIsNotCheckedAndStillReachesTheSink() {
        // record() does not scan the text; the file writer replaces what it cannot encode
        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record("[{\"type\":4,\"x\":\"\uD83D\"}]"))
        executor.drain()
        assertEquals(1, sink.appended.size)
        assertEquals(0, parseFailures)
    }

    // ---- off the calling thread ----

    @Test
    fun record_doesNotParseOrWriteOnTheCallingThread() {
        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record("not json"))
        assertEquals("a malformed batch is not parsed until the worker runs", 0, parseFailures)

        val status = ingestor.record("""[{"type":4}]""")

        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, status)
        assertTrue("nothing is written until the worker runs", sink.appended.isEmpty())
        assertEquals(2, executor.size())

        executor.drain()
        assertEquals(1, parseFailures)
        assertEquals(1, sink.appended.size)
    }

    @Test
    fun batchesAreAppendedInTheOrderTheyWereRecorded() {
        ingestor.record("""[{"type":4,"n":1}]""")
        ingestor.record("""[{"type":2,"n":2},{"type":3,"n":3}]""")
        executor.drain()

        assertEquals(
            listOf(listOf("""{"type":4,"n":1}"""), listOf("""{"type":2,"n":2}""", """{"type":3,"n":3}""")),
            sink.appended,
        )
    }

    // ---- what is stored ----

    @Test
    fun eventsAreWrittenCompactWithTheirValuesIntact() {
        val meta = """{"type":4,"data":{"href":"https://x","width":1080,"height":1920},"timestamp":1700000000000}"""
        val diff = """{"type":3,"data":{"source":0,"x":1.50},"timestamp":1700000000001}"""
        val spaced = """{ "type" : 3 , "data" : { "source" : 0 } }"""
        val spacedCompact = """{"type":3,"data":{"source":0}}"""
        ingestor.record("[ $meta , $diff , $spaced ]")
        executor.drain()

        assertEquals(listOf(listOf(meta, diff, spacedCompact)), sink.appended)
    }

    @Test
    fun batchesThatAreNotAnArrayOfObjectsAreDroppedWholeAndCounted() {
        for (bad in listOf("not json", """{"a":1}""", "[1,2]", """[{"type":4}, 5]""")) {
            assertEquals("bad=$bad", Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record(bad))
        }
        executor.drain()

        assertTrue("a bad batch writes nothing, not even its good events", sink.appended.isEmpty())
        assertEquals(4, parseFailures)

        ingestor.record("""[{"type":4}]""")
        executor.drain()
        assertEquals("the next good batch still lands", listOf(listOf("""{"type":4}""")), sink.appended)
    }

    @Test
    fun aSinkThatCannotWriteDoesNotBreakTheIngestor() {
        sink.result = false
        ingestor.record("""[{"type":4}]""")
        executor.drain()

        sink.result = true
        ingestor.record("""[{"type":2}]""")
        executor.drain()

        assertEquals(2, sink.appended.size)
        assertEquals(0, parseFailures)
    }

    @Test
    fun anExecutorThatRejectsWorkGivesDisabledAndDoesNotThrow() {
        val rejecting = SessionReplayEventIngestor(
            { SessionReplayMode.FULL },
            Executor { throw java.util.concurrent.RejectedExecutionException("shut down") },
            sink,
            { false },
            { parseFailures++ },
            { "session-a" },
        )

        assertEquals(Constants.SessionReplay.INGEST_STATUS_DROPPED_DISABLED, rejecting.record("[]"))
    }

    // ---- the harvest guard ----

    @Test
    fun batchesThatArriveDuringAHarvestAreHeldUntilItIsFlushed() {
        harvesting = true
        ingestor.record("""[{"type":4,"n":1}]""")
        ingestor.record("""[{"type":2,"n":2}]""")
        executor.drain()

        assertTrue("nothing is written while the harvest reads the file", sink.appended.isEmpty())

        harvesting = false
        ingestor.flushAfterHarvest()
        executor.drain()

        assertEquals(
            "held batches are written in the order they arrived",
            listOf(listOf("""{"type":4,"n":1}"""), listOf("""{"type":2,"n":2}""")),
            sink.appended,
        )
    }

    @Test
    fun aBatchThatArrivesAfterTheHarvestButBeforeTheFlushDoesNotOvertakeHeldBatches() {
        harvesting = true
        ingestor.record("""[{"type":4,"n":1}]""")
        executor.drain()

        // the harvest ends and a new batch is queued before the flush task runs
        harvesting = false
        ingestor.record("""[{"n":2}]""")
        ingestor.flushAfterHarvest()
        ingestor.record("""[{"n":3}]""")
        executor.drain()

        assertEquals(
            listOf(listOf("""{"type":4,"n":1}"""), listOf("""{"n":2}"""), listOf("""{"n":3}""")),
            sink.appended,
        )
    }

    @Test
    fun batchesAreWrittenAtOnceWhenNoHarvestIsRunning() {
        ingestor.record("""[{"type":4,"n":1}]""")
        executor.drain()

        assertEquals(listOf(listOf("""{"type":4,"n":1}""")), sink.appended)
    }

    @Test
    fun flushingWithNothingHeldIsHarmless() {
        ingestor.flushAfterHarvest()
        executor.drain()

        assertTrue(sink.appended.isEmpty())

        ingestor.record("""[{"type":4,"n":1}]""")
        executor.drain()
        assertEquals(1, sink.appended.size)
    }

    @Test
    fun anExecutorThatRejectsTheFlushDoesNotThrow() {
        val rejecting = SessionReplayEventIngestor(
            { SessionReplayMode.FULL },
            Executor { throw java.util.concurrent.RejectedExecutionException("shut down") },
            sink,
            { false },
            { parseFailures++ },
            { "session-a" },
        )

        rejecting.flushAfterHarvest()
    }

    // ---- the Meta gate and the session stamp ----

    private val meta = """{"type":4,"data":{"href":"https://x"},"timestamp":1}"""
    private val fullSnapshot = """{"type":2,"data":{},"timestamp":2}"""
    private val incremental = """{"type":3,"data":{"source":0},"timestamp":3}"""

    @Test
    fun aSessionsFirstBatchWithoutAMetaIsDropped() {
        assertEquals(Constants.SessionReplay.INGEST_STATUS_ACCEPTED, ingestor.record("[$incremental]"))
        executor.drain()

        assertTrue(sink.appended.isEmpty())
        assertEquals("a gated batch is not a parse failure", 0, parseFailures)
    }

    @Test
    fun aBatchWithAMetaIsWrittenWholeAndOpensTheStream() {
        ingestor.record("[$incremental,$meta,$fullSnapshot]")
        executor.drain()

        assertEquals(listOf(listOf(incremental, meta, fullSnapshot)), sink.appended)
    }

    @Test
    fun batchesWithoutAMetaPassOnceTheStreamIsOpen() {
        ingestor.record("[$meta,$fullSnapshot]")
        ingestor.record("[$incremental]")
        executor.drain()

        assertEquals(listOf(listOf(meta, fullSnapshot), listOf(incremental)), sink.appended)
    }

    @Test
    fun aNewSessionClosesTheGateAgain() {
        ingestor.record("[$meta,$fullSnapshot]")
        executor.drain()
        sink.appended.clear()

        session = "session-b"
        ingestor.record("[$incremental]")
        executor.drain()
        assertTrue("the new session has no Meta yet", sink.appended.isEmpty())

        ingestor.record("[$meta,$fullSnapshot]")
        executor.drain()
        assertEquals(listOf(listOf(meta, fullSnapshot)), sink.appended)
    }

    @Test
    fun aBatchStampedWithTheOldSessionIsDroppedEvenWhenItHoldsAMeta() {
        ingestor.record("[$meta,$fullSnapshot]") // stamped session-a
        session = "session-b" // the session resets before the ingest thread gets to it
        executor.drain()

        assertTrue(sink.appended.isEmpty())
    }

    @Test
    fun aLateBatchFromTheOldSessionCannotOpenTheNewSessionsStream() {
        ingestor.record("[$meta,$fullSnapshot]") // session-a, still queued, and it carries a Meta
        session = "session-b"
        ingestor.record("[$incremental]") // session-b, but its stream has no Meta yet
        executor.drain()
        assertTrue(sink.appended.isEmpty())

        ingestor.record("[$meta,$fullSnapshot]")
        executor.drain()
        assertEquals(listOf(listOf(meta, fullSnapshot)), sink.appended)
    }

    @Test
    fun aBatchHeldDuringAHarvestIsDroppedWhenTheSessionChangesBeforeTheFlush() {
        harvesting = true
        ingestor.record("[$meta,$fullSnapshot]") // session-a
        executor.drain()

        session = "session-b"
        harvesting = false
        ingestor.flushAfterHarvest()
        executor.drain()

        assertTrue("the held batch belongs to the old session", sink.appended.isEmpty())
    }

    @Test
    fun aBatchHeldInTheOldSessionDoesNotBlockTheNewSessionsFirstBatch() {
        val oldMeta = """{"type":4,"n":"old"}"""
        val newMeta = """{"type":4,"n":"new"}"""
        harvesting = true
        ingestor.record("[$oldMeta]")
        executor.drain()

        session = "session-b"
        harvesting = false
        ingestor.flushAfterHarvest()
        ingestor.record("[$newMeta]")
        executor.drain()

        assertEquals(listOf(listOf(newMeta)), sink.appended)
    }

    @Test
    fun aBatchHeldDuringAHarvestIsStillWrittenWhenTheSessionIsUnchanged() {
        harvesting = true
        ingestor.record("[$meta,$fullSnapshot]")
        ingestor.record("[$incremental]")
        executor.drain()

        harvesting = false
        ingestor.flushAfterHarvest()
        executor.drain()

        assertEquals(listOf(listOf(meta, fullSnapshot), listOf(incremental)), sink.appended)
    }

    @Test
    fun aSessionIdSourceThatThrowsDropsTheBatchAndDoesNotThrow() {
        val failing = SessionReplayEventIngestor(
            { SessionReplayMode.FULL },
            executor,
            sink,
            { false },
            { parseFailures++ },
            { throw IllegalStateException("id source bug") },
        )

        assertEquals(Constants.SessionReplay.INGEST_STATUS_DROPPED_DISABLED, failing.record("[$meta]"))
        executor.drain()
        assertTrue(sink.appended.isEmpty())
    }

    @Test
    fun aMissingSessionIdDropsEveryBatch() {
        session = null

        ingestor.record("[$meta,$fullSnapshot]")
        executor.drain()

        assertTrue(sink.appended.isEmpty())
    }

    // ---- the production executor ----

    @Test
    fun singleThreadExecutor_runsTasksInOrderOnTheIngestThread() {
        val executor = SessionReplayEventIngestor.singleThreadExecutor()
        val order = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val threadNames = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val done = CountDownLatch(3)

        for (i in 1..3) {
            executor.execute {
                order.add(i)
                threadNames.add(Thread.currentThread().name)
                done.countDown()
            }
        }

        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(1, 2, 3), order)
        assertEquals(setOf("NR_SessionReplayIngest-1"), threadNames)
    }
}
