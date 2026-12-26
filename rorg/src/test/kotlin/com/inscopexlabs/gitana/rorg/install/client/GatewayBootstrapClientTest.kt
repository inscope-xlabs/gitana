package com.inscopexlabs.gitana.rorg.install.client

import com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator
import com.inscopexlabs.gitana.rorg.install.model.InstallationErrorKind
import kotlinx.coroutines.test.runTest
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

class GatewayBootstrapClientTest {

    private val fixedNowSec = 1_766_700_000L

    private fun clientWithHandler(handler: (Request) -> Response): GatewayBootstrapClient {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain -> handler(chain.request()) }
            .build()
        return GatewayBootstrapClient(
            client = okHttp,
            clockSeconds = { fixedNowSec },
        )
    }

    private fun response(
        request: Request,
        code: Int,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "ERR")
        .apply {
            headers.forEach { (k, v) -> header(k, v) }
        }
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    @Test
    fun `rejects plaintext HTTP and URLs with path or query`() = runTest {
        val client = clientWithHandler { error("Should never issue request") }
        val httpHealth = client.checkHealth("http://rorg.demo.workers.dev") as GatewayClientResult.Failure
        assertEquals(InstallationErrorKind.INSECURE_TRANSPORT, httpHealth.kind)

        val badPath = client.checkHealth("https://rorg.demo.workers.dev/extra") as GatewayClientResult.Failure
        assertEquals(InstallationErrorKind.INSECURE_TRANSPORT, badPath.kind)
    }

    @Test
    fun `checkHealth parses valid v1 health payload`() = runTest {
        val client = clientWithHandler { req ->
            assertEquals("/v1/health", req.url.encodedPath)
            response(req, 200, """{"status":"ok","apiVersion":"v1","snapshotsSupported":false}""")
        }
        val res = client.checkHealth("https://rorg.demo.workers.dev") as GatewayClientResult.Success
        assertEquals("ok", res.value.status)
        assertEquals("v1", res.value.apiVersion)
        assertFalse(res.value.snapshotsSupported)
    }

    @Test
    fun `registerGateway accepts validly signed 201 and rejects forged signature`() = runTest {
        val secrets = InstallationSecretsGenerator.generate()
        val body = """{"gatewayId":"${secrets.gatewayId}","controlKeyId":"${secrets.controlKeyId}","apiVersion":"v1","registeredAt":"2026-12-25T00:00:00Z"}"""
        val canonical = InstallationSecretsGenerator.buildRegistrationResponseSignatureString(
            timestampHeader = fixedNowSec.toString(),
            registrationNonce = secrets.registrationNonce,
            rawResponseBody = body,
        )
        val validSig = "v1=${InstallationSecretsGenerator.hmacSha256Hex(secrets.controlKeyBytes, canonical)}"

        val okClient = clientWithHandler { req ->
            assertEquals("POST", req.method)
            assertEquals("/v1/admin/register", req.url.encodedPath)
            assertEquals("Bearer ${secrets.bootstrapTokenString()}", req.header("Authorization"))
            response(
                req,
                201,
                body,
                headers = mapOf(
                    "X-RORG-Key-Id" to secrets.controlKeyId,
                    "X-RORG-Timestamp" to fixedNowSec.toString(),
                    "X-RORG-Signature" to validSig,
                ),
            )
        }
        val okRes = okClient.registerGateway(
            baseUrl = "https://rorg.demo.workers.dev",
            gatewayId = secrets.gatewayId,
            controlKeyId = secrets.controlKeyId,
            controlKeyBytes = secrets.controlKeyBytes,
            bootstrapToken = secrets.bootstrapTokenString(),
            clientLabel = "Gitana Android",
            registrationNonce = secrets.registrationNonce,
        )
        assertTrue(okRes is GatewayClientResult.Success)

        val forgedClient = clientWithHandler { req ->
            response(
                req,
                201,
                body,
                headers = mapOf(
                    "X-RORG-Key-Id" to secrets.controlKeyId,
                    "X-RORG-Timestamp" to fixedNowSec.toString(),
                    "X-RORG-Signature" to "v1=" + "0".repeat(64),
                ),
            )
        }
        val forgedRes = forgedClient.registerGateway(
            baseUrl = "https://rorg.demo.workers.dev",
            gatewayId = secrets.gatewayId,
            controlKeyId = secrets.controlKeyId,
            controlKeyBytes = secrets.controlKeyBytes,
            bootstrapToken = secrets.bootstrapTokenString(),
            clientLabel = "Gitana Android",
            registrationNonce = secrets.registrationNonce,
        ) as GatewayClientResult.Failure
        assertEquals(InstallationErrorKind.REGISTRATION_SIGNATURE_INVALID, forgedRes.kind)
    }

    @Test
    fun `verifyIdentity sends valid P1_2_2_1 signed headers and parses identity`() = runTest {
        val secrets = InstallationSecretsGenerator.generate()
        val client = clientWithHandler { req ->
            val keyId = req.header("X-RORG-Key-Id")!!
            val ts = req.header("X-RORG-Timestamp")!!.toLong()
            val nonce = req.header("X-RORG-Nonce")!!
            val sig = req.header("X-RORG-Signature")!!
            val expectedSig = InstallationSecretsGenerator.signControlRequest(
                controlKeyBytes = secrets.controlKeyBytes,
                method = "GET",
                pathWithSortedQuery = "/v1/admin/identity",
                timestampSeconds = ts,
                nonce = nonce,
                rawBody = "",
            )
            assertEquals(secrets.controlKeyId, keyId)
            assertEquals(expectedSig, sig)
            response(
                req,
                200,
                """{"gatewayId":"${secrets.gatewayId}","apiVersion":"v1","cloudflareAccountHash":"abc123","keyVersion":"v1","controlKeyId":"${secrets.controlKeyId}","capabilities":{"readOnly":true,"snapshotsSupported":false,"routes":["direct","link"]},"serverTime":"2026-12-25T00:00:00Z"}""",
            )
        }
        val res = client.verifyIdentity(
            baseUrl = "https://rorg.demo.workers.dev",
            controlKeyId = secrets.controlKeyId,
            controlKeyBytes = secrets.controlKeyBytes,
        ) as GatewayClientResult.Success
        assertEquals(secrets.gatewayId, res.value.gatewayId)
        assertTrue(res.value.readOnly)
        assertFalse(res.value.snapshotsSupported)
        assertEquals(listOf("direct", "link"), res.value.routes)
    }
}
