/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.measurement

import com.newrelic.agent.android.instrumentation.MetricCategory
import com.newrelic.agent.android.measurement.producer.BaseMeasurementProducer
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * NR-656079: [MeasurementEngine.startActivity] registers the per-activity [MeasurementPool] with the
 * root pool on a background thread, while [MeasurementEngine.endActivity] unregisters it on the
 * calling thread. When an activity ends before the registration has run, the pool is registered
 * after it was "removed" and nothing can ever remove it, so it keeps receiving (and retaining) a
 * reference to every measurement the agent produces.
 *
 * These tests use only the public API, so they race the real worker thread rather than stubbing it.
 */
class MeasurementEnginePoolLeakTest {

    @Test
    fun rapidStartAndEndLeavesNoPoolRegisteredWithRoot() {
        val engine = MeasurementEngine()

        churnActivities(engine)
        awaitRegistrationsSettled(engine)

        assertEquals(
            "pools still registered with the root pool after every activity ended",
            0,
            engine.rootMeasurementPool.measurementConsumers.size
        )
    }

    @Test
    fun measurementsAreNotRetainedByPoolsOfEndedActivities() {
        val engine = MeasurementEngine()
        val producer = BaseMeasurementProducer(MeasurementType.Method)
        engine.addMeasurementProducer(producer)

        churnActivities(engine)
        awaitRegistrationsSettled(engine)

        repeat(MEASUREMENTS) {
            producer.produceMeasurement(
                MethodMeasurement("method$it", "scope", 0L, 1L, 1L, MetricCategory.NONE)
            )
        }
        engine.broadcastMeasurements()

        // Draining a pool hands back whatever it has accumulated; a pool that belongs to an ended
        // activity should never have accumulated anything.
        val retained = engine.rootMeasurementPool.measurementConsumers
            .filterIsInstance<MeasurementPool>()
            .sumOf { it.drainMeasurements().size }

        assertEquals("measurements retained by pools of ended activities", 0, retained)
    }

    /**
     * Control: the same engine, but every registration is allowed to finish before the activities
     * end. Removal works in that order, so the leak is the ordering and nothing else.
     */
    @Test
    fun poolsAreRemovedWhenRegistrationCompletesBeforeEnd() {
        val engine = MeasurementEngine()

        val activities = (0 until ACTIVITIES).map { engine.startActivity("activity$it") }
        awaitRegistrationsSettled(engine)
        assertEquals(ACTIVITIES, engine.rootMeasurementPool.measurementConsumers.size)

        activities.forEach { engine.endActivity(it) }

        assertEquals(0, engine.rootMeasurementPool.measurementConsumers.size)
    }

    private fun churnActivities(engine: MeasurementEngine) {
        repeat(ACTIVITIES) {
            val activity = engine.startActivity("activity$it")
            engine.endActivity(activity)
        }
    }

    /**
     * The registrations are fire-and-forget on a cached thread pool that the test can't reach, so
     * wait until the root pool's consumer count stops changing.
     */
    private fun awaitRegistrationsSettled(engine: MeasurementEngine) {
        val deadline = System.currentTimeMillis() + SETTLE_TIMEOUT_MS
        var last = -1
        var stableChecks = 0

        while (stableChecks < STABLE_CHECKS && System.currentTimeMillis() < deadline) {
            Thread.sleep(POLL_MS)
            val size = engine.rootMeasurementPool.measurementConsumers.size
            stableChecks = if (size == last) stableChecks + 1 else 0
            last = size
        }
    }

    private companion object {
        const val ACTIVITIES = 2_000
        const val MEASUREMENTS = 100
        const val SETTLE_TIMEOUT_MS = 10_000L
        const val STABLE_CHECKS = 5
        const val POLL_MS = 50L
    }
}
