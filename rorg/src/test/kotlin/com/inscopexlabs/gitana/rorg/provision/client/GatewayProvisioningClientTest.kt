package com.inscopexlabs.gitana.rorg.provision.client

import com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningErrorKind
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class GatewayProvisioningClientTest {

    private val origin = "https://rorg-gw.example.workers.dev"
    private val keyId = "ck_test_1"
    private val keyBytes = ByteArray(32) { (it + 7).toByte() }
    private val fixedTs = 1_760_000_000L
    private val samplePat = "github_pat_" + "Z".repeat(40)

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private data class CapturedRequest(
        val method: String,
        val encodedPath: String,
        val keyId: String?,
        val timestamp: String?,
        val nonce: String?,
        val signature: String?,
        val rawBody: String,
    )

    private fun buildClient(
        handler: (CapturedRequest, Request) -> Response,
    ): Pair<GatewayProvisioningClient, MutableList<CapturedRequest>> {
        val captured = mutableListOf<CapturedRequest>()
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val bodyString = req.body?.let { body ->
                Buffer().also { body.writeTo(it) }.readUtf8()
            }.orEmpty()
            val snap = CapturedRequest(
                method = req.method,
                encodedPath = req.url.encodedPath,
                keyId = req.header("X-RORG-Key-Id"),
                timestamp = req.header("X-RORG-Timestamp"),
                nonce = req.header("X-RORG-Nonce"),
                signature = req.header("X-RORG-Signature"),
                rawBody = bodyString,
            )
            captured.add(snap)
            handler(snap, req)
        }
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        return GatewayProvisioningClient(okHttp, clockSeconds = { fixedTs }) to captured
    }

    private fun jsonResponse(req: Request, code: Int, body: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Test")
            .body(body.toResponseBody(jsonMedia))
            .build()

    private fun assertValidControlSignature(snap: CapturedRequest) {
        assertEquals(keyId, snap.keyId)
        assertEquals(fixedTs.toString(), snap.timestamp)
        assertTrue((snap.nonce?.length ?: 0) >= 16)
        val expected = InstallationSecretsGenerator.signControlRequest(
            controlKeyBytes = keyBytes,
            method = snap.method,
            pathWithSortedQuery = snap.encodedPath,
            timestampSeconds = fixedTs,
            nonce = snap.nonce!!,
            rawBody = snap.rawBody,
        )
        assertEquals(expected, snap.signature)
    }

    @Test
    fun rejectsInsecureHttpAndNonRootOrigins() = runTest {
        val (client, captured) = buildClient { _, req -> jsonResponse(req, 200, "{}") }
        val badUrls = listOf(
            "http://rorg-gw.example.workers.dev",
            "https://rorg-gw.example.workers.dev/subpath",
            "https://rorg-gw.example.workers.dev?x=1",
            "ftp://rorg-gw.example.workers.dev",
        )
        for (url in badUrls) {
            val res = client.listCredentials(url, keyId, keyBytes)
            assertTrue(res is ProvisioningClientResult.Failure)
            assertEquals(ProvisioningErrorKind.INSECURE_TRANSPORT, (res as ProvisioningClientResult.Failure).error.kind)
        }
        assertTrue(captured.isEmpty())
    }

    @Test
    fun signsAllFiveCredentialEndpointsAccordingToP12() = runTest {
        val viewJson = """
            {
              "credentialId": "cred_1",
              "credentialVersion": 2,
              "canonicalRepoId": "github:inscopexlabs/gitana",
              "displayName": "gitana-ro",
              "tokenType": "fine_grained_pat",
              "expectedPermissions": ["contents:read"],
              "status": "ACTIVE",
              "probeStatus": "PASSED_PROBES",
              "createdAt": "2026-12-25T00:00:00Z",
              "updatedAt": "2026-12-25T00:01:00Z",
              "lastValidatedAt": "2026-12-25T00:01:00Z",
              "revokedGrants": 1
            }
        """.trimIndent()
        val (client, captured) = buildClient { snap, req ->
            when {
                snap.method == "POST" && snap.encodedPath == "/v1/admin/credentials" ->
                    jsonResponse(req, 201, viewJson)
                snap.method == "GET" && snap.encodedPath == "/v1/admin/credentials" ->
                    jsonResponse(req, 200, """{"credentials":[$viewJson]}""")
                snap.method == "PUT" && snap.encodedPath == "/v1/admin/credentials/cred_1" ->
                    jsonResponse(req, 200, viewJson)
                snap.method == "POST" && snap.encodedPath == "/v1/admin/credentials/cred_1/validate" ->
                    jsonResponse(req, 200, viewJson)
                snap.method == "POST" && snap.encodedPath == "/v1/admin/credentials/cred_1/revoke" ->
                    jsonResponse(req, 200, viewJson.replace("\"ACTIVE\"", "\"REVOKED\""))
                else -> jsonResponse(req, 404, "{}")
            }
        }

        assertTrue(
            client.provisionCredential(
                baseUrl = origin,
                controlKeyId = keyId,
                controlKeyBytes = keyBytes,
                credentialId = "cred_1",
                canonicalRepoId = "github:inscopexlabs/gitana",
                displayName = "gitana-ro",
                tokenType = "fine_grained_pat",
                patValue = samplePat,
                expectedPermissions = listOf("contents:read"),
                expiresAtIso = null,
                transferId = "tx_1",
            ) is ProvisioningClientResult.Success,
        )
        val listed = client.listCredentials(origin, keyId, keyBytes)
        assertTrue(listed is ProvisioningClientResult.Success)
        assertEquals(1, (listed as ProvisioningClientResult.Success).value.size)

        val replaced = client.replaceCredential(
            baseUrl = origin,
            controlKeyId = keyId,
            controlKeyBytes = keyBytes,
            credentialId = "cred_1",
            canonicalRepoId = "github:inscopexlabs/gitana",
            displayName = "gitana-ro-v2",
            tokenType = "fine_grained_pat",
            patValue = samplePat,
            expectedPermissions = listOf("contents:read"),
            expiresAtIso = "2027-01-01T00:00:00Z",
            transferId = "tx_2",
        )
        assertTrue(replaced is ProvisioningClientResult.Success)
        assertEquals(1, (replaced as ProvisioningClientResult.Success).value.revokedGrants)

        assertTrue(client.validateCredential(origin, keyId, keyBytes, "cred_1") is ProvisioningClientResult.Success)
        val revoked = client.revokeCredential(origin, keyId, keyBytes, "cred_1")
        assertTrue(revoked is ProvisioningClientResult.Success)
        assertEquals("REVOKED", (revoked as ProvisioningClientResult.Success).value.status)

        assertEquals(5, captured.size)
        captured.forEach { assertValidControlSignature(it) }
    }

    @Test
    fun mapsContractErrorCodesAndNeverLeaksPat() = runTest {
        val cases = listOf(
            Triple(400, "CLASSIC_PAT_REJECTED", ProvisioningErrorKind.CLASSIC_PAT_REJECTED),
            Triple(409, "CREDENTIAL_EXISTS", ProvisioningErrorKind.CREDENTIAL_EXISTS),
            Triple(409, "REPO_MISMATCH", ProvisioningErrorKind.REPO_MISMATCH),
            Triple(403, "PAT_VALIDATION_FAILED", ProvisioningErrorKind.PAT_VALIDATION_FAILED),
            Triple(401, "AUTH_INVALID", ProvisioningErrorKind.AUTH_INVALID),
            Triple(429, "RATE_LIMITED", ProvisioningErrorKind.RATE_LIMITED),
        )
        for ((httpCode, errorCode, expectedKind) in cases) {
            val (client, _) = buildClient { _, req ->
                jsonResponse(
                    req,
                    httpCode,
                    """{"error":{"code":"$errorCode","message":"Refused by gateway.","retryable":${httpCode == 429}}}""",
                )
            }
            val res = client.provisionCredential(
                baseUrl = origin,
                controlKeyId = keyId,
                controlKeyBytes = keyBytes,
                credentialId = "cred_1",
                canonicalRepoId = "github:inscopexlabs/gitana",
                displayName = "gitana-ro",
                tokenType = "fine_grained_pat",
                patValue = samplePat,
                expectedPermissions = listOf("contents:read"),
                expiresAtIso = null,
                transferId = "tx_1",
            )
            val err = (res as ProvisioningClientResult.Failure).error
            assertEquals(expectedKind, err.kind)
            assertEquals(errorCode, err.errorCode)
            assertEquals(httpCode, err.httpCode)
            assertFalse(err.message.contains(samplePat))
        }
    }

    @Test
    fun mapsIoExceptionToRetryableNetworkErrorWithoutLeakingPat() = runTest {
        val (client, _) = buildClient { _, _ -> throw IOException("Reset while sending $samplePat") }
        val res = client.provisionCredential(
            baseUrl = origin,
            controlKeyId = keyId,
            controlKeyBytes = keyBytes,
            credentialId = "cred_1",
            canonicalRepoId = "github:inscopexlabs/gitana",
            displayName = "gitana-ro",
            tokenType = "fine_grained_pat",
            patValue = samplePat,
            expectedPermissions = listOf("contents:read"),
            expiresAtIso = null,
            transferId = "tx_1",
        )
        val err = (res as ProvisioningClientResult.Failure).error
        assertEquals(ProvisioningErrorKind.NETWORK_ERROR, err.kind)
        assertTrue(err.retryable)
        assertFalse(err.message.contains(samplePat))
    }

    @Test
    fun rejectsUnsafeCredentialIdPathSegment() = runTest {
        val (client, captured) = buildClient { _, req -> jsonResponse(req, 200, "{}") }
        val res = client.revokeCredential(origin, keyId, keyBytes, "../admin/register")
        assertTrue(res is ProvisioningClientResult.Failure)
        assertTrue(captured.isEmpty())
    }
}
