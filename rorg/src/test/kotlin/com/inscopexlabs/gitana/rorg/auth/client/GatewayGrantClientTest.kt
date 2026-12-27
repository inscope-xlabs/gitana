package com.inscopexlabs.gitana.rorg.auth.client

import com.inscopexlabs.gitana.rorg.auth.model.CredentialSelection
import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import com.inscopexlabs.gitana.rorg.auth.model.GrantStatus
import com.inscopexlabs.gitana.rorg.auth.model.GrantVisibility
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthErrorKind
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRequest
import com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [GatewayGrantClient] (`P6.2`, `P6.5`): all 7 signed endpoints, sorted query
 * canonicalization, HTTPS-only enforcement, unsafe ID rejection, and token redaction.
 */
class GatewayGrantClientTest {

    private val origin = "https://gw-auth.example.workers.dev"
    private val keyId = "ck_grant_test"
    private val keyBytes = ByteArray(32) { (it + 7).toByte() }
    private val baseSha = "a".repeat(40)
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun grantJson(
        id: String = "gr_01",
        status: String = "active",
        routeMode: String = "direct",
        grantToken: String? = null,
        linkBaseUrl: String? = null,
    ): String = buildString {
        append("{")
        append("\"grantId\":\"$id\",")
        append("\"gatewayId\":\"gw_1\",")
        append("\"taskId\":\"task_1\",")
        append("\"canonicalRepoId\":\"github:inscopexlabs/gitana\",")
        append("\"visibility\":\"private\",")
        append("\"credentialId\":\"cred_1\",")
        append("\"credentialVersion\":1,")
        append("\"ref\":\"refs/heads/main\",")
        append("\"baseSha\":\"$baseSha\",")
        append("\"allowedPaths\":[\"src\"],")
        append("\"permissions\":[\"read\"],")
        append("\"routeMode\":\"$routeMode\",")
        append("\"status\":\"$status\",")
        append("\"createdAt\":\"2026-12-26T12:00:00Z\",")
        append("\"expiresAt\":\"2026-12-26T13:00:00Z\"")
        if (grantToken != null) append(",\"grantToken\":\"$grantToken\"")
        if (linkBaseUrl != null) append(",\"linkBaseUrl\":\"$linkBaseUrl\"")
        append("}")
    }

    private fun mockClient(handler: (Request, String) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                handler(req, buf.readUtf8())
            }
            .build()

