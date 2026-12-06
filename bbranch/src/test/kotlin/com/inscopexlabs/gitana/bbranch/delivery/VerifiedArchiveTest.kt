package com.inscopexlabs.gitana.bbranch.delivery

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Standard 2, Stage 5: the archive and its manifest are covered, because the archive is
 * the proof that the files are on the device.
 */
class VerifiedArchiveTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the archive holds the files and the manifest`() = runTest {
        val archive = VerifiedArchive(folder.root)

        val result = archive.archive(
            taskId = "task-1",
            executionId = "exec-1",
            files = mapOf("src/main/kotlin/Hello.kt" to "fun main() {}\n".toByteArray()),
            mediaTypes = mapOf("src/main/kotlin/Hello.kt" to "text/x-kotlin"),
            validation = mapOf("src/main/kotlin/Hello.kt" to "passed"),
        )

        assertEquals(1, result.manifest.size)
        assertEquals("src/main/kotlin/Hello.kt", result.manifest[0].path)
        assertEquals("text/x-kotlin", result.manifest[0].mediaType)
        assertEquals("exec-1", result.manifest[0].executionId)
        assertEquals("passed", result.manifest[0].validation)
        assertTrue(result.manifest[0].sha256.isNotEmpty())
        assertTrue(result.manifest[0].archiveLocation.isNotEmpty())
    }

    @Test
    fun `the manifest holds the fields of the specification`() = runTest {
        val archive = VerifiedArchive(folder.root)
        val result = archive.archive(
            taskId = "task-1",
            executionId = "exec-1",
            files = mapOf("src/main/kotlin/Hello.kt" to "fun main() {}\n".toByteArray()),
            mediaTypes = emptyMap(),
            validation = emptyMap(),
        )

        val text = java.io.File(result.location, "manifest.json").readText()
        val entries = ArtifactManifest.parse(text)

        assertEquals(1, entries.size)
        assertTrue(text.contains("artifact_id"))
        assertTrue(text.contains("size_bytes"))
        assertTrue(text.contains("sha256"))
        assertTrue(text.contains("execution_id"))
        assertTrue(text.contains("validation"))
        assertTrue(text.contains("archive_location"))
        assertTrue(text.contains("archive_status"))
        assertEquals(result.manifest[0].sha256, entries[0].sha256)
    }

    @Test
    fun `the archive is verified against the manifest`() = runTest {
        val archive = VerifiedArchive(folder.root)
        archive.archive(
            taskId = "task-1",
            executionId = "exec-1",
            files = mapOf("src/main/kotlin/Hello.kt" to "fun main() {}\n".toByteArray()),
            mediaTypes = emptyMap(),
            validation = emptyMap(),
        )

        val verification = archive.verify("task-1")

        assertTrue(verification.verified)
        assertTrue(verification.problems.isEmpty())
    }

    @Test
    fun `an archive that lost a file is not verified`() = runTest {
        val archive = VerifiedArchive(folder.root)
        val result = archive.archive(
            taskId = "task-1",
            executionId = "exec-1",
            files = mapOf("src/main/kotlin/Hello.kt" to "fun main() {}\n".toByteArray()),
            mediaTypes = emptyMap(),
            validation = emptyMap(),
        )
        java.io.File(result.manifest[0].archiveLocation).delete()

        val verification = archive.verify("task-1")

        assertFalse(verification.verified)
        assertTrue(verification.problems.isNotEmpty())
    }

    @Test
    fun `an archive without a manifest is not verified`() = runTest {
        val verification = VerifiedArchive(folder.root).verify("task-unknown")

        assertFalse(verification.verified)
    }
}
