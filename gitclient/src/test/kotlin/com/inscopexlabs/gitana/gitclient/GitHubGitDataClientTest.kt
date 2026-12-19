package com.inscopexlabs.gitana.gitclient

import com.inscopexlabs.gitana.gitclient.github.GitHubApiResponse
import com.inscopexlabs.gitana.gitclient.github.GitHubApiTransport
import com.inscopexlabs.gitana.gitclient.github.GitHubGitDataClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubGitDataClientTest {

    @Test
    fun publishTree_emptyBase_creates_blobs_tree_commit_and_ref() = runBlocking {
        val calls = mutableListOf<String>()
        val transport = GitHubApiTransport { method, path, body ->
            calls += "$method $path"
            when {
                path.endsWith("/git/blobs") && method == "POST" ->
                    GitHubApiResponse(201, """{"sha":"blob-${calls.size}"}""")
                path.endsWith("/git/trees") && method == "POST" ->
                    GitHubApiResponse(201, """{"sha":"tree-1"}""")
                path.endsWith("/git/commits") && method == "POST" ->
                    GitHubApiResponse(201, """{"sha":"commit-1"}""")
                path.contains("/git/ref/heads/") && method == "GET" ->
                    GitHubApiResponse(404, """{"message":"Not Found"}""")
                path.endsWith("/git/refs") && method == "POST" ->
                    GitHubApiResponse(201, """{"ref":"refs/heads/assets/launcher-icons","object":{"sha":"commit-1"}}""")
                else -> GitHubApiResponse(500, """{"message":"unexpected $method $path body=$body"}""")
            }
        }
        val client = GitHubGitDataClient(transport)
        val result = client.publishTree(
            PublishTreeRequest(
                repository = "acme/widgets",
                branch = "assets/launcher-icons",
                message = "Launcher icons",
                files = listOf(
                    StagedFile("play_store_512.png", byteArrayOf(1)),
                    StagedFile("1024.png", byteArrayOf(2)),
                ),
                base = CommitBase.EMPTY,
            ),
        )
        assertEquals("commit-1", result.commitSha)
        assertEquals("tree-1", result.treeSha)
        assertEquals("refs/heads/assets/launcher-icons", result.ref)
        assertTrue(calls.any { it.startsWith("POST /repos/acme/widgets/git/blobs") })
        assertTrue(calls.contains("POST /repos/acme/widgets/git/trees"))
        assertTrue(calls.contains("POST /repos/acme/widgets/git/commits"))
        assertTrue(calls.contains("POST /repos/acme/widgets/git/refs"))
    }
}
