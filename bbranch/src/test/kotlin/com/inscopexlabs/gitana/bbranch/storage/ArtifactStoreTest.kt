package com.inscopexlabs.gitana.bbranch.storage

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

/**
 * Standard 2, Stage 5: the artifact archive is covered, because the archive is what
 * permits the deletion of the disposable branch (spec v3, section 10.2).
 */
class ArtifactStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `the file store writes the artifact and reads it back`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)

        val artifact = store.save("task-1", "result.md", "hello".toByteArray())

        assertEquals("result.md", artifact.fileName)
        assertEquals(5L, artifact.sizeBytes)
        assertNotNull(store.read("task-1", "result.md"))
        assertEquals("hello", String(store.read("task-1", "result.md")!!))
    }

    @Test
    fun `the file store reports the digest of the stored bytes`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)
        val bytes = "hello".toByteArray()

        val artifact = store.save("task-1", "result.md", bytes)

        val expected = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(expected, artifact.sha256)
    }

    @Test
    fun `the file store keeps the artifacts of the tasks apart`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)

        store.save("task-1", "result.md", "one".toByteArray())
        store.save("task-2", "result.md", "two".toByteArray())

        assertEquals(1, store.list("task-1").size)
        assertEquals(1, store.list("task-2").size)
        assertEquals("one", String(store.read("task-1", "result.md")!!))
    }

    @Test
    fun `the file store removes the artifacts of a task`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)
        store.save("task-1", "result.md", "one".toByteArray())

        store.clear("task-1")

        assertNull(store.read("task-1", "result.md"))
        assertTrue(store.list("task-1").isEmpty())
    }

    @Test
    fun `the file store refuses a name that could leave the task folder`() = runTest {
        val store = FileArtifactStore(temporaryFolder.root)

        val failure = runCatching { store.save("task-1", "../escaped.md", "x".toByteArray()) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
    }

    @Test
    fun `the in memory store keeps the bytes and the digest`() = runTest {
        val store = InMemoryArtifactStore()

        val artifact = store.save("task-1", "result.md", "hello".toByteArray())

        assertEquals(5L, artifact.sizeBytes)
        assertEquals(64, artifact.sha256.length)
        assertEquals("hello", String(store.read("task-1", "result.md")!!))
    }
}
