/*
 * Copyright (c) 2026-present New Relic Corporation. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.newrelic.agent.android.payload

import com.newrelic.agent.android.AgentConfiguration
import com.newrelic.agent.android.SpyContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Covers the in-memory eviction index in [AbstractFileStore], driven through [FilePayloadStore].
 *
 * Each test builds the index on the first at-cap write, then changes a file's mtime so that an
 * mtime re-sort would pick a different victim than the index does. That is what proves the
 * steady-state at-cap write no longer re-sorts the directory.
 */
@RunWith(RobolectricTestRunner::class)
class AbstractFileStoreEvictionOrderTest {

    private class FixedIdPayload(id: String) : Payload(byteArrayOf(1, 2, 3)) {
        init {
            uuid = id
        }
    }

    private lateinit var store: FilePayloadStore
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        val context = SpyContext().context
        val config = AgentConfiguration().apply { setMaxCachedPayloadCount(3) }
        store = FilePayloadStore(context, config)
        cacheDir = File(context.filesDir, FilePayloadStore.DIR_NAME)
        store.clear()
    }

    @After
    fun tearDown() {
        store.clear()
    }

    private fun put(id: String, mtime: Long? = null) {
        assertTrue(store.store(FixedIdPayload(id)))
        if (mtime != null) {
            touch(id, mtime)
        }
    }

    private fun touch(id: String, mtime: Long) {
        assertTrue(File(cacheDir, id + AbstractFileStore.FILE_SUFFIX).setLastModified(mtime))
    }

    private fun stored(): Set<String> = store.fetchAll().map { it.uuid }.toSet()

    /** a, b, c on disk with ascending mtimes; storing d builds the index [b, c, d] and evicts a. */
    private fun fillToCapAndBuildIndex() {
        put("a", 1000L)
        put("b", 2000L)
        put("c", 3000L)
        put("d")
        assertEquals(setOf("b", "c", "d"), stored())
    }

    @Test
    fun atCapEvictsOldestEntryFirst() {
        fillToCapAndBuildIndex()
        put("e")
        assertEquals(setOf("c", "d", "e"), stored())
    }

    @Test
    fun steadyStateEvictionFollowsIndexOrderNotMtime() {
        fillToCapAndBuildIndex()
        // An mtime sort would now evict "c"; the index still says "b" is oldest
        touch("b", System.currentTimeMillis() + 60_000L)
        put("e")
        assertEquals(setOf("c", "d", "e"), stored())
    }

    @Test
    fun evictsExactlyOneEntryPerAtCapWrite() {
        fillToCapAndBuildIndex()
        put("e")
        put("f")
        assertEquals(3, store.count())
        assertEquals(setOf("d", "e", "f"), stored())
    }

    @Test
    fun overwriteMovesEntryToNewest() {
        fillToCapAndBuildIndex()
        put("b") // existing key: no eviction, but "b" is now the newest
        assertEquals(setOf("b", "c", "d"), stored())
        put("e")
        assertEquals(setOf("b", "d", "e"), stored())
    }

    @Test
    fun deletedEntryIsForgotten() {
        fillToCapAndBuildIndex()
        store.delete(FixedIdPayload("c"))
        put("e") // 2 stored, so nothing should be evicted
        assertEquals(setOf("b", "d", "e"), stored())
        put("f") // at cap again: "b" is oldest
        assertEquals(setOf("d", "e", "f"), stored())
    }

    @Test
    fun clearDropsIndexAndEvictionRebuildsFromDisk() {
        fillToCapAndBuildIndex()
        store.clear()
        assertEquals(0, store.count())

        put("w", 1000L)
        put("x", 2000L)
        put("y", 3000L)
        put("z")
        assertEquals(setOf("x", "y", "z"), stored())
    }

    @Test
    fun corruptFileRemovedByFetchAllIsForgotten() {
        fillToCapAndBuildIndex()
        File(cacheDir, "c" + AbstractFileStore.FILE_SUFFIX).writeText("not json")
        assertEquals(setOf("b", "d"), stored())

        put("e") // 2 stored after the corrupt file was removed, so nothing should be evicted
        assertEquals(setOf("b", "d", "e"), stored())
    }

    @Test
    fun belowCapWritesNeverEvict() {
        put("a", 1000L)
        put("b", 2000L)
        assertEquals(setOf("a", "b"), stored())
    }
}
