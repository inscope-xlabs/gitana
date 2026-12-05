package com.inscopexlabs.gitana.gitbridge.github

import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfo
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubMethod
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubRequest
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubResponse
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** S2: the repository facts a plan depends on, read through a faked transport. */
class GitHubRepositoryInfoReaderS2Test {

    private val sent = mutableListOf<GitHubRequest>()

    private fun reader(answer: () -> GitHubResponse) = GitHubRepositoryInfoReader(
        object : GitHubTransport {
            override suspend fun send(request: GitHubRequest): GitHubResponse {
                sent += request
                return answer()
            }
        },
    )

    private fun ok(body: String) = reader { GitHubResponse(200, emptyMap(), body) }

    private fun body(private: String = "true", visibility: String? = "\"private\"") = buildString {
        append("""{"full_name":"Example-Org/Sandbox","default_branch":"main","private":$private""")
        if (visibility != null) append(""","visibility":$visibility""")
        append('}')
    }

    private suspend fun isPrivate(body: String): Boolean =
        (ok(body).read(REPOSITORY) as RepositoryInfoResult.Found).info.isPrivate

    @Test
    fun `it reads the repository once without changing anything`() = runTest {
        val result = ok(body()).read(REPOSITORY)

        assertEquals(
            RepositoryInfoResult.Found(RepositoryInfo("Example-Org/Sandbox", true, "main")),
            result,
        )
        assertEquals(listOf(GitHubRequest(GitHubMethod.GET, "/repos/$REPOSITORY")), sent)
    }

    @Test
    fun `only an explicitly private repository counts as private`() = runTest {
        assertTrue(isPrivate(body(visibility = null)))
        assertTrue(!isPrivate(body(private = "false")))
        assertTrue(!isPrivate(body(visibility = "\"internal\"")))
        assertTrue(!isPrivate(body(visibility = "\"public\"")))
    }

    @Test
    fun `missing or mistyped fields are a failure`() = runTest {
        listOf(
            "",
            "[]",
            "{}",
            body(private = "\"true\""),
            """{"full_name":"a/b","private":true}""",
            """{"default_branch":"main","private":true}""",
        ).forEach {
            assertTrue(it, ok(it).read(REPOSITORY) is RepositoryInfoResult.Failed)
        }
    }

    @Test
    fun `an error status or redirect is a failure`() = runTest {
        listOf(301, 401, 403, 404, 500).forEach { status ->
            val result = reader { GitHubResponse(status, emptyMap(), body()) }.read(REPOSITORY)
            assertTrue("$status", result is RepositoryInfoResult.Failed)
        }
    }

    @Test
    fun `a malformed name is never sent`() = runTest {
        listOf("", "sandbox", "a/b/c", "a/..", "a/b?x=1").forEach {
            assertTrue(it, ok(body()).read(it) is RepositoryInfoResult.Failed)
        }
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a failure reports only its type`() = runTest {
        val result = reader { error("token ghp_secret") }.read(REPOSITORY) as RepositoryInfoResult.Failed

        assertTrue("secret" !in result.reason)
    }

    @Test
    fun `cancellation propagates`() {
        val reader = reader { throw CancellationException("stop") }

        assertThrows(CancellationException::class.java) { runTest { reader.read(REPOSITORY) } }
    }

    private companion object {
        const val REPOSITORY = "example-org/sandbox"
    }
}
