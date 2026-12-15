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

    @Test
    fun `written history file includes schema version 1`() = runTest {
        val root = folder.newFolder()
        val store = FileRepositoryHistoryStore(rootDirectory = root, clock = { 1000L })

        store.record("acme/widgets")

        val file = java.io.File(root, "repositories/history.json")
        val content = file.readText()
        assertTrue(content.contains("\"version\":1"))
        val loaded = store.load()
        assertTrue(loaded is RepositoryHistoryLoad.Success)
        assertEquals(listOf("acme/widgets"), (loaded as RepositoryHistoryLoad.Success).entries.map { it.repository })
    }

    @Test
    fun `legacy history file without version field decodes cleanly as version 1`() = runTest {
        val root = folder.newFolder()
        val dir = java.io.File(root, "repositories").apply { mkdirs() }
        java.io.File(dir, "history.json").writeText(
            """{"repositories":[{"repository":"acme/legacy","last_used_at_millis":42}]}""",
        )
        val store = FileRepositoryHistoryStore(rootDirectory = root)

        val loaded = store.load()
        assertTrue(loaded is RepositoryHistoryLoad.Success)
        assertEquals("acme/legacy", (loaded as RepositoryHistoryLoad.Success).entries.single().repository)
    }

    @Test
    fun `corrupt history file returns Corrupt, throws on list, preserves backup bytes, and avoids duplicate backups`() = runTest {
        val root = folder.newFolder()
        val dir = java.io.File(root, "repositories").apply { mkdirs() }
        val malformed = "{not valid json"
        java.io.File(dir, "history.json").writeText(malformed)
        val store = FileRepositoryHistoryStore(rootDirectory = root, clock = { 777L })

        val firstLoad = store.load()
        assertTrue(firstLoad is RepositoryHistoryLoad.Corrupt)
        val corrupt = firstLoad as RepositoryHistoryLoad.Corrupt
        assertTrue(corrupt.preservedPath != null)
        assertEquals(malformed, java.io.File(corrupt.preservedPath!!).readText())

        // Repeated reads reuse the matching backup instead of spamming duplicates.
        val secondLoad = store.load()
        assertTrue(secondLoad is RepositoryHistoryLoad.Corrupt)
        val backups = dir.listFiles { _, name -> name.startsWith("history.json.corrupt-") }.orEmpty()
        assertEquals(1, backups.size)

        // list() surfaces typed RepositoryHistoryException rather than empty list.
        val listFailure = runCatching { store.list() }.exceptionOrNull()
        assertTrue(listFailure is RepositoryHistoryException)
        assertEquals(RepositoryHistoryErrorKind.CORRUPT, (listFailure as RepositoryHistoryException).kind)
    }

    @Test
    fun `unsupported version is preserved before any subsequent record write`() = runTest {
        val root = folder.newFolder()
        val dir = java.io.File(root, "repositories").apply { mkdirs() }
        val futureJson = """{"version":99,"repositories":[{"repository":"acme/future","last_used_at_millis":1}]}"""
        java.io.File(dir, "history.json").writeText(futureJson)
        val store = FileRepositoryHistoryStore(rootDirectory = root, clock = { 2000L })

        val loaded = store.load()
        assertTrue(loaded is RepositoryHistoryLoad.UnsupportedVersion)
        assertEquals(99, (loaded as RepositoryHistoryLoad.UnsupportedVersion).version)

        store.record("acme/current")

        val backups = dir.listFiles { _, name -> name.startsWith("history.json.unsupported-") }.orEmpty()
        assertEquals(1, backups.size)
        assertEquals(futureJson, backups.single().readText())
        assertEquals(listOf("acme/current"), store.list().map { it.repository })
    }

    @Test
    fun `owner and repo deduplication is case insensitive while retaining latest display casing`() = runTest {
        var now = 0L
        val root = folder.newFolder()
        val store = FileRepositoryHistoryStore(rootDirectory = root, clock = { now += 100L; now })

        store.record("Owner/Repo")
        store.record("other/project")
        store.record("owner/repo")

        val entries = store.list()
        assertEquals(listOf("owner/repo", "other/project"), entries.map { it.repository })
    }

    @Test
    fun `record enforces 20 entry cap and leaves no temporary files behind`() = runTest {
        var now = 0L
        val root = folder.newFolder()
        val store = FileRepositoryHistoryStore(rootDirectory = root, clock = { ++now })

        for (index in 1..25) {
            store.record("acme/repo-$index")
        }

        val entries = store.list()
        assertEquals(20, entries.size)
        assertEquals("acme/repo-25", entries.first().repository)
        assertEquals("acme/repo-6", entries.last().repository)
        val dir = java.io.File(root, "repositories")
        val temps = dir.listFiles { _, name -> name.contains(".tmp") }.orEmpty()
        assertTrue(temps.isEmpty())
    }

    @Test
    fun `delete removes case insensitively and fails closed on corrupt file without erasing it`() = runTest {
        val root = folder.newFolder()
        val store = FileRepositoryHistoryStore(rootDirectory = root)
        store.record("Acme/Widgets")
        store.delete("acme/widgets")
        assertTrue(store.list().isEmpty())

        val historyFile = java.io.File(root, "repositories/history.json")
        historyFile.writeText("{broken")
        val failure = runCatching { store.delete("acme/widgets") }.exceptionOrNull()
        assertTrue(failure is RepositoryHistoryException)
        assertEquals("{broken", historyFile.readText())
    }
}
