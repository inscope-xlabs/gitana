package com.inscopexlabs.gitana.rorg.access.client

import com.inscopexlabs.gitana.rorg.access.model.AccessDeliveryOutcome
import com.inscopexlabs.gitana.rorg.access.model.DataPlaneErrorKind
import com.inscopexlabs.gitana.rorg.access.model.MAX_FILE_RAW_BYTES
import com.inscopexlabs.gitana.rorg.access.model.RepoFileResult
import com.inscopexlabs.gitana.rorg.access.model.UNTRUSTED_CONTENT_MARKER
import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [RorgDataPlaneClient] (`P8.1`, `P8.4`): `RORG-DIRECT` and `RORG-LINK`
 * endpoints, GET-only transport, header separation, path validation, `SNAPSHOT_DEFERRED`,
 * untrusted-content headers, bounded raw downloads, and token redaction.
 */
class RorgDataPlaneClientTest {

    private val origin = "https://gw-data.example.workers.dev"
    private val directToken = "rorg_g_directSecretToken12345"
    private val linkToken = "rorg_l_linkSecretToken98765"
    private val linkBaseUrl = "$origin/v1/l/$linkToken"
    private val baseSha = "b".repeat(40)
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val octetType = "application/octet-stream".toMediaType()

    private fun mockClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain -> handler(chain.request()) }
            .build()

    private fun okJson(req: Request, body: String, trustHeader: String? = "untrusted"): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .apply {
                if (trustHeader != null) header("X-RORG-Content-Trust", trustHeader)
            }
            .body(body.toResponseBody(jsonType))
            .build()

    private fun okRaw(
        req: Request,
        bytes: ByteArray,
        blobSha: String = "blob_123",
        contentLengthHeader: Long? = bytes.size.toLong(),
    ): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "application/octet-stream")
            .header("X-RORG-Content-Trust", "untrusted")
            .header("X-RORG-Base-SHA", baseSha)
            .header("X-RORG-Blob-SHA", blobSha)
            .apply {
                if (contentLengthHeader != null) header("Content-Length", contentLengthHeader.toString())
            }
            .body(bytes.toResponseBody(octetType))
            .build()

    private fun errJson(
        req: Request,
        status: Int,
        code: String,
        message: String,
        retryAfter: String? = null,
    ): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("ERR")
            .apply {
                if (retryAfter != null) header("Retry-After", retryAfter)
            }
            .body("""{"error":{"code":"$code","message":"$message","requestId":"req_1","retryable":false}}""".toResponseBody(jsonType))
            .build()

    @Test
    fun `direct route uses GET and Bearer header across info, branches, commit, tree, file, and raw`() = runTest {
        val seen = mutableListOf<String>()
        val client = RorgDataPlaneClient(
            mockClient { req ->
                assertEquals("GET", req.method)
                assertEquals("Bearer $directToken", req.header("Authorization"))
                assertNull(req.url.queryParameter("token"))
                seen.add(req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: ""))
                when (req.url.encodedPath) {
                    "/v1/repo/info" -> okJson(
                        req,
                        """{"canonicalRepoId":"github:inscopexlabs/gitana","ref":"refs/heads/main","baseSha":"$baseSha","allowedPaths":["src"],"permissions":["read"],"expiresAt":"2026-12-27T15:00:00Z","routeMode":"direct","contentTrust":"untrusted"}""",
                    )
                    "/v1/repo/branches" -> okJson(
                        req,
                        """{"canonicalRepoId":"github:inscopexlabs/gitana","pinnedBaseSha":"$baseSha","branches":[{"name":"main","commitSha":"$baseSha","protected":true}],"nextPage":null,"contentTrust":"untrusted"}""",
                    )
                    "/v1/repo/commits/$baseSha" -> okJson(
                        req,
                        """{"canonicalRepoId":"github:inscopexlabs/gitana","baseSha":"$baseSha","commitSha":"$baseSha","message":"init","committedAt":"2026-12-27T10:00:00Z","treeSha":"${"c".repeat(40)}","parents":[],"contentTrust":"untrusted"}""",
                    )
                    "/v1/repo/tree" -> okJson(
                        req,
                        """{"canonicalRepoId":"github:inscopexlabs/gitana","baseSha":"$baseSha","path":"src","entries":[{"name":"App.kt","path":"src/App.kt","type":"file","sizeBytes":17,"sha":"blob_1"}],"nextCursor":"50","truncated":true,"contentTrust":"untrusted"}""",
                    )
                    "/v1/repo/file" -> {
                        if (req.url.queryParameter("format") == "raw") {
                            okRaw(req, "raw-bytes".toByteArray(), blobSha = "blob_raw_1")
                        } else {
                            okJson(
                                req,
                                """{"canonicalRepoId":"github:inscopexlabs/gitana","baseSha":"$baseSha","path":"src/App.kt","blobSha":"blob_1","sizeBytes":17,"encoding":"utf-8","content":"fun main() = Unit","sha256":"abc","truncated":false,"contentTrust":"untrusted"}""",
                            )
                        }
                    }
                    else -> errJson(req, 404, "NOT_FOUND", "nope")
                }
            },
        )

        val info = (client.getInfo(origin, directToken) as AccessDeliveryOutcome.Succeeded).value
        assertEquals(GrantRouteMode.DIRECT, info.routeMode)
        assertEquals(UNTRUSTED_CONTENT_MARKER, info.contentTrust)

        val branches = (client.listBranches(origin, directToken) as AccessDeliveryOutcome.Succeeded).value
        assertEquals("main", branches.branches.single().name)
        assertTrue(branches.branches.single().protectedBranch)

        val commit = (client.getCommit(origin, directToken, baseSha) as AccessDeliveryOutcome.Succeeded).value
        assertEquals(baseSha, commit.commitSha)

        val tree = (client.listTree(origin, directToken, path = "src", limit = 50) as AccessDeliveryOutcome.Succeeded).value
        assertEquals(1, tree.entries.size)
        assertTrue(tree.truncated)
        assertEquals("50", tree.nextCursor)

        val file = (client.getFile(origin, directToken, "src/App.kt") as AccessDeliveryOutcome.Succeeded).value
        assertTrue(file is RepoFileResult.Text)
        assertEquals("fun main() = Unit", (file as RepoFileResult.Text).file.content)
        assertEquals(UNTRUSTED_CONTENT_MARKER, file.file.contentTrust)

        val raw = (client.getFileRaw(origin, directToken, "src/App.kt") as AccessDeliveryOutcome.Succeeded).value
        assertArrayEquals("raw-bytes".toByteArray(), raw.bytes)
        assertEquals("blob_raw_1", raw.blobSha)
        assertEquals(UNTRUSTED_CONTENT_MARKER, raw.contentTrust)
        assertEquals(6, seen.size)
    }

    @Test
    fun `link route sends NO Authorization header and parses binary fallback`() = runTest {
        val client = RorgDataPlaneClient(
            mockClient { req ->
                assertEquals("GET", req.method)
                assertNull("Authorization must never be sent on RORG-LINK", req.header("Authorization"))
                assertTrue(req.url.encodedPath.startsWith("/v1/l/$linkToken/"))
                when {
                    req.url.encodedPath.endsWith("/info") -> okJson(
                        req,
                        """{"canonicalRepoId":"github:octocat/hello-world","ref":"main","baseSha":"$baseSha","allowedPaths":["README.md"],"permissions":["read"],"expiresAt":"2026-12-27T15:15:00Z","routeMode":"link","contentTrust":"untrusted"}""",
                    )
                    req.url.encodedPath.endsWith("/tree") -> okJson(
                        req,
                        """{"canonicalRepoId":"github:octocat/hello-world","baseSha":"$baseSha","path":"","entries":[{"name":"logo.bin","path":"logo.bin","type":"file","sizeBytes":4,"sha":"blob_bin"}],"nextCursor":null,"truncated":false,"contentTrust":"untrusted"}""",
                    )
                    req.url.encodedPath.endsWith("/file") -> okRaw(req, byteArrayOf(1, 0, 2, 3), blobSha = "blob_bin")
                    else -> errJson(req, 404, "NOT_FOUND", "missing")
                }
            },
        )

        val info = (client.getLinkInfo(linkBaseUrl) as AccessDeliveryOutcome.Succeeded).value
        assertEquals(GrantRouteMode.LINK, info.routeMode)
        assertEquals(UNTRUSTED_CONTENT_MARKER, info.contentTrust)

        val tree = (client.listLinkTree(linkBaseUrl) as AccessDeliveryOutcome.Succeeded).value
        assertEquals("logo.bin", tree.entries.single().name)

        val bin = (client.getLinkFile(linkBaseUrl, "logo.bin") as AccessDeliveryOutcome.Succeeded).value
        assertTrue(bin is RepoFileResult.Binary)
        assertArrayEquals(byteArrayOf(1, 0, 2, 3), (bin as RepoFileResult.Binary).file.bytes)
    }

    @Test
    fun `rejects insecure transport, query tokens, unsafe paths, and bad commit sha before network call`() = runTest {
        var calls = 0
        val client = RorgDataPlaneClient(
            mockClient {
                calls++
                error("Should not issue network call")
            },
        )

        assertEquals(
            DataPlaneErrorKind.INSECURE_TRANSPORT,
            (client.getInfo("http://gw.example.workers.dev", directToken) as AccessDeliveryOutcome.Failed).error.kind,
        )
        assertEquals(
            DataPlaneErrorKind.INSECURE_TRANSPORT,
            (client.getInfo("$origin?token=$directToken", directToken) as AccessDeliveryOutcome.Failed).error.kind,
        )
        assertEquals(
            DataPlaneErrorKind.INSECURE_TRANSPORT,
            (client.getLinkInfo("http://gw.example.workers.dev/v1/l/$linkToken") as AccessDeliveryOutcome.Failed).error.kind,
        )
        assertEquals(
            DataPlaneErrorKind.INSECURE_TRANSPORT,
            (client.getLinkInfo("$linkBaseUrl?extra=1") as AccessDeliveryOutcome.Failed).error.kind,
        )
        assertEquals(
            DataPlaneErrorKind.INVALID_REQUEST,
            (client.getCommit(origin, directToken, "not-a-sha") as AccessDeliveryOutcome.Failed).error.kind,
        )
        for (badPath in listOf("", "../etc/passwd", "src/%252e%252e/secret", "src\\App.kt", "/abs/path")) {
            assertEquals(
                DataPlaneErrorKind.INVALID_REQUEST,
                (client.getFile(origin, directToken, badPath) as AccessDeliveryOutcome.Failed).error.kind,
            )
        }
        assertEquals(0, calls)
    }

    @Test
    fun `maps SNAPSHOT_DEFERRED, grant errors, oversized raw files, bad trust header, and redacts secrets`() = runTest {
        val pat = "github_pat_${"Z".repeat(32)}"
        val client = RorgDataPlaneClient(
            mockClient { req ->
                when (req.url.encodedPath) {
                    "/v1/repo/snapshot",
                    "/v1/l/$linkToken/snapshot",
                    -> errJson(req, 501, "SNAPSHOT_DEFERRED", "Deferred in v1")
                    "/v1/repo/info" -> errJson(req, 403, "GRANT_SUSPENDED", "Suspended token $directToken and $pat")
                    "/v1/l/$linkToken/info" -> errJson(req, 403, "ROUTE_MISMATCH", "Bad URL $linkBaseUrl/info")
                    "/v1/repo/branches" -> okJson(req, """{"branches":[]}""", trustHeader = "trusted")
                    "/v1/repo/file" -> okRaw(req, byteArrayOf(1), contentLengthHeader = MAX_FILE_RAW_BYTES.toLong() + 1L)
                    "/v1/repo/tree" -> errJson(req, 429, "RATE_LIMITED", "slow down", retryAfter = "12")
                    else -> errJson(req, 403, "PATH_FORBIDDEN", "denied")
                }
            },
        )

        val directSnap = (client.requestSnapshot(origin, directToken) as AccessDeliveryOutcome.Failed).error
        assertEquals(DataPlaneErrorKind.SNAPSHOT_DEFERRED, directSnap.kind)
        assertEquals(501, directSnap.httpCode)

        val linkSnap = (client.requestLinkSnapshot(linkBaseUrl) as AccessDeliveryOutcome.Failed).error
        assertEquals(DataPlaneErrorKind.SNAPSHOT_DEFERRED, linkSnap.kind)

        val suspended = (client.getInfo(origin, directToken) as AccessDeliveryOutcome.Failed).error
        assertEquals(DataPlaneErrorKind.GRANT_SUSPENDED, suspended.kind)
        assertFalse(suspended.message.contains(directToken))
        assertFalse(suspended.message.contains(pat))
        assertTrue(suspended.message.contains("<REDACTED>"))

        val routeMismatch = (client.getLinkInfo(linkBaseUrl) as AccessDeliveryOutcome.Failed).error
        assertEquals(DataPlaneErrorKind.ROUTE_MISMATCH, routeMismatch.kind)
        assertFalse(routeMismatch.message.contains(linkToken))
        assertTrue(routeMismatch.message.contains("/v1/l/<REDACTED>/"))

        val badTrust = (client.listBranches(origin, directToken) as AccessDeliveryOutcome.Failed).error
        assertEquals(DataPlaneErrorKind.GATEWAY_ERROR, badTrust.kind)

        val tooBig = (client.getFileRaw(origin, directToken, "src/big.bin") as AccessDeliveryOutcome.Failed).error
        assertEquals(DataPlaneErrorKind.PAYLOAD_TOO_LARGE, tooBig.kind)

        val rateLimited = (client.listTree(origin, directToken) as AccessDeliveryOutcome.Failed).error
        assertEquals(DataPlaneErrorKind.RATE_LIMITED, rateLimited.kind)
        assertEquals(12, rateLimited.retryAfterSeconds)
    }
}
