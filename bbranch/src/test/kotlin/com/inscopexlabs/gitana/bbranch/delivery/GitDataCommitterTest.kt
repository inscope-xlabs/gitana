package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.ChangedFile
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubBranch
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.IntentFirstJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Standard 2, Stage 5: the atomic commit is covered against the fake provider.
 */
class GitDataCommitterTest {

    private val provider = FakeGitHubPort()
    private val journal = InMemoryOperationJournal()
    private val repository = RepositoryRef("acme", "widgets")

    private fun committer() = GitDataCommitter(gitHub = provider, journal = journal)

    @Test
    fun `a commit onto an existing branch announces its intent first`() = runTest {
        val strict = IntentFirstJournal()

        GitDataCommitter(gitHub = provider, journal = strict)
            .commit(repository, "bbranch/task-1", mapOf("a.md" to "a".toByteArray()), "delivery", "parent", "commit-1")

        assertTrue(strict.isDone("commit-1"))
    }

    @Test
    fun `a commit that landed before it was recorded is adopted on retry`() = runTest {
        val parent = "parent"
        val files = mapOf("a.md" to "a".toByteArray())
        provider.branches["bbranch/task-1"] = parent
        var interrupt = true
        val port = object : BBranchGitHubPort by provider {
            override suspend fun updateRef(repository: RepositoryRef, branch: String, sha: String): Boolean {
                val updated = provider.updateRef(repository, branch, sha)
                if (interrupt) throw IOException("the process ended before the record")
                return updated
            }
        }
        val committer = GitDataCommitter(gitHub = port, journal = journal)
        assertNotNull(
            runCatching {
                committer.commit(repository, "bbranch/task-1", files, "delivery", parent, "commit-1")
            }.exceptionOrNull(),
        )
        interrupt = false
        val head = provider.branches["bbranch/task-1"]!!
        provider.changesAnswer = listOf(ChangedFile(path = "a.md", status = "added"))

        val result = committer.commit(repository, "bbranch/task-1", files, "delivery", parent, "commit-1")

        assertEquals(head, result.sha)
        assertEquals(1, provider.calls.count { it == "createCommit" })
        assertTrue(journal.isDone("commit-1"))
    }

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

    @Test
    fun `an intent is recorded before creating a missing branch`() = runTest {
        var intentSeenBeforeCreateBranch: OperationIntent? = null
        val port = object : BBranchGitHubPort by provider {
            override suspend fun createBranch(
                repository: RepositoryRef,
                branch: String,
                baseSha: String,
            ): GitHubBranch {
                intentSeenBeforeCreateBranch = journal.intent("delivery-op-1")
                throw IllegalStateException("createBranch failed")
            }
        }
        val committer = GitDataCommitter(gitHub = port, journal = journal)

        val failure = runCatching {
            committer.commit(
                repository = repository,
                branch = "delivery/task-99",
                files = mapOf("src/Hello.kt" to "fun main() {}\n".toByteArray()),
                message = "delivery",
                parentSha = "parent-sha",
                operationId = "delivery-op-1",
                createBranchIfMissing = true,
            )
        }.exceptionOrNull()

        assertNotNull(failure)
        assertNotNull(intentSeenBeforeCreateBranch)
        assertEquals(OperationType.CREATE_BRANCH, intentSeenBeforeCreateBranch!!.operationType)
        assertEquals("task-99", intentSeenBeforeCreateBranch!!.taskId)
        assertEquals("acme/widgets", intentSeenBeforeCreateBranch!!.repository)
        assertEquals("delivery/task-99", intentSeenBeforeCreateBranch!!.branch)
        assertEquals("parent-sha", intentSeenBeforeCreateBranch!!.baseSha)
        assertFalse(journal.isDone("delivery-op-1"))
        assertEquals(listOf(intentSeenBeforeCreateBranch), journal.pendingIntents())
    }

    @Test
    fun `a successful commit with createBranchIfMissing clears the pending intent`() = runTest {
        var intentSeenBeforeCreateBranch: OperationIntent? = null
        val port = object : BBranchGitHubPort by provider {
            override suspend fun createBranch(
                repository: RepositoryRef,
                branch: String,
                baseSha: String,
            ): GitHubBranch {
                intentSeenBeforeCreateBranch = journal.intent("delivery-op-2")
                return provider.createBranch(repository, branch, baseSha)
            }
        }
        val committer = GitDataCommitter(gitHub = port, journal = journal)

        committer.commit(
            repository = repository,
            branch = "delivery/task-100",
            files = mapOf("src/Hello.kt" to "fun main() {}\n".toByteArray()),
            message = "delivery",
            parentSha = "parent-sha",
            operationId = "delivery-op-2",
            createBranchIfMissing = true,
        )

        assertNotNull(intentSeenBeforeCreateBranch)
        assertTrue(journal.isDone("delivery-op-2"))
        assertTrue(journal.pendingIntents().isEmpty())
    }

    @Test
    fun `createBranchIfMissing refuses an existing branch whose head differs from parentSha`() = runTest {
        val foreignSha = "9999999999999999999999999999999999999999"
        provider.seedBranch(repository, "delivery/task-101", foreignSha)

        val failure = runCatching {
            committer().commit(
                repository = repository,
                branch = "delivery/task-101",
                files = mapOf("src/Hello.kt" to "fun main() {}\n".toByteArray()),
                message = "delivery",
                parentSha = "parent-sha",
                operationId = "delivery-op-foreign",
                createBranchIfMissing = true,
            )
        }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(foreignSha, provider.branchHead(repository, "delivery/task-101"))
        assertEquals(0, provider.calls.count { it == "createBranch" })
        assertEquals(0, provider.calls.count { it == "createCommit" })
        assertEquals(0, provider.calls.count { it == "updateRef" })
        assertFalse(journal.isDone("delivery-op-foreign"))
    }

    @Test
    fun `createBranchIfMissing adopts an existing branch pointing at parentSha`() = runTest {
        provider.seedBranch(repository, "delivery/task-102", "parent-sha")

        val result = committer().commit(
            repository = repository,
            branch = "delivery/task-102",
            files = mapOf("src/Hello.kt" to "fun main() {}\n".toByteArray()),
            message = "delivery",
            parentSha = "parent-sha",
            operationId = "delivery-op-match",
            createBranchIfMissing = true,
        )

        assertFalse(result.noop)
        assertEquals(0, provider.calls.count { it == "createBranch" })
        assertEquals(result.sha, provider.branchHead(repository, "delivery/task-102"))
        assertTrue(journal.isDone("delivery-op-match"))
    }
}
