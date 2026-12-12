package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.v31.V31
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests of the committer that materialises the branch of the delivery.
 */
class GitHubDeliveryBranchCommitterTest {

    private val repo = RepositoryRef("acme", "widgets")
    private val otherRepo = RepositoryRef("globex", "gadgets")
    private val taskId = "task-k9m2p4q7x1"
    private val branch = V31.deliveryBranch(taskId)
    private val baseSha = "d444444444444444444444444444444444444444"

    private val fake = FakeGitHubPort()
    private val journal = InMemoryOperationJournal()
    private val committer = GitHubDeliveryBranchCommitter(
        gitHub = fake,
        journal = journal,
    )

    private suspend fun commit(
        repository: RepositoryRef = repo,
        baseSha: String = this.baseSha,
        operationId: String = "delivery-op-1",
    ) =
        committer.commit(
            repository = repository,
            taskId = taskId,
            branch = branch,
            baseSha = baseSha,
            baseTree = mapOf("docs/readme.md" to "The readme.\n".toByteArray(Charsets.UTF_8)),
            files = mapOf("src/main.kt" to "class Main\n".toByteArray(Charsets.UTF_8)),
            deletedPaths = emptyList(),
            message = "Deliver the accepted work",
            operationId = operationId,
        )

    @Test
    fun `the delivery branch is created from the explicit commit and carries the delivery`() = runTest {
        val sha = commit()

        assertEquals(sha, fake.branches[branch])
        assertEquals("class Main\n", fake.files[branch + "|src/main.kt"]?.toString(Charsets.UTF_8))
        assertEquals(listOf(baseSha), fake.commitInfo(sha)?.parents)
    }

    @Test
    fun `a pseudo-ref base is refused before anything is written`() = runTest {
        val failure = runCatching { commit(baseSha = "main@" + baseSha) }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message!!.contains("explicit commit SHA"))
        assertEquals(0, fake.calls.count { call -> call == "createCommit" })
    }

    @Test
    fun `a delivery branch that points at another commit is never moved`() = runTest {
        fake.branches[branch] = "e555555555555555555555555555555555555555"

        val failure = runCatching { commit() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("not moved"))
        assertEquals("e555555555555555555555555555555555555555", fake.branches[branch])
        assertEquals(0, fake.calls.count { call -> call == "updateRef" })
    }

    @Test
    fun `a retry with the same operation id writes nothing and answers with the same commit`() = runTest {
        val first = commit()
        val second = commit()

        assertEquals(first, second)
        assertEquals(1, fake.calls.count { call -> call == "createCommit" })
    }

    @Test
    fun `the deleted paths are removed from the delivery branch`() = runTest {
        committer.commit(
            repository = repo,
            taskId = taskId,
            branch = branch,
            baseSha = baseSha,
            baseTree = mapOf("docs/readme.md" to "The readme.\n".toByteArray(Charsets.UTF_8)),
            files = mapOf("src/main.kt" to "class Main\n".toByteArray(Charsets.UTF_8)),
            deletedPaths = listOf("docs/readme.md"),
            message = "Deliver the accepted work",
            operationId = "delivery-op-deletes",
        )

        assertNull(fake.files[branch + "|docs/readme.md"])
    }

    @Test
    fun `one committer materializes delivery branches on distinct repositories independently`() = runTest {
        val isolated = FakeGitHubPort(isolateRepositories = true)
        val isolatedCommitter = GitHubDeliveryBranchCommitter(
            gitHub = isolated,
            journal = InMemoryOperationJournal(),
        )
        val shaA = isolatedCommitter.commit(
            repository = repo,
            taskId = taskId,
            branch = branch,
            baseSha = baseSha,
            baseTree = emptyMap(),
            files = mapOf("src/A.kt" to "class A\n".toByteArray(Charsets.UTF_8)),
            deletedPaths = emptyList(),
            message = "Deliver A",
            operationId = "delivery-a",
        )
        val shaB = isolatedCommitter.commit(
            repository = otherRepo,
            taskId = "task-z1y2x3w4v5",
            branch = V31.deliveryBranch("task-z1y2x3w4v5"),
            baseSha = baseSha,
            baseTree = emptyMap(),
            files = mapOf("src/B.kt" to "class B\n".toByteArray(Charsets.UTF_8)),
            deletedPaths = emptyList(),
            message = "Deliver B",
            operationId = "delivery-b",
        )

        assertEquals(shaA, isolated.branchHead(repo, branch))
        assertEquals(shaB, isolated.branchHead(otherRepo, V31.deliveryBranch("task-z1y2x3w4v5")))
        assertNull(isolated.branchHead(otherRepo, branch))
        assertNull(isolated.branchHead(repo, V31.deliveryBranch("task-z1y2x3w4v5")))
    }
}