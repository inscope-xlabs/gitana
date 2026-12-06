package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2, Stage 5: the atomic commit is covered against the fake provider.
 */
class GitDataCommitterTest {

    private val provider = FakeGitHubPort()
    private val journal = InMemoryOperationJournal()
    private val repository = RepositoryRef("acme", "widgets")

    private fun committer() = GitDataCommitter(gitHub = provider, journal = journal)

    @Test
    fun `the files are written in one commit`() = runTest {
        val result = committer().commit(
            repository = repository,
            branch = "bbranch/task-1",
            files = mapOf(
                "src/main/kotlin/Hello.kt" to "fun main() {}\n".toByteArray(),
                "docs/notes.md" to "# notes\n".toByteArray(),
            ),
            message = "Build Branch delivery",
            parentSha = "parent",
            operationId = "commit-1",
        )

        assertFalse(result.noop)
        assertEquals(2, result.paths.size)
        assertEquals(1, provider.calls.count { it == "createCommit" })
        assertEquals(1, provider.calls.count { it == "updateRef" })
        assertEquals(2, provider.calls.count { it == "createBlob" })
        assertTrue(provider.branches["bbranch/task-1"]!!.startsWith("commit-"))
    }

    @Test
    fun `the same delivery is committed only once`() = runTest {
        val committer = committer()
        val files = mapOf("src/main/kotlin/Hello.kt" to "fun main() {}\n".toByteArray())

        committer.commit(repository, "bbranch/task-1", files, "delivery", "parent", "commit-1")
        val second = committer.commit(repository, "bbranch/task-1", files, "delivery", "parent", "commit-1")

        assertTrue(second.noop)
        assertEquals(1, provider.calls.count { it == "createCommit" })
    }

    @Test
    fun `the files are read back after the commit`() = runTest {
        committer().commit(
            repository = repository,
            branch = "bbranch/task-1",
            files = mapOf("src/main/kotlin/Hello.kt" to "fun main() {}\n".toByteArray()),
            message = "delivery",
            parentSha = "parent",
            operationId = "commit-1",
        )

        assertTrue(provider.calls.contains("downloadFile"))
    }

    @Test
    fun `a file that the provider changed is reported as a failure`() = runTest {
        provider.corruptDownloads = true

        val failure = runCatching {
            committer().commit(
                repository = repository,
                branch = "bbranch/task-1",
                files = mapOf("src/main/kotlin/Hello.kt" to "fun main() {}\n".toByteArray()),
                message = "delivery",
                parentSha = "parent",
                operationId = "commit-1",
            )
        }.exceptionOrNull()

        assertTrue(failure != null)
    }

    @Test
    fun `the attestation travels in the trailers of the commit`() {
        val attestation = Attestation(
            transport = "structured_text_v1",
            agentId = "agent-42",
            envelopeDigest = "env-digest",
            contractDigest = "contract-digest",
            uploadedBy = "operator",
            capabilityReason = "The agent can only reply with text.",
        )

        val message = attestation.commitMessage("Build Branch delivery")

        assertTrue(message.contains("delivery-transport: structured_text_v1"))
        assertTrue(message.contains("agent-id: agent-42"))
        assertTrue(message.contains("envelope-digest: env-digest"))
        assertTrue(message.contains("contract-digest: contract-digest"))
        assertTrue(message.contains("uploaded-by: operator"))
        assertTrue(message.contains("capability-reason: The agent can only reply with text."))
    }
}
