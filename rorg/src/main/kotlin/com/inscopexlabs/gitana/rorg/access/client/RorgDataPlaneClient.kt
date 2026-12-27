package com.inscopexlabs.gitana.rorg.access.client

import com.inscopexlabs.gitana.rorg.access.model.AccessDeliveryOutcome
import com.inscopexlabs.gitana.rorg.access.model.AccessRedaction
import com.inscopexlabs.gitana.rorg.access.model.DataPlaneError
import com.inscopexlabs.gitana.rorg.access.model.DataPlaneErrorKind
import com.inscopexlabs.gitana.rorg.access.model.MAX_FILE_RAW_BYTES
import com.inscopexlabs.gitana.rorg.access.model.RepoBranchView
import com.inscopexlabs.gitana.rorg.access.model.RepoBranchesPage
import com.inscopexlabs.gitana.rorg.access.model.RepoCommitView
import com.inscopexlabs.gitana.rorg.access.model.RepoFileJson
import com.inscopexlabs.gitana.rorg.access.model.RepoFileRaw
import com.inscopexlabs.gitana.rorg.access.model.RepoFileResult
import com.inscopexlabs.gitana.rorg.access.model.RepoInfoView
import com.inscopexlabs.gitana.rorg.access.model.RepoTreeEntry
import com.inscopexlabs.gitana.rorg.access.model.RepoTreePage
import com.inscopexlabs.gitana.rorg.access.model.UNTRUSTED_CONTENT_MARKER
import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Strictly read-only HTTPS client for the RORG Data Plane (`P8.1`, `P1.2` §3.5).
 *
 * Supports both:
 * - `RORG-DIRECT` (`/v1/repo/...`) using `Authorization: Bearer <grantToken>` (never `?token=`).
 * - `RORG-LINK` (`/v1/l/{linkToken}/...`) using the URL token (never `Authorization`).
 *
 * Security invariants:
 * - HTTPS-only origin and link URL validation; redirects disabled.
 * - `GET` only; no mutating HTTP methods exist on this client.
 * - Client-side canonical path validation (blocks `..`, `\`, NUL, `%252e`, leading `/`).
 * - Bounded raw reads (max 5 MiB per `P1.2` §4.3).
 * - Enforces `X-RORG-Content-Trust: untrusted` whenever present and always stamps
 *   returned models as untrusted.
 * - Redacts grant tokens, link tokens, `/v1/l/<REDACTED>/`, and PATs from all errors.
 */
open class RorgDataPlaneClient(
    private val client: OkHttpClient = defaultClient(),
) {
    companion object {
        private const val TIMEOUT_SECONDS = 15L
        private const val MAX_PATH_BYTES = 1024
        private const val MAX_PATH_SEGMENTS = 32
        private const val TREE_MAX_LIMIT = 100
        private const val HEADER_CONTENT_TRUST = "X-RORG-Content-Trust"
        private const val HEADER_BASE_SHA = "X-RORG-Base-SHA"
        private const val HEADER_BLOB_SHA = "X-RORG-Blob-SHA"

        private val COMMIT_SHA_REGEX = Regex("^[0-9a-f]{40}$")
        private val LINK_BASE_PATH_REGEX = Regex("^/v1/l/([A-Za-z0-9._-]+)$")
        private val DOUBLE_ENCODED_DOT_REGEX = Regex("%252e", RegexOption.IGNORE_CASE)
        private val ENCODED_SLASH_OR_BACKSLASH_REGEX = Regex("%2f|%5c", RegexOption.IGNORE_CASE)
        private val ENCODED_NUL_REGEX = Regex("%00", RegexOption.IGNORE_CASE)

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    // =========================================================================
    // RORG-DIRECT (/v1/repo/* with Authorization: Bearer <grantToken>)
    // =========================================================================

    open suspend fun getInfo(
        gatewayBaseUrl: String,
        grantToken: String,
    ): AccessDeliveryOutcome<RepoInfoView> = executeDirect(
        gatewayBaseUrl = gatewayBaseUrl,
        grantToken = grantToken,
        pathAndQuery = "/v1/repo/info",
        accept = "application/json",
    ) { _, body -> parseRepoInfo(JSONObject(body)) }

    open suspend fun listBranches(
        gatewayBaseUrl: String,
        grantToken: String,
    ): AccessDeliveryOutcome<RepoBranchesPage> = executeDirect(
        gatewayBaseUrl = gatewayBaseUrl,
        grantToken = grantToken,
        pathAndQuery = "/v1/repo/branches",
        accept = "application/json",
    ) { _, body -> parseBranches(JSONObject(body)) }

    open suspend fun getCommit(
        gatewayBaseUrl: String,
        grantToken: String,
        commitSha: String,
    ): AccessDeliveryOutcome<RepoCommitView> {
        if (!COMMIT_SHA_REGEX.matches(commitSha)) {
            return invalidRequest("Commit SHA must be a 40-character lowercase hexadecimal string.")
        }
        return executeDirect(
            gatewayBaseUrl = gatewayBaseUrl,
            grantToken = grantToken,
            pathAndQuery = "/v1/repo/commits/$commitSha",
            accept = "application/json",
        ) { _, body -> parseCommit(JSONObject(body)) }
    }

    open suspend fun listTree(
        gatewayBaseUrl: String,
        grantToken: String,
        path: String = "",
        cursor: String? = null,
        limit: Int = 50,
    ): AccessDeliveryOutcome<RepoTreePage> {
        val normPath = validateCanonicalPath(path, allowEmpty = true)
            ?: return invalidRequest("Invalid or unsafe directory path.")
        val query = buildTreeQuery(normPath, cursor, limit)
        return executeDirect(
            gatewayBaseUrl = gatewayBaseUrl,
            grantToken = grantToken,
            pathAndQuery = "/v1/repo/tree$query",
            accept = "application/json",
        ) { _, body -> parseTreePage(JSONObject(body)) }
    }

    open suspend fun getFile(
        gatewayBaseUrl: String,
        grantToken: String,
        path: String,
    ): AccessDeliveryOutcome<RepoFileResult> {
        val normPath = validateCanonicalPath(path, allowEmpty = false)
            ?: return invalidRequest("Invalid or unsafe file path.")
        return executeDirectFile(
            gatewayBaseUrl = gatewayBaseUrl,
            grantToken = grantToken,
            pathAndQuery = "/v1/repo/file?path=${encodeQuery(normPath)}&format=json",
        )
    }

    open suspend fun getFileRaw(
        gatewayBaseUrl: String,
        grantToken: String,
        path: String,
    ): AccessDeliveryOutcome<RepoFileRaw> {
        val normPath = validateCanonicalPath(path, allowEmpty = false)
            ?: return invalidRequest("Invalid or unsafe file path.")
        return executeDirectRaw(
            gatewayBaseUrl = gatewayBaseUrl,
            grantToken = grantToken,
            pathAndQuery = "/v1/repo/file?path=${encodeQuery(normPath)}&format=raw",
        )
    }

    /** Calls `/v1/repo/snapshot` which returns `501 SNAPSHOT_DEFERRED` in RORG v1. */
    open suspend fun requestSnapshot(
        gatewayBaseUrl: String,
        grantToken: String,
    ): AccessDeliveryOutcome<Nothing> = executeDirect(
        gatewayBaseUrl = gatewayBaseUrl,
        grantToken = grantToken,
        pathAndQuery = "/v1/repo/snapshot",
        accept = "application/json",
    ) { _, _ -> throw IllegalStateException("Unexpected 2xx response from deferred snapshot endpoint.") }

    // =========================================================================
    // RORG-LINK (/v1/l/{linkToken}/* with NO Authorization header)
    // =========================================================================

    open suspend fun getLinkInfo(
        linkBaseUrl: String,
    ): AccessDeliveryOutcome<RepoInfoView> = executeLink(
        linkBaseUrl = linkBaseUrl,
        subPathAndQuery = "/info",
        accept = "application/json",
    ) { _, body -> parseRepoInfo(JSONObject(body)) }

    open suspend fun listLinkTree(
        linkBaseUrl: String,
        path: String = "",
        cursor: String? = null,
        limit: Int = 50,
    ): AccessDeliveryOutcome<RepoTreePage> {
        val normPath = validateCanonicalPath(path, allowEmpty = true)
            ?: return invalidRequest("Invalid or unsafe directory path.")
        val query = buildTreeQuery(normPath, cursor, limit)
        return executeLink(
            linkBaseUrl = linkBaseUrl,
            subPathAndQuery = "/tree$query",
            accept = "application/json",
        ) { _, body -> parseTreePage(JSONObject(body)) }
    }

    open suspend fun getLinkFile(
        linkBaseUrl: String,
        path: String,
    ): AccessDeliveryOutcome<RepoFileResult> {
        val normPath = validateCanonicalPath(path, allowEmpty = false)
            ?: return invalidRequest("Invalid or unsafe file path.")
        return executeLinkFile(
            linkBaseUrl = linkBaseUrl,
            subPathAndQuery = "/file?path=${encodeQuery(normPath)}&format=json",
        )
    }

    open suspend fun getLinkFileRaw(
        linkBaseUrl: String,
        path: String,
    ): AccessDeliveryOutcome<RepoFileRaw> {
        val normPath = validateCanonicalPath(path, allowEmpty = false)
            ?: return invalidRequest("Invalid or unsafe file path.")
        return executeLinkRaw(
            linkBaseUrl = linkBaseUrl,
            subPathAndQuery = "/file?path=${encodeQuery(normPath)}&format=raw",
        )
    }

    /** Calls `/v1/l/{token}/snapshot` which returns `501 SNAPSHOT_DEFERRED` in RORG v1. */
    open suspend fun requestLinkSnapshot(
        linkBaseUrl: String,
    ): AccessDeliveryOutcome<Nothing> = executeLink(
        linkBaseUrl = linkBaseUrl,
        subPathAndQuery = "/snapshot",
        accept = "application/json",
    ) { _, _ -> throw IllegalStateException("Unexpected 2xx response from deferred snapshot endpoint.") }

    // =========================================================================
    // Transport execution
    // =========================================================================

    private suspend fun <T> executeDirect(
        gatewayBaseUrl: String,
        grantToken: String,
        pathAndQuery: String,
        accept: String,
        parser: (Response, String) -> T,
    ): AccessDeliveryOutcome<T> = withContext(Dispatchers.IO) {
        val origin = validateHttpsOrigin(gatewayBaseUrl)
            ?: return@withContext insecureOriginFailure("Gateway URL must be a valid HTTPS origin without query tokens.")
        val token = grantToken.trim()
        if (token.isEmpty() || token.any { it.isWhitespace() }) {
            return@withContext AccessDeliveryOutcome.Failed(
                DataPlaneError(
                    kind = DataPlaneErrorKind.GRANT_MISSING,
                    message = "Grant token is missing or invalid.",
                    errorCode = "GRANT_MISSING",
                ),
            )
        }
        val request = Request.Builder()
            .url("$origin$pathAndQuery")
            .get()
            .header("Accept", accept)
            .header("Authorization", "Bearer $token")
            .build()
        executeJsonRequest(request, parser)
    }

    private suspend fun executeDirectFile(
        gatewayBaseUrl: String,
        grantToken: String,
        pathAndQuery: String,
    ): AccessDeliveryOutcome<RepoFileResult> = withContext(Dispatchers.IO) {
        val origin = validateHttpsOrigin(gatewayBaseUrl)
            ?: return@withContext insecureOriginFailure("Gateway URL must be a valid HTTPS origin without query tokens.")
        val token = grantToken.trim()
        if (token.isEmpty() || token.any { it.isWhitespace() }) {
            return@withContext AccessDeliveryOutcome.Failed(
                DataPlaneError(
                    kind = DataPlaneErrorKind.GRANT_MISSING,
                    message = "Grant token is missing or invalid.",
                    errorCode = "GRANT_MISSING",
                ),
            )
        }
        val request = Request.Builder()
            .url("$origin$pathAndQuery")
            .get()
            .header("Accept", "application/json, application/octet-stream")
            .header("Authorization", "Bearer $token")
            .build()
        executeFileRequest(request)
    }

    private suspend fun executeDirectRaw(
        gatewayBaseUrl: String,
        grantToken: String,
        pathAndQuery: String,
    ): AccessDeliveryOutcome<RepoFileRaw> = withContext(Dispatchers.IO) {
        val origin = validateHttpsOrigin(gatewayBaseUrl)
            ?: return@withContext insecureOriginFailure("Gateway URL must be a valid HTTPS origin without query tokens.")
        val token = grantToken.trim()
        if (token.isEmpty() || token.any { it.isWhitespace() }) {
            return@withContext AccessDeliveryOutcome.Failed(
                DataPlaneError(
                    kind = DataPlaneErrorKind.GRANT_MISSING,
                    message = "Grant token is missing or invalid.",
                    errorCode = "GRANT_MISSING",
                ),
            )
        }
        val request = Request.Builder()
            .url("$origin$pathAndQuery")
            .get()
            .header("Accept", "application/octet-stream")
            .header("Authorization", "Bearer $token")
            .build()
        executeRawRequest(request)
    }

    private suspend fun <T> executeLink(
        linkBaseUrl: String,
        subPathAndQuery: String,
        accept: String,
        parser: (Response, String) -> T,
    ): AccessDeliveryOutcome<T> = withContext(Dispatchers.IO) {
        val normalized = validateHttpsLinkBaseUrl(linkBaseUrl)
            ?: return@withContext insecureOriginFailure("RORG-LINK URL must be an HTTPS /v1/l/<token> URL without query parameters.")
        val request = Request.Builder()
            .url("$normalized$subPathAndQuery")
            .get()
            .header("Accept", accept)
            // Deliberately NO Authorization header on RORG-LINK routes (P1.2 §3.5).
            .build()
        executeJsonRequest(request, parser)
    }

    private suspend fun executeLinkFile(
        linkBaseUrl: String,
        subPathAndQuery: String,
    ): AccessDeliveryOutcome<RepoFileResult> = withContext(Dispatchers.IO) {
        val normalized = validateHttpsLinkBaseUrl(linkBaseUrl)
            ?: return@withContext insecureOriginFailure("RORG-LINK URL must be an HTTPS /v1/l/<token> URL without query parameters.")
        val request = Request.Builder()
            .url("$normalized$subPathAndQuery")
            .get()
            .header("Accept", "application/json, application/octet-stream")
            .build()
        executeFileRequest(request)
    }

    private suspend fun executeLinkRaw(
        linkBaseUrl: String,
        subPathAndQuery: String,
    ): AccessDeliveryOutcome<RepoFileRaw> = withContext(Dispatchers.IO) {
        val normalized = validateHttpsLinkBaseUrl(linkBaseUrl)
            ?: return@withContext insecureOriginFailure("RORG-LINK URL must be an HTTPS /v1/l/<token> URL without query parameters.")
        val request = Request.Builder()
            .url("$normalized$subPathAndQuery")
            .get()
            .header("Accept", "application/octet-stream")
            .build()
        executeRawRequest(request)
    }

    private fun <T> executeJsonRequest(
        request: Request,
        parser: (Response, String) -> T,
    ): AccessDeliveryOutcome<T> = try {
        client.newCall(request).execute().use { response ->
            val rawBody = response.body.string()
            if (response.code != 200) {
                return AccessDeliveryOutcome.Failed(mapError(response, rawBody))
            }
            verifyContentTrustHeader(response)?.let { return AccessDeliveryOutcome.Failed(it) }
            AccessDeliveryOutcome.Succeeded(parser(response, rawBody))
        }
    } catch (_: IOException) {
        networkFailure()
    } catch (e: Exception) {
        AccessDeliveryOutcome.Failed(
            DataPlaneError(
                kind = DataPlaneErrorKind.GATEWAY_ERROR,
                message = AccessRedaction.redactSecrets(e.message ?: "Malformed gateway data-plane response."),
            ),
        )
    }

    private fun executeFileRequest(request: Request): AccessDeliveryOutcome<RepoFileResult> = try {
        client.newCall(request).execute().use { response ->
            if (response.code != 200) {
                val errBody = response.body.string()
                return AccessDeliveryOutcome.Failed(mapError(response, errBody))
            }
            verifyContentTrustHeader(response)?.let { return AccessDeliveryOutcome.Failed(it) }
            val contentType = response.header("Content-Type")?.lowercase().orEmpty()
            if (contentType.startsWith("application/octet-stream")) {
                val bytes = readBoundedBytes(response, MAX_FILE_RAW_BYTES)
                    ?: return payloadTooLargeFailure()
                AccessDeliveryOutcome.Succeeded(
                    RepoFileResult.Binary(
                        RepoFileRaw(
                            baseSha = response.header(HEADER_BASE_SHA).orEmpty(),
                            blobSha = response.header(HEADER_BLOB_SHA)?.takeIf { it.isNotBlank() },
                            bytes = bytes,
                            sizeBytes = bytes.size.toLong(),
                            contentTrust = UNTRUSTED_CONTENT_MARKER,
                        ),
                    ),
                )
            } else {
                val rawBody = response.body.string()
                AccessDeliveryOutcome.Succeeded(RepoFileResult.Text(parseFileJson(JSONObject(rawBody))))
            }
        }
    } catch (_: IOException) {
        networkFailure()
    } catch (e: Exception) {
        AccessDeliveryOutcome.Failed(
            DataPlaneError(
                kind = DataPlaneErrorKind.GATEWAY_ERROR,
                message = AccessRedaction.redactSecrets(e.message ?: "Malformed gateway file response."),
            ),
        )
    }

    private fun executeRawRequest(request: Request): AccessDeliveryOutcome<RepoFileRaw> = try {
        client.newCall(request).execute().use { response ->
            if (response.code != 200) {
                val errBody = response.body.string()
                return AccessDeliveryOutcome.Failed(mapError(response, errBody))
            }
            verifyContentTrustHeader(response)?.let { return AccessDeliveryOutcome.Failed(it) }
            val contentLength = response.header("Content-Length")?.toLongOrNull()
            if (contentLength != null && contentLength > MAX_FILE_RAW_BYTES) {
                return payloadTooLargeFailure()
            }
            val bytes = readBoundedBytes(response, MAX_FILE_RAW_BYTES)
                ?: return payloadTooLargeFailure()
            AccessDeliveryOutcome.Succeeded(
                RepoFileRaw(
                    baseSha = response.header(HEADER_BASE_SHA).orEmpty(),
                    blobSha = response.header(HEADER_BLOB_SHA)?.takeIf { it.isNotBlank() },
                    bytes = bytes,
                    sizeBytes = contentLength ?: bytes.size.toLong(),
                    contentTrust = UNTRUSTED_CONTENT_MARKER,
                ),
            )
        }
    } catch (_: IOException) {
        networkFailure()
    } catch (e: Exception) {
        AccessDeliveryOutcome.Failed(
            DataPlaneError(
                kind = DataPlaneErrorKind.GATEWAY_ERROR,
                message = AccessRedaction.redactSecrets(e.message ?: "Malformed raw file response."),
            ),
        )
    }

    // =========================================================================
    // Parsers & validators
    // =========================================================================

    private fun verifyContentTrustHeader(response: Response): DataPlaneError? {
        val trustHeader = response.header(HEADER_CONTENT_TRUST)
        return if (trustHeader != null && trustHeader != UNTRUSTED_CONTENT_MARKER) {
            DataPlaneError(
                kind = DataPlaneErrorKind.GATEWAY_ERROR,
                message = "Unexpected $HEADER_CONTENT_TRUST header value.",
                httpCode = response.code,
            )
        } else {
            null
        }
    }

    private fun parseRepoInfo(obj: JSONObject): RepoInfoView {
        val pathsArr = obj.optJSONArray("allowedPaths") ?: JSONArray()
        val permsArr = obj.optJSONArray("permissions") ?: JSONArray()
        return RepoInfoView(
            canonicalRepoId = obj.getString("canonicalRepoId"),
            ref = obj.optNullableString("ref"),
            baseSha = obj.getString("baseSha"),
            allowedPaths = pathsArr.toStringList(),
            permissions = permsArr.toStringList(),
            expiresAtIso = obj.getString("expiresAt"),
            routeMode = GrantRouteMode.fromWire(obj.optString("routeMode", "direct")) ?: GrantRouteMode.DIRECT,
            contentTrust = UNTRUSTED_CONTENT_MARKER,
        )
    }

    private fun parseBranches(obj: JSONObject): RepoBranchesPage {
        val arr = obj.optJSONArray("branches") ?: JSONArray()
        val branches = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                add(
                    RepoBranchView(
                        name = item.getString("name"),
                        commitSha = item.optNullableString("commitSha"),
                        protectedBranch = item.optBoolean("protected", false),
                    ),
                )
            }
        }
        return RepoBranchesPage(
            canonicalRepoId = obj.getString("canonicalRepoId"),
            pinnedBaseSha = obj.getString("pinnedBaseSha"),
            branches = branches,
            nextPage = obj.optNullableInt("nextPage"),
            contentTrust = UNTRUSTED_CONTENT_MARKER,
        )
    }

    private fun parseCommit(obj: JSONObject): RepoCommitView =
        RepoCommitView(
            canonicalRepoId = obj.getString("canonicalRepoId"),
            baseSha = obj.getString("baseSha"),
            commitSha = obj.getString("commitSha"),
            message = obj.optNullableString("message"),
            committedAtIso = obj.optNullableString("committedAt"),
            treeSha = obj.optNullableString("treeSha"),
            parents = (obj.optJSONArray("parents") ?: JSONArray()).toStringList(),
            contentTrust = UNTRUSTED_CONTENT_MARKER,
        )

    private fun parseTreePage(obj: JSONObject): RepoTreePage {
        val arr = obj.optJSONArray("entries") ?: JSONArray()
        val entries = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                add(
                    RepoTreeEntry(
                        name = item.getString("name"),
                        path = item.getString("path"),
                        type = item.optString("type", "file"),
                        sizeBytes = if (item.has("sizeBytes") && !item.isNull("sizeBytes")) item.optLong("sizeBytes") else null,
                        sha = item.optNullableString("sha"),
                    ),
                )
            }
        }
        return RepoTreePage(
            canonicalRepoId = obj.getString("canonicalRepoId"),
            baseSha = obj.getString("baseSha"),
            path = obj.optString("path", ""),
            entries = entries,
            nextCursor = obj.optNullableString("nextCursor"),
            truncated = obj.optBoolean("truncated", false),
            contentTrust = UNTRUSTED_CONTENT_MARKER,
        )
    }

    private fun parseFileJson(obj: JSONObject): RepoFileJson =
        RepoFileJson(
            canonicalRepoId = obj.getString("canonicalRepoId"),
            baseSha = obj.getString("baseSha"),
            path = obj.getString("path"),
            blobSha = obj.optNullableString("blobSha"),
            sizeBytes = obj.optLong("sizeBytes", 0L),
            encoding = obj.optString("encoding", "utf-8"),
            content = obj.getString("content"),
            sha256 = obj.getString("sha256"),
            truncated = obj.optBoolean("truncated", false),
            contentTrust = UNTRUSTED_CONTENT_MARKER,
        )

    private fun mapError(response: Response, rawBody: String): DataPlaneError {
        val httpCode = response.code
        val errorObj = runCatching { JSONObject(rawBody).optJSONObject("error") }.getOrNull()
        val code = errorObj?.optString("code")?.takeIf { it.isNotBlank() }
        val serverMsg = errorObj?.optString("message")?.takeIf { it.isNotBlank() }
        val retryAfter = response.header("Retry-After")?.toIntOrNull()
        val retryable = errorObj?.optBoolean("retryable", httpCode == 429 || httpCode >= 500)
            ?: (httpCode == 429 || httpCode >= 500)

        val kind = when (code) {
            "INVALID_REQUEST" -> DataPlaneErrorKind.INVALID_REQUEST
            "METHOD_NOT_ALLOWED" -> DataPlaneErrorKind.METHOD_NOT_ALLOWED
            "GRANT_MISSING" -> DataPlaneErrorKind.GRANT_MISSING
            "GRANT_INVALID" -> DataPlaneErrorKind.GRANT_INVALID
            "GRANT_EXPIRED" -> DataPlaneErrorKind.GRANT_EXPIRED
            "GRANT_REVOKED" -> DataPlaneErrorKind.GRANT_REVOKED
            "GRANT_SUSPENDED" -> DataPlaneErrorKind.GRANT_SUSPENDED
            "ROUTE_MISMATCH" -> DataPlaneErrorKind.ROUTE_MISMATCH
            "PATH_FORBIDDEN" -> DataPlaneErrorKind.PATH_FORBIDDEN
            "SHA_MISMATCH" -> DataPlaneErrorKind.SHA_MISMATCH
            "REPO_MISMATCH" -> DataPlaneErrorKind.REPO_MISMATCH
            "NOT_FOUND" -> DataPlaneErrorKind.NOT_FOUND
            "PAYLOAD_TOO_LARGE" -> DataPlaneErrorKind.PAYLOAD_TOO_LARGE
            "RATE_LIMITED" -> DataPlaneErrorKind.RATE_LIMITED
            "SNAPSHOT_DEFERRED" -> DataPlaneErrorKind.SNAPSHOT_DEFERRED
            else -> when (httpCode) {
                400 -> DataPlaneErrorKind.INVALID_REQUEST
                401 -> DataPlaneErrorKind.GRANT_INVALID
                403 -> DataPlaneErrorKind.PATH_FORBIDDEN
                404 -> DataPlaneErrorKind.NOT_FOUND
                405 -> DataPlaneErrorKind.METHOD_NOT_ALLOWED
                413 -> DataPlaneErrorKind.PAYLOAD_TOO_LARGE
                429 -> DataPlaneErrorKind.RATE_LIMITED
                501 -> DataPlaneErrorKind.SNAPSHOT_DEFERRED
                else -> DataPlaneErrorKind.GATEWAY_ERROR
            }
        }
        return DataPlaneError(
            kind = kind,
            message = AccessRedaction.redactSecrets(serverMsg ?: "Gateway returned HTTP $httpCode."),
            errorCode = code,
            httpCode = httpCode,
            retryable = retryable,
            retryAfterSeconds = retryAfter,
        )
    }

    private fun readBoundedBytes(response: Response, maxBytes: Int): ByteArray? {
        val stream = response.body.byteStream()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun buildTreeQuery(path: String, cursor: String?, limit: Int): String {
        val safeLimit = limit.coerceIn(1, TREE_MAX_LIMIT)
        val params = buildList {
            if (path.isNotEmpty()) add("path=${encodeQuery(path)}")
            if (!cursor.isNullOrBlank()) add("cursor=${encodeQuery(cursor)}")
            add("limit=$safeLimit")
        }
        return if (params.isEmpty()) "" else "?${params.joinToString("&")}"
    }

    private fun validateHttpsOrigin(baseUrl: String): String? {
        val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps) return null
        if (parsed.encodedPath != "/" || parsed.query != null || parsed.fragment != null) {
            return null
        }
        val portSuffix = if (parsed.port == 443) "" else ":${parsed.port}"
        return "https://${parsed.host}$portSuffix"
    }

    private fun validateHttpsLinkBaseUrl(linkBaseUrl: String): String? {
        val parsed = linkBaseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps) return null
        if (parsed.query != null || parsed.fragment != null) return null
        val match = LINK_BASE_PATH_REGEX.matchEntire(parsed.encodedPath) ?: return null
        val token = match.groupValues[1]
        if (token.isBlank()) return null
        val portSuffix = if (parsed.port == 443) "" else ":${parsed.port}"
        return "https://${parsed.host}$portSuffix/v1/l/$token"
    }

    private fun validateCanonicalPath(raw: String, allowEmpty: Boolean): String? {
        if (raw.isEmpty()) return if (allowEmpty) "" else null
        if (raw.toByteArray(StandardCharsets.UTF_8).size > MAX_PATH_BYTES) return null
        if (raw.startsWith('/') || raw.contains('\\') || raw.contains('\u0000')) return null
        if (DOUBLE_ENCODED_DOT_REGEX.containsMatchIn(raw) ||
            ENCODED_SLASH_OR_BACKSLASH_REGEX.containsMatchIn(raw) ||
            ENCODED_NUL_REGEX.containsMatchIn(raw)
        ) {
            return null
        }
        val segments = raw.split('/')
        if (segments.size > MAX_PATH_SEGMENTS) return null
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return raw
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun <T> invalidRequest(message: String): AccessDeliveryOutcome.Failed<T> =
        AccessDeliveryOutcome.Failed(
            DataPlaneError(
                kind = DataPlaneErrorKind.INVALID_REQUEST,
                message = message,
                errorCode = "INVALID_REQUEST",
            ),
        )

    private fun <T> insecureOriginFailure(message: String): AccessDeliveryOutcome.Failed<T> =
        AccessDeliveryOutcome.Failed(
            DataPlaneError(
                kind = DataPlaneErrorKind.INSECURE_TRANSPORT,
                message = message,
            ),
        )

    private fun <T> payloadTooLargeFailure(): AccessDeliveryOutcome.Failed<T> =
        AccessDeliveryOutcome.Failed(
            DataPlaneError(
                kind = DataPlaneErrorKind.PAYLOAD_TOO_LARGE,
                message = "File exceeds the 5 MiB raw download limit.",
                errorCode = "PAYLOAD_TOO_LARGE",
                httpCode = 413,
            ),
        )

    private fun <T> networkFailure(): AccessDeliveryOutcome.Failed<T> =
        AccessDeliveryOutcome.Failed(
            DataPlaneError(
                kind = DataPlaneErrorKind.NETWORK_ERROR,
                message = "Could not reach gateway data plane over HTTPS.",
                retryable = true,
            ),
        )

    private fun JSONArray.toStringList(): List<String> = buildList(length()) {
        for (i in 0 until length()) {
            optString(i).takeIf { it.isNotEmpty() }?.let { add(it) }
        }
    }

    private fun JSONObject.optNullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.optNullableInt(key: String): Int? =
        if (!has(key) || isNull(key)) null else optInt(key)
}
