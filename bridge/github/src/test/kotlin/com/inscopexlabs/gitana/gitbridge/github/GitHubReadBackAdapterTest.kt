package com.inscopexlabs.gitana.gitbridge.github

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.ports.BranchTipState
import com.inscopexlabs.gitana.gitbridge.core.ports.FileState
import com.inscopexlabs.gitana.gitbridge.core.ports.PullRequestState
import com.inscopexlabs.gitana.gitbridge.core.ports.ReadBackObservation
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubHttpClient
import com.inscopexlabs.gitana.gitbridge.github.client.RateLimitHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReadBackAdapterTest {

    @Test
    fun `readBranchTip issues GET only and handles found missing unavailable and ambiguous`() = runBlocking {
        MockGitHub().use { server ->
            val credentials = FakeCredentials()
            val client = GitHubHttpClient(credentials = credentials, baseUrl = server.baseUrl)
            val adapter = GitHubReadBackAdapter(client)

            server.enqueue(
                Reply(200, """{"ref":"refs/heads/feature/b9","object":{"type":"commit","sha":"commit-abc123"}}"""),
                Reply(404, """{"message":"Not Found"}"""),
                Reply(429, """{"message":"rate limit"}""", headers = mapOf("Retry-After" to "30")),
                Reply(200, """{"ref":"refs/tags/v1","object":{"type":"tag","sha":"tag-sha"}}"""),
            )

            val found = adapter.readBranchTip("Example-Org/Sandbox", "refs/heads/feature/b9")
            assertEquals(ReadBackObservation.Found(BranchTipState("refs/heads/feature/b9", "commit-abc123")), found)

            val missing = adapter.readBranchTip("example-org/sandbox", "feature/missing")
            assertEquals(ReadBackObservation.Missing, missing)

            val rateLimited = adapter.readBranchTip("example-org/sandbox", "feature/rl")
            assertTrue(rateLimited is ReadBackObservation.Unavailable)
            assertEquals(ErrorCode.RATE_LIMITED, (rateLimited as ReadBackObservation.Unavailable).errorCode)
            assertTrue(rateLimited.retryable)

            val ambiguous = adapter.readBranchTip("example-org/sandbox", "v1")
            assertTrue(ambiguous is ReadBackObservation.Ambiguous)

            assertTrue(server.received.all { it.method == "GET" })
            assertEquals("/repos/example-org/sandbox/git/ref/heads/feature/b9", server.received[0].path)
            assertTrue(credentials.lastBuffer!!.all { it == '\u0000' })
        }
    }

    @Test
    fun `readFileState returns blob sha without exposing file content and flags directories or incomplete payloads`() = runBlocking {
        MockGitHub().use { server ->
            val adapter = GitHubReadBackAdapter(GitHubHttpClient(FakeCredentials(), baseUrl = server.baseUrl))

            server.enqueue(
                Reply(200, """{"type":"file","sha":"blob-sha-999","size":12,"content":"U0VDUkVUX0JPRFlfU0hPVUxEX05PVF9MRUFL"}"""),
                Reply(404, """{"message":"Not Found"}"""),
                Reply(200, """[{"type":"file","name":"a.md","sha":"abc"}]"""),
                Reply(200, """{"type":"file","size":10}"""),
                Reply(503, """{"message":"Service Unavailable"}"""),
            )

            val found = adapter.readFileState("Example-Org/Sandbox", "docs/note.md", "feature/b9")
            assertEquals(ReadBackObservation.Found(FileState("docs/note.md", "blob-sha-999", 12L)), found)
            assertTrue(!found.toString().contains("U0VDUkVUX0JPRFlfU0hPVUxEX05PVF9MRUFL"))

            assertEquals(ReadBackObservation.Missing, adapter.readFileState("example-org/sandbox", "docs/missing.md", "feature/b9"))
            assertTrue(adapter.readFileState("example-org/sandbox", "docs", "feature/b9") is ReadBackObservation.Ambiguous)
            assertTrue(adapter.readFileState("example-org/sandbox", "docs/nosha.md", "feature/b9") is ReadBackObservation.Ambiguous)

            val unavailable = adapter.readFileState("example-org/sandbox", "docs/err.md", "feature/b9")
            assertTrue(unavailable is ReadBackObservation.Unavailable)
            assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, (unavailable as ReadBackObservation.Unavailable).errorCode)

            assertTrue(server.received.all { it.method == "GET" })
        }
    }

    @Test
    fun `findOpenPullRequests and readPullRequest resolve head and exclude bodies`() = runBlocking {
        MockGitHub().use { server ->
            val adapter = GitHubReadBackAdapter(GitHubHttpClient(FakeCredentials(), baseUrl = server.baseUrl))

            server.enqueue(
                Reply(
                    200,
                    """[{"number":42,"html_url":"https://github.com/example-org/sandbox/pull/42","state":"open","title":"B9 PR","body":"SECRET_PR_BODY","head":{"ref":"feature/b9","sha":"h1"},"base":{"ref":"main"}}]""",
                ),
                Reply(200, """[]"""),
                Reply(
                    200,
                    """{"number":42,"html_url":"https://github.com/example-org/sandbox/pull/42","state":"open","title":"B9 PR","body":"SECRET_PR_BODY","head":{"ref":"feature/b9","sha":"h1"},"base":{"ref":"main"}}""",
                ),
                Reply(404, """{"message":"Not Found"}"""),
            )

            val found = adapter.findOpenPullRequests("Example-Org/Sandbox", "feature/b9", "main")
            assertEquals(
                ReadBackObservation.Found(
                    listOf(
                        PullRequestState(
                            number = 42,
                            url = "https://github.com/example-org/sandbox/pull/42",
                            state = "open",
                            headRef = "feature/b9",
                            headSha = "h1",
                            baseRef = "main",
                            title = "B9 PR",
                        ),
                    ),
                ),
                found,
            )
            assertTrue(!found.toString().contains("SECRET_PR_BODY"))
            assertTrue(server.received[0].query?.contains("head=example-org%3Afeature%2Fb9") == true)

            val empty = adapter.findOpenPullRequests("example-org/sandbox", "other-org:feature/b9", "main")
            assertEquals(ReadBackObservation.Found(emptyList<PullRequestState>()), empty)

            val single = adapter.readPullRequest("example-org/sandbox", 42)
            assertTrue(single is ReadBackObservation.Found)
            assertEquals(ReadBackObservation.Missing, adapter.readPullRequest("example-org/sandbox", 99))

            val invalidRepo = adapter.readCommitSha("bad repo", "main")
            assertTrue(invalidRepo is ReadBackObservation.Unavailable)
            assertEquals(ErrorCode.VALIDATION_FAILED, (invalidRepo as ReadBackObservation.Unavailable).errorCode)
        }
    }

    @Test
    fun `readCommitSha propagates CancellationException when cancelled mid-read`() = runBlocking {
        MockGitHub().use { server ->
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val slowTransport = object : com.inscopexlabs.gitana.gitbridge.github.client.GitHubTransport {
                override suspend fun send(request: com.inscopexlabs.gitana.gitbridge.github.client.GitHubRequest):
                    com.inscopexlabs.gitana.gitbridge.github.client.GitHubResponse {
                    started.complete(Unit)
                    gate.await()
                    return com.inscopexlabs.gitana.gitbridge.github.client.GitHubResponse(200, emptyMap(), """{"sha":"abc"}""")
                }
            }
            val adapter = GitHubReadBackAdapter(slowTransport)
            var cancelled = false
            val job = launch(Dispatchers.Default) {
                try {
                    adapter.readCommitSha("example-org/sandbox", "main")
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            }
            started.await()
            job.cancel()
            job.join()
            assertTrue(cancelled)
        }
    }

    @Test
    fun `readBranchTip handles GitHub prefix-match JSON arrays and readFileState rejects non-files`() = runBlocking {
        MockGitHub().use { server ->
            val adapter = GitHubReadBackAdapter(GitHubHttpClient(FakeCredentials(), baseUrl = server.baseUrl))

            server.enqueue(
                // GitHub /git/ref/heads/{branch} returns a JSON array of prefix siblings when {branch} is absent.
                Reply(200, """[{"ref":"refs/heads/feature/b9/child","object":{"type":"commit","sha":"child-sha"}}]"""),
                Reply(200, """[{"ref":"refs/heads/feature/b9/child","object":{"type":"commit","sha":"child-sha"}},{"ref":"refs/heads/feature/b9","object":{"type":"commit","sha":"exact-sha"}}]"""),
                Reply(200, """[{"ref":"refs/heads/feature/b9","object":{"type":"commit","sha":"sha-1"}},{"ref":"refs/heads/feature/b9","object":{"type":"commit","sha":"sha-2"}}]"""),
                Reply(200, """{"type":"symlink","sha":"sym-sha","size":8}"""),
                Reply(200, """[]"""),
            )

            assertEquals(ReadBackObservation.Missing, adapter.readBranchTip("example-org/sandbox", "feature/b9"))
            assertEquals(
                ReadBackObservation.Found(BranchTipState("refs/heads/feature/b9", "exact-sha")),
                adapter.readBranchTip("example-org/sandbox", "feature/b9"),
            )
            assertTrue(adapter.readBranchTip("example-org/sandbox", "feature/b9") is ReadBackObservation.Ambiguous)
            assertTrue(adapter.readFileState("example-org/sandbox", "docs/link", "main") is ReadBackObservation.Ambiguous)

            val strippedHead = adapter.findOpenPullRequests("Example-Org/Sandbox", "other-org:refs/heads/feature/b9", "refs/heads/main")
            assertEquals(ReadBackObservation.Found(emptyList<PullRequestState>()), strippedHead)
            assertTrue(server.received.last().query?.contains("head=other-org%3Afeature%2Fb9") == true)
            assertTrue(server.received.last().query?.contains("base=main") == true)

            val invalidPr = adapter.readPullRequest("example-org/sandbox", 0)
            assertTrue(invalidPr is ReadBackObservation.Unavailable)
            assertEquals(ErrorCode.VALIDATION_FAILED, (invalidPr as ReadBackObservation.Unavailable).errorCode)

            val invalidBranch = adapter.readBranchTip("example-org/sandbox", "../bad")
            assertTrue(invalidBranch is ReadBackObservation.Unavailable)
            assertEquals(ErrorCode.VALIDATION_FAILED, (invalidBranch as ReadBackObservation.Unavailable).errorCode)

            assertTrue(server.received.all { it.method == "GET" })
        }
    }
}
