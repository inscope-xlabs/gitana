package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.delivery.PullRequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests of the client that opens the final pull request.
 */
class GitHubPullRequestClientTest {

    private val repo = RepositoryRef("acme", "widgets")
    private val otherRepo = RepositoryRef("globex", "gadgets")
    private val taskId = "task-k9m2p4q7x1"
    private val baseSha = "d444444444444444444444444444444444444444"
    private val headSha = "e666666666666666666666666666666666666666"

    private val fake = FakeGitHubPort()
    private val client = GitHubPullRequestClient(gitHub = fake)

    private fun spec(id: String = taskId) = PullRequestSpec(
        taskId = id,
        headBranch = V31.deliveryBranch(id),
        baseBranch = "main",
        baseSha = baseSha,
        headCommitSha = headSha,
        title = "Deliver $id",
        body = "Task: $id",
    )

    @Test
    fun `the pull request is opened from the delivery branch onto the target branch`() = runTest {
        val opened = client.createPullRequest(repo, spec())

        assertEquals(1, fake.pullRequests.size)
        val request = fake.pullRequests.first()
        assertEquals(V31.deliveryBranch(taskId), request.head)
        assertEquals("main", request.base)
        assertEquals("Deliver task-k9m2p4q7x1", request.title)
        assertEquals("Task: task-k9m2p4q7x1", request.body)
        assertEquals(101, opened.number)
        assertTrue(opened.url.endsWith("/pull/101"))
    }

    @Test
    fun `the opened pull request carries the base and the head of the delivery`() = runTest {
        val opened = client.createPullRequest(repo, spec())

        assertEquals(V31.deliveryBranch(taskId), opened.headBranch)
        assertEquals("main", opened.baseBranch)
        assertEquals(baseSha, opened.baseSha)
        assertEquals(headSha, opened.headCommitSha)
    }

    @Test
    fun `one client opens pull requests against distinct repositories independently`() = runTest {
        val first = client.createPullRequest(repo, spec())
        val second = client.createPullRequest(otherRepo, spec("task-z1y2x3w4v5"))

        assertEquals("https://github.com/acme/widgets/pull/101", first.url)
        assertEquals("https://github.com/globex/gadgets/pull/102", second.url)
        assertEquals(repo, fake.pullRequestsByRepository[0].first)
        assertEquals(otherRepo, fake.pullRequestsByRepository[1].first)
    }
}