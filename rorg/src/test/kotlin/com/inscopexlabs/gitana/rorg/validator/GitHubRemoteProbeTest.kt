package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.RemoteErrorKind
import com.inscopexlabs.gitana.rorg.model.ValidationResult
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class GitHubRemoteProbeTest {

    private val validToken = "github_pat_" + "A".repeat(40)

    private fun clientReturning(handler: (Interceptor.Chain) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain -> handler(chain) }
            .build()

    private fun jsonResponse(
        chain: Interceptor.Chain,
        code: Int,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ): Response = Response.Builder()
        .request(chain.request())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("msg")
        .apply { headers.forEach { (k, v) -> header(k, v) } }
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    @Test
    fun `valid repo, branch read, login, and expiry return PARTIAL per RIR-006`() = runTest {
        val client = clientReturning { chain ->
            when (chain.request().url.encodedPath) {
                "/repos/owner/repo" -> jsonResponse(
                    chain,
                    200,
                    """{"full_name":"Owner/Repo"}""",
                    mapOf("github-authentication-token-expiration" to "2027-01-15 12:00:00 UTC"),
                )
                "/repos/owner/repo/branches" -> jsonResponse(chain, 200, """[{"name":"main"}]""")
                "/user" -> jsonResponse(chain, 200, """{"login":"octocat"}""")
                else -> jsonResponse(chain, 404, """{}""")
            }
        }
        val result = GitHubRemoteProbe(client).probe(validToken, "Owner/Repo")
        assertTrue(result is ValidationResult.Valid)
        val valid = result as ValidationResult.Valid
        assertEquals(ProbeStatus.PARTIAL, valid.probeStatus)
        assertTrue(valid.rir006Gap)
        assertEquals("github:owner/repo", valid.canonicalRepoId)
        assertEquals("octocat", valid.githubAccountLogin)
        assertNotNull(valid.expiresAtEpochMs)
        assertEquals(listOf("contents:read"), valid.detectedScopes)
    }

    @Test
    fun `renamed or mismatched full_name fails closed with REPO_MISMATCH`() = runTest {
        val client = clientReturning { chain ->
            jsonResponse(chain, 200, """{"full_name":"attacker/other-repo"}""")
        }
        val result = GitHubRemoteProbe(client).probe(validToken, "owner/repo")
        assertTrue(result is ValidationResult.RemoteError)
        assertEquals(
            RemoteErrorKind.REPO_MISMATCH,
            (result as ValidationResult.RemoteError).kind,
        )
    }

    @Test
    fun `branch read 403 fails validation even when repo metadata succeeded`() = runTest {
        val client = clientReturning { chain ->
            when (chain.request().url.encodedPath) {
                "/repos/owner/repo" -> jsonResponse(chain, 200, """{"full_name":"owner/repo"}""")
                "/repos/owner/repo/branches" -> jsonResponse(chain, 403, """{"message":"Forbidden"}""")
                else -> jsonResponse(chain, 404, "{}")
            }
        }
        val result = GitHubRemoteProbe(client).probe(validToken, "owner/repo")
        assertTrue(result is ValidationResult.RemoteError)
        assertEquals(
            RemoteErrorKind.FORBIDDEN,
            (result as ValidationResult.RemoteError).kind,
        )
    }

    @Test
    fun `user endpoint 403 does not fail fine-grained PAT validation`() = runTest {
        val client = clientReturning { chain ->
            when (chain.request().url.encodedPath) {
                "/repos/owner/repo" -> jsonResponse(chain, 200, """{"full_name":"owner/repo"}""")
                "/repos/owner/repo/branches" -> jsonResponse(chain, 200, """[]""")
                "/user" -> jsonResponse(chain, 403, """{"message":"Resource not accessible"}""")
                else -> jsonResponse(chain, 404, "{}")
            }
        }
        val result = GitHubRemoteProbe(client).probe(validToken, "owner/repo")
        assertTrue(result is ValidationResult.Valid)
        assertNull((result as ValidationResult.Valid).githubAccountLogin)
    }

    @Test
    fun `403 with zero rate limit remaining maps to RATE_LIMITED`() = runTest {
        val client = clientReturning { chain ->
            jsonResponse(
                chain,
                403,
                """{"message":"rate limit"}""",
                mapOf("X-RateLimit-Remaining" to "0"),
            )
        }
        val result = GitHubRemoteProbe(client).probe(validToken, "owner/repo")
        assertTrue(result is ValidationResult.RemoteError)
        assertEquals(
            RemoteErrorKind.RATE_LIMITED,
            (result as ValidationResult.RemoteError).kind,
        )
    }

    @Test
    fun `IOException maps to NETWORK error`() = runTest {
        val client = clientReturning { _ -> throw IOException("offline") }
        val result = GitHubRemoteProbe(client).probe(validToken, "owner/repo")
        assertTrue(result is ValidationResult.RemoteError)
        assertEquals(
            RemoteErrorKind.NETWORK,
            (result as ValidationResult.RemoteError).kind,
        )
    }

    @Test
    fun `parses ISO-8601 and GitHub UTC expiration headers`() {
        val probe = GitHubRemoteProbe()
        assertNotNull(probe.parseExpirationHeader("2027-01-15T12:00:00Z"))
        assertNotNull(probe.parseExpirationHeader("2027-01-15 12:00:00 UTC"))
        assertNull(probe.parseExpirationHeader("not-a-date"))
        assertNull(probe.parseExpirationHeader(null))
    }
}
