package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.v31.V31
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests of the committer that writes a transfer onto the branch of the task.
 */
class GitHubTransferCommitterTest {

    private val repo = RepositoryRef("acme", "widgets")
    private val otherRepo = RepositoryRef("globex", "gadgets")
    private val taskId = "task-k9m2p4q7x1"
    private val branch = V31.taskBranch(taskId)
    private val parentSha = "a52053232509f76c875eb3d2733c639f3e340319"
    private val movedSha = "b111111111111111111111111111111111111111"
    private val responseSha = "c111111111111111111111111111111111111111"

    private val fake = FakeGitHubPort()
    private val journal = InMemoryOperationJournal()
    private val committer = GitHubTransferCommitter(
        gitHub = fake,
        journal = journal,
    )

    private fun seedTaskBranch() {
        fake.branches[branch] = parentSha
        fake.simulateAgentCommit(branch, "docs/readme.md", "The readme.\n")
    }

    private suspend fun commit(
        repository: RepositoryRef = repo,
        operationId: String = "transfer-op-1",
    ) = committer.commit(
        repository = repository,
        taskId = taskId,
        files = mapOf("src/main.kt" to "class Main\n".toByteArray(Charsets.UTF_8)),
        deletedPaths = emptyList(),
        message = "Transfer the accepted work",
        parentSha = parentSha,
        operationId = operationId,
    )

    @Test
    fun `the transfer is written in one commit that moves the branch of the task`() = runTest {
        seedTaskBranch()

        val sha = commit()

        assertEquals(1, fake.calls.count { call -> call == "createCommit" })
        assertEquals(sha, fake.branches[branch])
        assertEquals("class Main\n", fake.files[branch + "|src/main.kt"]?.toString(Charsets.UTF_8))
    }

    @Test
    fun `the commit stands on the head of the task and never on the branch of the response`() = runTest {
        seedTaskBranch()
        fake.branches[V31.responseBranch(taskId, "resp-0001")] = responseSha

        val sha = commit()

        val info = fake.commitInfo(sha)
        assertEquals(listOf(parentSha), info?.parents)
        assertFalse(info?.parents?.contains(responseSha) ?: true)
    }

    @Test
    fun `a retry with the same operation id writes nothing and answers with the same commit`() = runTest {
        seedTaskBranch()

        val first = commit()
        val second = commit()

        assertEquals(first, second)
        assertEquals(1, fake.calls.count { call -> call == "createCommit" })
        assertEquals(1, fake.calls.count { call -> call == "updateRef" })
    }

    @Test
    fun `a head that moved before the commit is refused`() = runTest {
        seedTaskBranch()
        fake.branches[branch] = movedSha

        val failure = runCatching { commit() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("moved"))
        assertEquals(0, fake.calls.count { call -> call == "createCommit" })
    }

    @Test
    fun `the deleted paths are removed from the branch of the task`() = runTest {
        seedTaskBranch()

        committer.commit(
            repository = repo,
            taskId = taskId,
            files = mapOf("src/main.kt" to "class Main\n".toByteArray(Charsets.UTF_8)),
            deletedPaths = listOf("docs/readme.md"),
            message = "Transfer the accepted work",
            parentSha = parentSha,
            operationId = "transfer-op-deletes",
        )

        assertNull(fake.files[branch + "|docs/readme.md"])
        assertEquals("class Main\n", fake.files[branch + "|src/main.kt"]?.toString(Charsets.UTF_8))
    }

    @Test
    fun `a branch of the task that does not exist is refused`() = runTest {
        val failure = runCatching { commit() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("does not exist"))
    }

    @Test
    fun `one committer writes transfers to distinct repositories independently`() = runTest {
        val isolated = FakeGitHubPort(isolateRepositories = true)
        val isolatedCommitter = GitHubTransferCommitter(gitHub = isolated, journal = InMemoryOperationJournal())
        val otherTaskId = "task-z1y2x3w4v5"
        val otherBranch = V31.taskBranch(otherTaskId)
        isolated.seedBranch(repo, branch, parentSha)
        isolated.seedBranch(otherRepo, otherBranch, parentSha)

        val shaA = isolatedCommitter.commit(
            repository = repo,
            taskId = taskId,
            files = mapOf("src/A.kt" to "class A\n".toByteArray(Charsets.UTF_8)),
            deletedPaths = emptyList(),
            message = "Transfer A",
            parentSha = parentSha,
            operationId = "op-repo-a",
        )
        val shaB = isolatedCommitter.commit(
            repository = otherRepo,
            taskId = otherTaskId,
            files = mapOf("src/B.kt" to "class B\n".toByteArray(Charsets.UTF_8)),
            deletedPaths = emptyList(),
            message = "Transfer B",
            parentSha = parentSha,
            operationId = "op-repo-b",
        )

        assertEquals(shaA, isolated.branchHead(repo, branch))
        assertEquals(shaB, isolated.branchHead(otherRepo, otherBranch))
        assertNull(isolated.branchHead(otherRepo, branch))
        assertNull(isolated.branchHead(repo, otherBranch))
    }
}