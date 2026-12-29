package com.inscopexlabs.gitana.rorg.validator

import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPatReadOnlyVerifierTest {

    private val token = "github_pat_" + "A".repeat(40)
    private val sent = mutableListOf<String>()

    private fun verifier(
        private: Boolean = true,
        listed: List<String> = listOf("acme/repo"),
        probe: Pair<Int, String> = 403 to """{"message":"Resource not accessible by personal access token"}""",
    ): GitHubPatReadOnlyVerifier {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request: Request = chain.request()
            sent += request.method + " " + request.url.encodedPath
            val (code, body) = when {
                request.method == "POST" -> probe
                request.url.encodedPath == "/user/repos" -> 200 to listed.joinToString(",", "[", "]") {
                    """{"full_name":"$it","private":true}"""
                }
                else -> 200 to """{"full_name":"acme/repo","private":$private}"""
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("x")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        return GitHubPatReadOnlyVerifier(client)
    }

    @Test
    fun `verifies a single-repository token refused on all six probes`() = runTest {
        val result = verifier().verify(token, "github:acme/repo")

        assertTrue(result is PatVerificationResult.Verified)
        assertEquals(6, sent.count { it.startsWith("POST") })
    }

    @Test
    fun `refuses extra private repositories before sending any write request`() = runTest {
        val result = verifier(listed = listOf("acme/repo", "acme/other")).verify(token, "github:acme/repo")

        assertTrue(result is PatVerificationResult.AmbiguousRefused)
        assertEquals(0, sent.count { it.startsWith("POST") })
    }

    @Test
    fun `refuses a public repository`() = runTest {
        val result = verifier(private = false).verify(token, "github:acme/repo")

        assertTrue(result is PatVerificationResult.AmbiguousRefused)
        assertEquals(1, sent.size)
    }

    @Test
    fun `treats a validation error as write capability and stops`() = runTest {
        val result = verifier(probe = 422 to "{}").verify(token, "github:acme/repo")

        assertTrue(result is PatVerificationResult.FailedWriteCapable)
        assertEquals(1, sent.count { it.startsWith("POST") })
    }

    @Test
    fun `refuses any other probe response`() = runTest {
        val result = verifier(probe = 404 to "{}").verify(token, "github:acme/repo")

        assertTrue(result is PatVerificationResult.AmbiguousRefused)
    }
}
