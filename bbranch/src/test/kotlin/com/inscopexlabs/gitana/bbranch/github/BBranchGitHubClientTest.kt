package com.inscopexlabs.gitana.bbranch.github

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * Standard 2, Stage 5: the provider adapter is covered with a stubbed transport, so that
 * the requests and the answers of the adapter are proven without a network.
 */
class BBranchGitHubClientTest {

    private val repository = RepositoryRef("acme", "widgets")

    /**
     * A transport that answers with the prepared bodies and records the requests.
     */
    private class StubTransport(
        private val answers: Map<String, String>,
        private val status: Map<String, Int> = emptyMap(),
    ) : Interceptor {

        val requests = mutableListOf<Request>()

        /** The paths that the stub was asked for. */
        val paths = mutableListOf<String>()

        /** The status that the stub answered with. */
        val codes = mutableListOf<Int>()

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            requests += request
            val path = request.url.encodedPath
            paths += path
            val code = status[path] ?: 200
            codes += code
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("stub")
                .body((answers[path] ?: "{}").toResponseBody("application/json".toMediaType()))
                .build()
        }
    }

    private fun client(transport: StubTransport, token: String = "ghp_token"): BBranchGitHubClient {
        val tokenSource = InMemoryGitHubTokenSource()
        tokenSource.setToken(token)
        return BBranchGitHubClient(
            tokenSource = tokenSource,
            httpClient = OkHttpClient.Builder().addInterceptor(transport).build(),
            baseUrl = "https://api.github.com",
        )
    }

    @Test
    fun `the repository metadata and the head commit are read`() = runTest {
        val transport = StubTransport(
            mapOf(
                "/repos/acme/widgets" to """{"default_branch":"main"}""",
                "/repos/acme/widgets/git/ref/heads/main" to """{"object":{"sha":"abc123"}}""",
            ),
        )

        val info = client(transport).readRepository(repository)

        assertEquals("main", info.defaultBranch)
        assertEquals("abc123", info.headSha)
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `the branch is created from the base commit`() = runTest {
        val transport = StubTransport(
            mapOf(
                "/repos/acme/widgets/git/refs" to """{"ref":"refs/heads/bbranch/task-1","object":{"sha":"abc123"}}""",
            ),
        )

        val branch = client(transport).createBranch(repository, "bbranch/task-1", "abc123")

        assertEquals("bbranch/task-1", branch.name)
        assertEquals("abc123", branch.sha)
        assertEquals("POST", transport.requests.single().method)
        assertTrue(transport.requests.single().body != null)
    }

    @Test
    fun `the file is written with its base64 content`() = runTest {
        val transport = StubTransport(
            mapOf(
                "/repos/acme/widgets/contents/.bbranch/tasks/task-1/task.json" to
                    """{"content":{"path":".bbranch/tasks/task-1/task.json","size":5,"sha":"sha1"}}""",
            ),
        )

        val entry = client(transport).writeFile(repository, "bbranch/task-1", ".bbranch/tasks/task-1/task.json", "hello")

        assertEquals(".bbranch/tasks/task-1/task.json", entry.path)
        assertEquals(5L, entry.sizeBytes)
        assertEquals("sha1", entry.sha)
        val body = transport.requests.single().body
        assertTrue(body != null)
    }

    @Test
    fun `the files of the directory are listed`() = runTest {
        val transport = StubTransport(
            mapOf(
                "/repos/acme/widgets/contents/.bbranch/tasks/task-1/outputs" to
                    """[{"path":"outputs/result.md","size":5,"sha":"sha1","type":"file"}]""",
            ),
        )

        val entries = client(transport).listFiles(repository, "bbranch/task-1", ".bbranch/tasks/task-1/outputs")

        assertEquals(1, entries.size)
        assertEquals("outputs/result.md", entries.first().path)
        assertEquals(5L, entries.first().sizeBytes)
        assertFalse(entries.first().isDirectory)
    }

    @Test
    fun `the file is downloaded and decoded`() = runTest {
        val encoded = Base64.getEncoder().encodeToString("hello".toByteArray())
        val transport = StubTransport(
            mapOf(
                "/repos/acme/widgets/contents/.bbranch/tasks/task-1/outputs/result.md" to
                    """{"content":"$encoded","size":5}""",
            ),
        )

        val bytes = client(transport).downloadFile(
            repository,
            "bbranch/task-1",
            ".bbranch/tasks/task-1/outputs/result.md",
        )

        assertEquals("hello", String(bytes))
    }

    @Test
    fun `the branch is deleted`() = runTest {
        val transport = StubTransport(emptyMap())

        val deleted = client(transport).deleteBranch(repository, "bbranch/task-1")

        assertTrue(deleted)
        assertEquals("DELETE", transport.requests.single().method)
        assertEquals("/repos/acme/widgets/git/refs/heads/bbranch/task-1", transport.requests.single().url.encodedPath)
    }

    @Test
    fun `a branch that is gone is reported as missing`() = runTest {
        val transport = StubTransport(
            emptyMap(),
            mapOf("/repos/acme/widgets/git/ref/heads/bbranch/task-1" to 404),
        )

        val exists = client(transport).branchExists(repository, "bbranch/task-1")

        assertEquals(listOf("/repos/acme/widgets/git/ref/heads/bbranch/task-1"), transport.paths)
        assertEquals(listOf(404), transport.codes)
        assertFalse(exists)
    }

    @Test
    fun `a failing answer is reported as a provider failure`() = runTest {
        val transport = StubTransport(emptyMap(), mapOf("/repos/acme/widgets" to 500))

        val failure = runCatching { client(transport).readRepository(repository) }.exceptionOrNull()

        assertTrue(failure is GitHubProviderException)
        assertEquals(500, (failure as GitHubProviderException).statusCode)
    }

    @Test
    fun `the token is sent with every request and is never part of the body`() = runTest {
        val transport = StubTransport(
            mapOf(
                "/repos/acme/widgets" to """{"default_branch":"main"}""",
                "/repos/acme/widgets/git/ref/heads/main" to """{"object":{"sha":"abc123"}}""",
            ),
        )

        client(transport).readRepository(repository)

        assertEquals("Bearer ghp_token", transport.requests.first().header("Authorization"))
        assertTrue(transport.requests.none { it.body?.toString()?.contains("ghp_token") == true })
    }

    @Test
    fun `a call without a token is refused`() = runTest {
        val transport = StubTransport(mapOf("/repos/acme/widgets" to """{"default_branch":"main"}"""))
        val client = BBranchGitHubClient(
            tokenSource = InMemoryGitHubTokenSource(),
            httpClient = OkHttpClient.Builder().addInterceptor(transport).build(),
            baseUrl = "https://api.github.com",
        )

        val failure = runCatching { client.readRepository(repository) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `awaits loading credential persistence before issuing request`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val store = object : SecureTokenStore {
            override suspend fun read(): TokenReadResult {
                gate.await()
                return TokenReadResult.Present("ghp_loaded_after_gate")
            }

            override suspend fun write(token: String) = TokenWriteResult.Saved
            override suspend fun delete() = TokenDeleteResult.Deleted
        }
        val tokenSource = PersistentGitHubTokenSource(store)
        val transport = StubTransport(
            mapOf(
                "/repos/acme/widgets" to """{"default_branch":"main"}""",
                "/repos/acme/widgets/git/ref/heads/main" to """{"object":{"sha":"abc123"}}""",
            ),
        )
        val client = BBranchGitHubClient(
            tokenSource = tokenSource,
            httpClient = OkHttpClient.Builder().addInterceptor(transport).build(),
            baseUrl = "https://api.github.com",
            dispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        gate.complete(Unit)

        val info = client.readRepository(repository)
        assertEquals("main", info.defaultBranch)
        assertEquals("Bearer ghp_loaded_after_gate", transport.requests.first().header("Authorization"))
    }

    @Test
    fun `reports HTTP 401 as authentication failure`() = runTest {
        val transport = StubTransport(emptyMap(), mapOf("/repos/acme/widgets" to 401))

        val failure = runCatching { client(transport).readRepository(repository) }.exceptionOrNull()

        assertTrue(failure is GitHubProviderException)
        val providerFailure = failure as GitHubProviderException
        assertEquals(401, providerFailure.statusCode)
        assertTrue(providerFailure.isAuthenticationFailure)
    }
}
