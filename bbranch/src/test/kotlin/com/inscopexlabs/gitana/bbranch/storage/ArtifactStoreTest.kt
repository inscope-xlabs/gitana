package com.inscopexlabs.gitana.bbranch.storage

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * P2.3: task+attempt paths (ART-1), verify-then-rename (ART-2), isolation across attempts.
 */
class ArtifactStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `the file store writes under task and attempt and reads it back`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)

        val artifact = store.save("task-1", "attempt-1", "result.md", "hello".toByteArray())

        assertEquals("result.md", artifact.fileName)
        assertEquals("attempt-1", artifact.attemptId)
        assertEquals(5L, artifact.sizeBytes)
        assertTrue(artifact.localPath.contains("task-1"))
        assertTrue(artifact.localPath.contains("attempt-1"))
        assertEquals("hello", String(store.read("task-1", "attempt-1", "result.md")!!))
    }

    @Test
    fun `the file store reports the digest of the stored bytes`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)
        val bytes = "hello".toByteArray()

        val artifact = store.save("task-1", "attempt-1", "result.md", bytes)

        val expected = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(expected, artifact.sha256)
    }

    @Test
    fun `attempts do not overwrite one another`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)

        store.save("task-1", "attempt-1", "result.md", "one".toByteArray())
        store.save("task-1", "attempt-2", "result.md", "two".toByteArray())

        assertEquals("one", String(store.read("task-1", "attempt-1", "result.md")!!))
        assertEquals("two", String(store.read("task-1", "attempt-2", "result.md")!!))
        assertEquals(1, store.list("task-1", "attempt-1").size)
        assertEquals(2, store.listAllAttempts("task-1").size)
    }

    @Test
    fun `interrupted temp file is not listed and does not become the final artifact`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)
        val attemptDir = File(File(temporaryFolder.root, "task-1"), "attempt-1")
        assertTrue(attemptDir.mkdirs())
        File(attemptDir, "result.md.tmp").writeText("partial")

        assertNull(store.read("task-1", "attempt-1", "result.md"))
        assertTrue(store.list("task-1", "attempt-1").isEmpty())

        val artifact = store.save("task-1", "attempt-1", "result.md", "complete".toByteArray())
        assertEquals("complete", String(store.read("task-1", "attempt-1", "result.md")!!))
        assertFalse(File(attemptDir, "result.md.tmp").exists())
        assertEquals("complete".length.toLong(), artifact.sizeBytes)
    }

    @Test
    fun `the file store removes the artifacts of a task`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)
        store.save("task-1", "attempt-1", "result.md", "one".toByteArray())

        store.clear("task-1")

        assertNull(store.read("task-1", "attempt-1", "result.md"))
        assertTrue(store.listAllAttempts("task-1").isEmpty())
    }

    @Test
    fun `the file store refuses a name that could leave the task folder`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)

        val failure = runCatching {
            store.save("task-1", "attempt-1", "../escaped.md", "x".toByteArray())
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
    }

    @Test
    fun `the in memory store keeps attempts apart`() = runTest {
        val store = InMemoryArtifactStore()

        store.save("task-1", "a1", "result.md", "one".toByteArray())
        store.save("task-1", "a2", "result.md", "two".toByteArray())

        assertEquals("one", String(store.read("task-1", "a1", "result.md")!!))
        assertEquals("two", String(store.read("task-1", "a2", "result.md")!!))
    }
}