    private fun jsonResponse(req: Request, status: Int, body: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message(if (status < 400) "OK" else "ERR")
            .body(body.toResponseBody(jsonType))
            .build()

    @Test
    fun `signs all seven task grant endpoints per P1_2 section 2_1 including sorted query`() = runTest {
        val seen = mutableListOf<String>()
        val client = mockClient { req, body ->
            val pathWithQuery = req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
            seen.add("${req.method} $pathWithQuery")
            val ts = req.header("X-RORG-Timestamp")!!.toLong()
            val nonce = req.header("X-RORG-Nonce")!!
            val expectedSig = InstallationSecretsGenerator.signControlRequest(
                controlKeyBytes = keyBytes,
                method = req.method,
                pathWithSortedQuery = pathWithQuery,
                timestampSeconds = ts,
                nonce = nonce,
                rawBody = body,
            )
            assertEquals(keyId, req.header("X-RORG-Key-Id"))
            assertEquals(expectedSig, req.header("X-RORG-Signature"))
            assertFalse("Must never include agentIdentity", body.contains("agentIdentity"))

            when {
                req.method == "POST" && req.url.encodedPath == "/v1/admin/grants" ->
                    jsonResponse(req, 201, grantJson(grantToken = "rorg_g_secret_once"))
                req.method == "GET" && req.url.encodedPath == "/v1/admin/grants" ->
                    jsonResponse(req, 200, "{\"grants\":[${grantJson()}],\"nextCursor\":null}")
                req.method == "GET" && req.url.encodedPath == "/v1/admin/grants/gr_01" ->
                    jsonResponse(req, 200, grantJson())
                req.method == "POST" && req.url.encodedPath == "/v1/admin/grants/gr_01/validate" ->
                    jsonResponse(req, 200, grantJson().dropLast(1) + ",\"valid\":true}")
                req.method == "POST" && req.url.encodedPath == "/v1/admin/grants/gr_01/suspend" ->
                    jsonResponse(req, 200, grantJson(status = "suspended"))
                req.method == "POST" && req.url.encodedPath == "/v1/admin/grants/gr_01/resume" ->
                    jsonResponse(req, 200, grantJson(status = "active"))
                req.method == "POST" && req.url.encodedPath == "/v1/admin/grants/gr_01/revoke" ->
                    jsonResponse(req, 200, grantJson(status = "revoked"))
                else -> error("Unexpected request: ${req.method} $pathWithQuery")
            }
        }

        val api = GatewayGrantClient(client = client, clockSeconds = { 1_760_000_000L })
        val req = TaskGrantRequest(
            taskId = "task_1",
            canonicalRepoId = "github:inscopexlabs/gitana",
            visibility = GrantVisibility.PRIVATE,
            credentialSelection = CredentialSelection.Explicit("cred_1"),
            ref = "refs/heads/main",
            baseSha = baseSha,
            allowedPaths = listOf("src"),
            routeMode = GrantRouteMode.DIRECT,
        )

        val created = api.createGrant(origin, keyId, keyBytes, req) as GrantClientResult.Success
        assertEquals("rorg_g_secret_once", created.value.grantToken)
        assertNull(created.value.linkBaseUrl)
        assertFalse(created.value.toString().contains("rorg_g_secret_once"))

        val listed = api.listGrants(origin, keyId, keyBytes, taskId = "task_1", status = GrantStatus.ACTIVE) as GrantClientResult.Success
        assertEquals(1, listed.value.size)

        assertTrue(api.getGrant(origin, keyId, keyBytes, "gr_01") is GrantClientResult.Success)
        val validated = api.validateGrant(origin, keyId, keyBytes, "gr_01") as GrantClientResult.Success
        assertTrue(validated.value.valid)
        assertEquals(GrantStatus.SUSPENDED, (api.suspendGrant(origin, keyId, keyBytes, "gr_01") as GrantClientResult.Success).value.status)
        assertEquals(GrantStatus.ACTIVE, (api.resumeGrant(origin, keyId, keyBytes, "gr_01") as GrantClientResult.Success).value.status)
        assertEquals(GrantStatus.REVOKED, (api.revokeGrant(origin, keyId, keyBytes, "gr_01") as GrantClientResult.Success).value.status)

        assertEquals(
            listOf(
                "POST /v1/admin/grants",
                "GET /v1/admin/grants?status=active&taskId=task_1",
                "GET /v1/admin/grants/gr_01",
                "POST /v1/admin/grants/gr_01/validate",
                "POST /v1/admin/grants/gr_01/suspend",
                "POST /v1/admin/grants/gr_01/resume",
                "POST /v1/admin/grants/gr_01/revoke",
            ),
            seen,
        )
    }

    @Test
    fun `rejects plaintext HTTP, non-root origin, and unsafe grantId`() = runTest {
        val api = GatewayGrantClient(client = mockClient { _, _ -> error("Should not hit network") })
        val httpRes = api.getGrant("http://gw.example.workers.dev", keyId, keyBytes, "gr_01")
        assertEquals(TaskAuthErrorKind.INSECURE_TRANSPORT, (httpRes as GrantClientResult.Failure).error.kind)

        val pathRes = api.getGrant("https://gw.example.workers.dev/sub", keyId, keyBytes, "gr_01")
        assertEquals(TaskAuthErrorKind.INSECURE_TRANSPORT, (pathRes as GrantClientResult.Failure).error.kind)

        val idRes = api.revokeGrant(origin, keyId, keyBytes, "../evil")
        assertEquals(TaskAuthErrorKind.INVALID_REQUEST, (idRes as GrantClientResult.Failure).error.kind)
    }

    @Test
    fun `maps contract errors and redacts leaked grant or link tokens`() = runTest {
        val client = mockClient { req, _ ->
            jsonResponse(
                req,
                409,
                "{\"error\":{\"code\":\"CREDENTIAL_AMBIGUOUS\",\"message\":\"Leak rorg_l_supersecret123456\",\"retryable\":false}}",
            )
        }
        val api = GatewayGrantClient(client = client)
        val req = TaskGrantRequest(
            taskId = "task_1",
            canonicalRepoId = "github:inscopexlabs/gitana",
            visibility = GrantVisibility.PRIVATE,
            credentialSelection = CredentialSelection.Inherit,
            baseSha = baseSha,
            allowedPaths = listOf("src"),
            routeMode = GrantRouteMode.LINK,
            ttlSeconds = 900,
        )
        val failure = api.createGrant(origin, keyId, keyBytes, req) as GrantClientResult.Failure
        assertEquals(TaskAuthErrorKind.CREDENTIAL_AMBIGUOUS, failure.error.kind)
        assertFalse(failure.error.message.contains("rorg_l_supersecret123456"))
        assertTrue(failure.error.message.contains("<REDACTED>"))
        assertNotNull(failure.error.errorCode)
    }
}
