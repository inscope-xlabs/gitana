package com.inscopexlabs.gitana.rorg.auth.client

import com.inscopexlabs.gitana.rorg.auth.model.CredentialSelection
import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import com.inscopexlabs.gitana.rorg.auth.model.GrantStatus
import com.inscopexlabs.gitana.rorg.auth.model.GrantVisibility
import com.inscopexlabs.gitana.rorg.auth.model.IssuedGrantSecret
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthError
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthErrorKind
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRequest
import com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Signed HTTPS-only client for the RORG Control-Plane Task Grant API (`P6.2`, `P1.2` §3.4).
 *
 * Implements all seven grant endpoints with HMAC-SHA256 signing (`P1.2` §2.1), sorted
 * query string canonicalization, strict HTTPS origin enforcement, and zero leakage of
 * `grantToken` or `linkToken` in errors or logs.
 */
open class GatewayGrantClient(
    private val client: OkHttpClient = defaultClient(),
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    companion object {
        private const val TIMEOUT_SECONDS = 15L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,128}$")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /** `POST /v1/admin/grants` — mint a narrow read-only task grant. */
    open suspend fun createGrant(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        request: TaskGrantRequest,
    ): GrantClientResult<IssuedGrantSecret> = withContext(Dispatchers.IO) {
        val repoParts = parseCanonicalRepoParts(request.canonicalRepoId)
            ?: return@withContext GrantClientResult.Failure(
                TaskAuthError(
                    kind = TaskAuthErrorKind.INVALID_REQUEST,
                    message = "Invalid canonical repository identifier.",
                ),
            )
        val selObj = when (val sel = request.credentialSelection) {
            is CredentialSelection.None -> JSONObject().put("mode", "none")
            is CredentialSelection.Inherit -> JSONObject().put("mode", "inherit")
            is CredentialSelection.Explicit -> JSONObject()
                .put("mode", "explicit")
                .put("credentialId", sel.credentialId)
        }
        val body = JSONObject()
            .put("taskId", request.taskId)
            .put(
                "repository",
                JSONObject()
                    .put("provider", "github")
                    .put("owner", repoParts.first)
                    .put("repo", repoParts.second),
            )
            .put("visibility", request.visibility.wireValue)
            .put("credentialSelection", selObj)
            .put("baseSha", request.baseSha)
            .put("allowedPaths", JSONArray(request.allowedPaths))
            .put("routeMode", request.routeMode.wireValue)
            .put("ttlSeconds", request.ttlSeconds)
            .put("permissions", JSONArray(request.permissions))
            .apply {
                if (!request.ref.isNullOrBlank()) put("ref", request.ref)
            }
            .toString()

        executeSigned(
            baseUrl = baseUrl,
            method = "POST",
            pathWithSortedQuery = "/v1/admin/grants",
            rawBody = body,
            controlKeyId = controlKeyId,
            controlKeyBytes = controlKeyBytes,
            acceptedStatuses = setOf(201),
        ) { raw ->
            val obj = JSONObject(raw)
            val record = parseGrantRecord(obj)
            val grantToken = obj.optNullableString("grantToken")
            val linkBaseUrl = obj.optNullableString("linkBaseUrl")
            IssuedGrantSecret(
                record = record,
                grantToken = grantToken,
                linkBaseUrl = linkBaseUrl,
            )
        }
    }

    /** `GET /v1/admin/grants?status=&taskId=` — list non-sensitive grant metadata. */
    open suspend fun listGrants(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        taskId: String? = null,
        status: GrantStatus? = null,
    ): GrantClientResult<List<TaskGrantRecord>> = withContext(Dispatchers.IO) {
        val params = sortedMapOf<String, String>()
        if (status != null) params["status"] = status.wireValue
        if (!taskId.isNullOrBlank()) params["taskId"] = taskId
        val path = if (params.isEmpty()) {
            "/v1/admin/grants"
        } else {
            val query = params.entries.joinToString("&") { (k, v) ->
                "${encodeQuery(k)}=${encodeQuery(v)}"
            }
            "/v1/admin/grants?$query"
        }
        executeSigned(
            baseUrl = baseUrl,
            method = "GET",
            pathWithSortedQuery = path,
            rawBody = "",
            controlKeyId = controlKeyId,
            controlKeyBytes = controlKeyBytes,
            acceptedStatuses = setOf(200),
        ) { raw ->
            val arr = JSONObject(raw).optJSONArray("grants") ?: JSONArray()
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(parseGrantRecord(it)) }
                }
            }
        }
    }

    /** `GET /v1/admin/grants/{grantId}` — fetch non-sensitive grant metadata. */
    open suspend fun getGrant(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        grantId: String,
    ): GrantClientResult<TaskGrantRecord> = withContext(Dispatchers.IO) {
        if (!SAFE_ID_REGEX.matches(grantId)) {
            return@withContext invalidGrantIdFailure()
        }
        executeSigned(
            baseUrl = baseUrl,
            method = "GET",
            pathWithSortedQuery = "/v1/admin/grants/$grantId",
            rawBody = "",
            controlKeyId = controlKeyId,
            controlKeyBytes = controlKeyBytes,
            acceptedStatuses = setOf(200),
        ) { raw -> parseGrantRecord(JSONObject(raw)) }
    }

    /** `POST /v1/admin/grants/{grantId}/validate` — check whether a grant is currently active. */
    open suspend fun validateGrant(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        grantId: String,
    ): GrantClientResult<GrantValidationResult> = withContext(Dispatchers.IO) {
        if (!SAFE_ID_REGEX.matches(grantId)) {
            return@withContext invalidGrantIdFailure()
        }
        executeSigned(
            baseUrl = baseUrl,
            method = "POST",
            pathWithSortedQuery = "/v1/admin/grants/$grantId/validate",
            rawBody = "{}",
            controlKeyId = controlKeyId,
            controlKeyBytes = controlKeyBytes,
            acceptedStatuses = setOf(200),
        ) { raw ->
            val obj = JSONObject(raw)
            GrantValidationResult(
                record = parseGrantRecord(obj),
                valid = obj.optBoolean("valid", false),
            )
        }
    }

    /** `POST /v1/admin/grants/{grantId}/suspend` — temporarily suspend an active grant. */
    open suspend fun suspendGrant(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        grantId: String,
    ): GrantClientResult<TaskGrantRecord> = postGrantAction(baseUrl, controlKeyId, controlKeyBytes, grantId, "suspend")

    /** `POST /v1/admin/grants/{grantId}/resume` — resume a suspended grant if still valid. */
    open suspend fun resumeGrant(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        grantId: String,
    ): GrantClientResult<TaskGrantRecord> = postGrantAction(baseUrl, controlKeyId, controlKeyBytes, grantId, "resume")

    /** `POST /v1/admin/grants/{grantId}/revoke` — permanently revoke a grant (idempotent). */
    open suspend fun revokeGrant(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        grantId: String,
    ): GrantClientResult<TaskGrantRecord> = postGrantAction(baseUrl, controlKeyId, controlKeyBytes, grantId, "revoke")

    private suspend fun postGrantAction(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        grantId: String,
        action: String,
    ): GrantClientResult<TaskGrantRecord> = withContext(Dispatchers.IO) {
        if (!SAFE_ID_REGEX.matches(grantId)) {
            return@withContext invalidGrantIdFailure()
        }
        executeSigned(
            baseUrl = baseUrl,
            method = "POST",
            pathWithSortedQuery = "/v1/admin/grants/$grantId/$action",
            rawBody = "{}",
            controlKeyId = controlKeyId,
            controlKeyBytes = controlKeyBytes,
            acceptedStatuses = setOf(200),
        ) { raw -> parseGrantRecord(JSONObject(raw)) }
    }

    private fun <T> executeSigned(
        baseUrl: String,
        method: String,
        pathWithSortedQuery: String,
        rawBody: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        acceptedStatuses: Set<Int>,
        parser: (String) -> T,
    ): GrantClientResult<T> {
        val normalized = validateHttpsOrigin(baseUrl)
            ?: return GrantClientResult.Failure(
                TaskAuthError(
                    kind = TaskAuthErrorKind.INSECURE_TRANSPORT,
                    message = "Gateway URL must be a valid HTTPS origin.",
                ),
            )
        val tsSec = clockSeconds()
        val nonce = InstallationSecretsGenerator.generateNonce()
        val signature = InstallationSecretsGenerator.signControlRequest(
            controlKeyBytes = controlKeyBytes,
            method = method,
            pathWithSortedQuery = pathWithSortedQuery,
            timestampSeconds = tsSec,
            nonce = nonce,
            rawBody = rawBody,
        )

        val builder = Request.Builder()
            .url("$normalized$pathWithSortedQuery")
            .header("Accept", "application/json")
            .header("X-RORG-Key-Id", controlKeyId)
            .header("X-RORG-Timestamp", tsSec.toString())
            .header("X-RORG-Nonce", nonce)
            .header("X-RORG-Signature", signature)

        val request = when (method.uppercase()) {
            "GET" -> builder.get().build()
            "POST" -> builder.post(rawBody.toRequestBody(JSON_MEDIA_TYPE)).build()
            else -> throw IllegalArgumentException("Unsupported grant control-plane method: $method")
        }

        return try {
            client.newCall(request).execute().use { response ->
                val responseBody = response.body.string()
                if (response.code !in acceptedStatuses) {
                    return GrantClientResult.Failure(mapError(response.code, responseBody))
                }
                GrantClientResult.Success(parser(responseBody))
            }
        } catch (_: IOException) {
            GrantClientResult.Failure(
                TaskAuthError(
                    kind = TaskAuthErrorKind.NETWORK_ERROR,
                    message = "Could not reach gateway over HTTPS.",
                    retryable = true,
                ),
            )
        } catch (e: Exception) {
            GrantClientResult.Failure(
                TaskAuthError(
                    kind = TaskAuthErrorKind.GATEWAY_ERROR,
                    message = sanitizeMessage(e.message ?: "Malformed gateway grant response."),
                ),
            )
        }
    }

    private fun parseGrantRecord(obj: JSONObject): TaskGrantRecord {
        val pathsArr = obj.optJSONArray("allowedPaths") ?: JSONArray()
        val paths = buildList(pathsArr.length()) {
            for (i in 0 until pathsArr.length()) {
                pathsArr.optString(i).takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }
        val permsArr = obj.optJSONArray("permissions") ?: JSONArray()
        val perms = buildList(permsArr.length()) {
            for (i in 0 until permsArr.length()) {
                permsArr.optString(i).takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }
        val visibility = GrantVisibility.fromWire(obj.optString("visibility", "private"))
            ?: GrantVisibility.PRIVATE
        val routeMode = GrantRouteMode.fromWire(obj.optString("routeMode", "direct"))
            ?: GrantRouteMode.DIRECT
        val status = GrantStatus.fromWire(obj.optString("status", "revoked"))
        return TaskGrantRecord(
            grantId = obj.getString("grantId"),
            gatewayId = obj.getString("gatewayId"),
            taskId = obj.getString("taskId"),
            canonicalRepoId = obj.getString("canonicalRepoId"),
            visibility = visibility,
            credentialId = obj.optNullableString("credentialId"),
            credentialVersion = obj.optNullableInt("credentialVersion"),
            ref = obj.optNullableString("ref"),
            baseSha = obj.getString("baseSha"),
            allowedPaths = paths,
            permissions = perms.ifEmpty { listOf(TaskGrantRequest.READ_PERMISSION) },
            routeMode = routeMode,
            status = status,
            createdAtIso = obj.getString("createdAt"),
            expiresAtIso = obj.getString("expiresAt"),
            revocationPendingSync = false,
        )
    }

    private fun mapError(httpCode: Int, rawBody: String): TaskAuthError {
        val errorObj = runCatching { JSONObject(rawBody).optJSONObject("error") }.getOrNull()
        val code = errorObj?.optString("code")?.takeIf { it.isNotBlank() }
        val serverMsg = errorObj?.optString("message")?.takeIf { it.isNotBlank() }
        val retryable = errorObj?.optBoolean("retryable", httpCode == 429 || httpCode >= 500)
            ?: (httpCode == 429 || httpCode >= 500)

        val kind = when (code) {
            "INVALID_REQUEST" -> TaskAuthErrorKind.INVALID_REQUEST
            "WRITE_NOT_PERMITTED" -> TaskAuthErrorKind.WRITE_NOT_PERMITTED
            "PATH_FORBIDDEN" -> TaskAuthErrorKind.PATH_FORBIDDEN
            "CREDENTIAL_AMBIGUOUS" -> TaskAuthErrorKind.CREDENTIAL_AMBIGUOUS
            "PAT_VALIDATION_FAILED" -> TaskAuthErrorKind.NO_ELIGIBLE_CREDENTIAL
            "REPO_MISMATCH" -> TaskAuthErrorKind.REPO_MISMATCH
            "GRANT_EXPIRED" -> TaskAuthErrorKind.GRANT_EXPIRED
            "GRANT_REVOKED" -> TaskAuthErrorKind.GRANT_REVOKED
            "GRANT_SUSPENDED" -> TaskAuthErrorKind.GRANT_SUSPENDED
            "AUTH_MISSING", "AUTH_INVALID" -> TaskAuthErrorKind.AUTH_INVALID
            "RATE_LIMITED" -> TaskAuthErrorKind.RATE_LIMITED
            "NOT_FOUND" -> TaskAuthErrorKind.GRANT_NOT_FOUND
            else -> when (httpCode) {
                400 -> TaskAuthErrorKind.INVALID_REQUEST
                401 -> TaskAuthErrorKind.AUTH_INVALID
                404 -> TaskAuthErrorKind.GRANT_NOT_FOUND
                409 -> TaskAuthErrorKind.CREDENTIAL_AMBIGUOUS
                429 -> TaskAuthErrorKind.RATE_LIMITED
                else -> TaskAuthErrorKind.GATEWAY_ERROR
            }
        }
        return TaskAuthError(
            kind = kind,
            message = sanitizeMessage(serverMsg ?: "Gateway returned HTTP $httpCode."),
            errorCode = code,
            httpCode = httpCode,
            retryable = retryable,
        )
    }

    private fun <T> invalidGrantIdFailure(): GrantClientResult.Failure<T> =
        GrantClientResult.Failure(
            TaskAuthError(
                kind = TaskAuthErrorKind.INVALID_REQUEST,
                message = "Invalid grant identifier format.",
            ),
        )

    private fun sanitizeMessage(msg: String): String =
        msg.replace(Regex("rorg_[gl]_[A-Za-z0-9_-]+"), "<REDACTED>")
            .replace(Regex("github_pat_[A-Za-z0-9_]+"), "<REDACTED>")

    private fun parseCanonicalRepoParts(canonicalRepoId: String): Pair<String, String>? {
        val trimmed = canonicalRepoId.trim().lowercase()
        val body = if (trimmed.startsWith("github:")) trimmed.removePrefix("github:") else return null
        val parts = body.split("/")
        if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty()) return null
        return parts[0] to parts[1]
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

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun JSONObject.optNullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.optNullableInt(key: String): Int? =
        if (!has(key) || isNull(key)) null else optInt(key)
}

data class GrantValidationResult(
    val record: TaskGrantRecord,
    val valid: Boolean,
)

sealed class GrantClientResult<out T> {
    data class Success<T>(val value: T) : GrantClientResult<T>()
    data class Failure<T>(val error: TaskAuthError) : GrantClientResult<T>()
}
