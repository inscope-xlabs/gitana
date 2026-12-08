package com.inscopexlabs.gitana.bbranch.setup

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Standard 2, Stage 5: the store of the repository history is covered without a device.
 *
 * The file store is exercised through its real file system, so that the reading, the
 * writing and the removal of the history are all covered the way they run in the app.
 */
class RepositoryHistoryStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the in memory store keeps the most recently used repository first`() = runTest {
        var now = 0L
        val store = InMemoryRepositoryHistoryStore(clock = { now += 1000L; now })

        store.record("acme/widgets")
        store.record("acme/gadgets")
        store.record("acme/widgets")

        val entries = store.list()
        assertEquals(listOf("acme/widgets", "acme/gadgets"), entries.map { it.repository })
        assertEquals(3000L, store.list().first().lastUsedAtMillis)
    }

    @Test
    fun `the in memory store ignores a blank repository`() = runTest {
        val store = InMemoryRepositoryHistoryStore()

        store.record("   ")

        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `the in memory store removes an entry`() = runTest {
        val store = InMemoryRepositoryHistoryStore()
        store.record("acme/widgets")

        store.delete("acme/widgets")

        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `the in memory store keeps only the newest entries`() = runTest {
        var now = 0L
        val store = InMemoryRepositoryHistoryStore(clock = { ++now }, capacity = 2)

        store.record("acme/one")
        store.record("acme/two")
        store.record("acme/three")

        assertEquals(listOf("acme/three", "acme/two"), store.list().map { it.repository })
    }

    @Test
    fun `the file store reads back what it wrote`() = runTest {
        var now = 0L
        val root = folder.newFolder()
        val store = FileRepositoryHistoryStore(rootDirectory = root, clock = { now += 500L; now })

        store.record("acme/widgets")
        store.record("acme/gadgets")
        store.record("acme/widgets")

        val reloaded = FileRepositoryHistoryStore(rootDirectory = root, clock = { 900L })
        val entries = reloaded.list()
        assertEquals(listOf("acme/widgets", "acme/gadgets"), entries.map { it.repository })
        assertEquals(1500L, entries.first().lastUsedAtMillis)
    }

    @Test
    fun `the file store of an empty folder holds nothing`() = runTest {
        val store = FileRepositoryHistoryStore(rootDirectory = folder.newFolder())

        assertTrue(store.list().isEmpty())
        assertNull(store.list().firstOrNull())
    }

    @Test
    fun `a removal survives the restart of the store`() = runTest {
        val root = folder.newFolder()
        val store = FileRepositoryHistoryStore(rootDirectory = root)
        store.record("acme/widgets")
        store.record("acme/gadgets")

        store.delete("acme/widgets")

        val reloaded = FileRepositoryHistoryStore(rootDirectory = root)
        assertEquals(listOf("acme/gadgets"), reloaded.list().map { it.repository })
    }
}
