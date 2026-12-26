package com.inscopexlabs.gitana.rorg.install.crypto

import com.inscopexlabs.gitana.rorg.provision.client.GatewayProvisioningClient
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies exact Kotlin/JS contract parity against `modules/rorg/gateway/test/shared-vectors.json`
 * (`Issue 14`).
 */
class SharedContractVectorsTest {

    private fun loadVectors(): JSONObject {
        val candidates = listOf(
            File("modules/rorg/gateway/test/shared-vectors.json"),
            File("../modules/rorg/gateway/test/shared-vectors.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate shared-vectors.json from ${File(".").absolutePath}")
        return JSONObject(file.readText(Charsets.UTF_8))
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    @Test
    fun `kotlin crypto matches shared JS vectors byte for byte`() {
        val vectors = loadVectors()

        val shaVec = vectors.getJSONObject("sha256")
        assertEquals(
            shaVec.getString("expectedHex"),
            InstallationSecretsGenerator.sha256Hex(shaVec.getString("input")),
        )

        val b64Vec = vectors.getJSONObject("base64Url")
        val raw = hexToBytes(b64Vec.getString("rawBytesHex"))
        assertEquals(
            b64Vec.getString("expectedBase64Url"),
            InstallationSecretsGenerator.encodeBase64Url(raw),
        )

        val reqVec = vectors.getJSONObject("controlRequest")
        val reqSig = InstallationSecretsGenerator.signControlRequest(
            controlKeyBytes = hexToBytes(reqVec.getString("controlKeyHex")),
            method = reqVec.getString("method"),
            pathWithSortedQuery = reqVec.getString("pathWithSortedQuery"),
            timestampSeconds = reqVec.getString("timestamp").toLong(),
            nonce = reqVec.getString("nonce"),
            rawBody = reqVec.getString("rawBody"),
        )
        assertEquals(reqVec.getString("expectedSignature"), reqSig)

        val regVec = vectors.getJSONObject("registrationResponse")
        val regCheck = InstallationSecretsGenerator.verifyRegistrationResponseSignature(
            controlKeyBytes = hexToBytes(regVec.getString("controlKeyHex")),
            expectedKeyId = "ck_0123456789abcdef01234567",
            headerKeyId = "ck_0123456789abcdef01234567",
            headerTimestamp = regVec.getString("timestamp"),
            headerSignature = regVec.getString("expectedSignature"),
            registrationNonce = regVec.getString("registrationNonce"),
            rawResponseBody = regVec.getString("rawResponseBody"),
            nowEpochSeconds = regVec.getString("timestamp").toLong(),
        )
        assertTrue(regCheck is InstallationSecretsGenerator.SignatureVerificationResult.Valid)
    }

    @Test
    fun `provisioning client payload keys match gateway schema allowlist`() = runTest {
        val vectors = loadVectors()
        val allowed = mutableSetOf<String>()
        val allowedArr = vectors.getJSONArray("provisioningPayloadAllowedKeys")
        for (i in 0 until allowedArr.length()) allowed += allowedArr.getString(i)
        val required = mutableSetOf<String>()
        val reqArr = vectors.getJSONArray("provisioningPayloadRequiredKeys")
        for (i in 0 until reqArr.length()) required += reqArr.getString(i)

        var capturedBody = ""
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedBody = buf.readUtf8()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(201)
                    .message("Created")
                    .body(
                        """{"credentialId":"cred_01","credentialVersion":1,"canonicalRepoId":"github:acme/private-repo","displayName":"Acme","tokenType":"fine_grained_pat","expectedPermissions":["contents:read"],"status":"ACTIVE","probeStatus":"PASSED_PROBES"}"""
                            .toResponseBody("application/json".toMediaType()),
                    )
                    .build()
            }
            .build()

        val client = GatewayProvisioningClient(client = okHttp)
        client.provisionCredential(
            baseUrl = "https://gw.example.workers.dev",
            controlKeyId = "ck_1",
            controlKeyBytes = ByteArray(32) { 1 },
            credentialId = "cred_01",
            canonicalRepoId = "github:acme/private-repo",
            displayName = "Acme",
            tokenType = "fine_grained_pat",
            patValue = "github_pat_" + "A".repeat(40),
            expectedPermissions = listOf("contents:read"),
            expiresAtIso = null,
            transferId = "tx_01",
        )
        val sentKeys = JSONObject(capturedBody).keys().asSequence().toSet()
        assertTrue("Payload contains unknown keys: ${sentKeys - allowed}", allowed.containsAll(sentKeys))
        assertTrue("Payload missing required keys: ${required - sentKeys}", sentKeys.containsAll(required))
    }
}
