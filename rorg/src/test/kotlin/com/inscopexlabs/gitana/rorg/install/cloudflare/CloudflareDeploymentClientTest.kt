package com.inscopexlabs.gitana.rorg.install.cloudflare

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
import java.io.IOException

class CloudflareDeploymentClientTest {

    private fun clientWithHandler(handler: (Request) -> Response): CloudflareDeploymentClient {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain -> handler(chain.request()) }
            .build()
        return CloudflareDeploymentClient(client = okHttp)
    }

    private fun jsonResponse(request: Request, code: Int, json: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(json.toResponseBody("application/json".toMediaType()))
            .build()

    @Test
    fun `listAccounts and getWorkersSubdomain parse valid envelopes`() = runTest {
        val client = clientWithHandler { req ->
            when {
                req.url.encodedPath.endsWith("/accounts") -> {
                    assertEquals("Bearer cf-test-tok", req.header("Authorization"))
                    jsonResponse(
                        req,
                        200,
                        """{"success":true,"result":[{"id":"acc_1","name":"My Account"}]}""",
                    )
                }
                req.url.encodedPath.endsWith("/workers/subdomain") -> jsonResponse(
                    req,
                    200,
                    """{"success":true,"result":{"subdomain":"my-sub"}}""",
                )
                else -> jsonResponse(req, 404, """{"success":false}""")
            }
        }

        val accounts = client.listAccounts("cf-test-tok") as CloudflareResult.Success
        assertEquals(1, accounts.value.size)
        assertEquals("acc_1", accounts.value.first().accountId)

        val sub = client.getWorkersSubdomain("cf-test-tok", "acc_1") as CloudflareResult.Success
        assertEquals("my-sub", sub.value)
        assertEquals(
            "https://rorg-gw.my-sub.workers.dev",
            client.buildWorkersDevUrl("rorg-gw", sub.value),
        )
    }

    @Test
    fun `createOrFindD1Database reuses existing database and creates when missing`() = runTest {
        val createdPaths = mutableListOf<String>()
        val client = clientWithHandler { req ->
            when {
                req.method == "GET" && req.url.queryParameter("name") == "existing-db" -> jsonResponse(
                    req,
                    200,
                    """{"success":true,"result":[{"name":"existing-db","uuid":"uuid-existing"}]}""",
                )
                req.method == "GET" && req.url.queryParameter("name") == "new-db" -> jsonResponse(
                    req,
                    200,
                    """{"success":true,"result":[]}""",
                )
                req.method == "POST" && req.url.encodedPath.endsWith("/d1/database") -> {
                    createdPaths += req.url.encodedPath
                    jsonResponse(
                        req,
                        200,
                        """{"success":true,"result":{"uuid":"uuid-new"}}""",
                    )
                }
                else -> jsonResponse(req, 404, """{"success":false}""")
            }
        }

        val existing = client.createOrFindD1Database("tok", "acc_1", "existing-db") as CloudflareResult.Success
        assertEquals("uuid-existing", existing.value)
        assertTrue(createdPaths.isEmpty())

        val created = client.createOrFindD1Database("tok", "acc_1", "new-db") as CloudflareResult.Success
        assertEquals("uuid-new", created.value)
        assertEquals(1, createdPaths.size)
    }

    @Test
    fun `workerExists returns false on 404 and true on 200`() = runTest {
        val client = clientWithHandler { req ->
            if (req.url.encodedPath.contains("/free-name/")) {
                jsonResponse(req, 404, """{"success":false}""")
            } else {
                jsonResponse(req, 200, """{"success":true,"result":{}}""")
            }
        }
        assertFalse((client.workerExists("tok", "acc_1", "free-name") as CloudflareResult.Success).value)
        assertTrue((client.workerExists("tok", "acc_1", "taken-name") as CloudflareResult.Success).value)
    }

    @Test
    fun `uploadWorkerModule sends multipart ES modules and D1 binding metadata`() = runTest {
        var sawMultipart = false
        val client = clientWithHandler { req ->
            sawMultipart = req.body?.contentType()?.type == "multipart"
            jsonResponse(req, 200, """{"success":true,"result":{}}""")
        }
        val bundle = WorkerBundle(
            modules = mapOf(
                "worker.mjs" to "export default { fetch() { return new Response('ok'); } };",
                "adapters/cloudflare-d1-store.mjs" to "export function createD1Store() {}",
            ),
            migrationSql = "-- comment\nCREATE TABLE IF NOT EXISTS t (id INT);\nCREATE INDEX idx_t ON t(id);",
        )
        assertEquals(2, bundle.migrationStatements().size)
        val res = client.uploadWorkerModule("tok", "acc_1", "rorg-gw", "d1-uuid", bundle)
        assertTrue(res is CloudflareResult.Success)
        assertTrue(sawMultipart)
    }

    @Test
    fun `maps 401, 403, 429, and IOException without leaking token`() = runTest {
        val token = "super-secret-cf-token"
        val statusToExpected = listOf(
            401 to (InstallationErrorKind.CLOUDFLARE_UNAUTHORIZED to false),
            403 to (InstallationErrorKind.CLOUDFLARE_FORBIDDEN to false),
            429 to (InstallationErrorKind.CLOUDFLARE_RATE_LIMITED to true),
        )
        for ((code, expected) in statusToExpected) {
            val client = clientWithHandler { req ->
                jsonResponse(req, code, """{"success":false,"errors":[{"code":$code,"message":"denied"}]}""")
            }
            val res = client.listAccounts(token) as CloudflareResult.Failure
            assertEquals(expected.first, res.kind)
            assertEquals(expected.second, res.retryable)
            assertFalse(res.message.contains(token))
        }

        val networkClient = clientWithHandler { throw IOException("offline") }
        val netRes = networkClient.listAccounts(token) as CloudflareResult.Failure
        assertEquals(InstallationErrorKind.NETWORK_ERROR, netRes.kind)
        assertTrue(netRes.retryable)
    }
}
