package com.inscopexlabs.gitana.rorg.provision.client

import com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningError
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningErrorKind
import com.inscopexlabs.gitana.rorg.provision.model.RemoteCredentialView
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
import java.util.concurrent.TimeUnit

/**
 * Signed HTTPS-only client for the RORG Control-Plane Credential Provisioning API
 * (`P5.1`, aligned with `P1.2` §2.1 & §3.2 and `P1.4` §5).
 *
 * Every request is authenticated with HMAC-SHA256 using the gateway's isolated
 * control key, timestamp skew defense, and unique 128-bit nonce.
 * Never embeds PAT values in error messages, exceptions, or logs.
 */
open class GatewayProvisioningClient(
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

    open suspend fun provisionCredential(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        credentialId: String,
        canonicalRepoId: String,
        displayName: String,
        tokenType: String,
        patValue: String,
        expectedPermissions: List<String>,
        expiresAtIso: String?,
        transferId: String,
    ): ProvisioningClientResult<RemoteCredentialView> = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("credentialId", credentialId)
            .put("canonicalRepoId", canonicalRepoId)
            .put("displayName", displayName.take(64))
            .put("tokenType", tokenType)
            .put("patValue", patValue)
            .put("expectedPermissions", JSONArray(expectedPermissions))
            .put("transferId", transferId)
            .apply {
                if (!expiresAtIso.isNullOrBlank()) put("expiresAt", expiresAtIso)
            }
            .toString()

        executeSigned(
            baseUrl = baseUrl,
            method = "POST",
            path = "/v1/admin/credentials",
            rawBody = body,
            controlKeyId = controlKeyId,
            controlKeyBytes = controlKeyBytes,
            acceptedStatuses = setOf(200, 201),
        ) { parseCredentialView(JSONObject(it)) }
    }

    open suspend fun listCredentials(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
    ): ProvisioningClientResult<List<RemoteCredentialView>> = withContext(Dispatchers.IO) {
        executeSigned(
            baseUrl = baseUrl,
            method = "GET",
            path = "/v1/admin/credentials",
            rawBody = "",
            controlKeyId = controlKeyId,
            controlKeyBytes = controlKeyBytes,
            acceptedStatuses = setOf(200),
        ) { raw ->
            val arr = JSONObject(raw).optJSONArray("credentials") ?: JSONArray()
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(parseCredentialView(it)) }
                }
            }
        }
    }

    open suspend fun replaceCredential(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        credentialId: String,
        canonicalRepoId: String,
        displayName: String,
        tokenType: String,
        patValue: String,
        expectedPermissions: List<String>,
        expiresAtIso: String?,
        transferId: String,
    ): ProvisioningClientResult<RemoteCredentialView> = withContext(Dispatchers.IO) {
        if (!SAFE_ID_REGEX.matches(credentialId)) {
            return@withContext ProvisioningClientResult.Failure(
                ProvisioningError(
                    kind = ProvisioningErrorKind.GATEWAY_ERROR,
                    message = "Invalid credential identifier format.",
                ),
            )
        }
        val body = JSONObject()
            .put("canonicalRepoId", canonicalRepoId)
            .put("displayName", displayName.take(64))
            .put("tokenType", tokenType)
            .put("patValue", patValue)
            .put("expectedPermissions", JSONArray(expectedPermissions))
            .put("transferId", transferId)
            .apply {
                if (!expiresAtIso.isNullOrBlank()) put("expiresAt", expiresAtIso)
            }
            .toString()

        executeSigned(
            baseUrl = baseUrl,
            method = "PUT",
            path = "/v1/admin/credentials/$credentialId",
            rawBody = body,
            controlKeyId = controlKeyId,
            controlKeyBytes = controlKeyBytes,
            acceptedStatuses = setOf(200),
        ) { parseCredentialView(JSONObject(it)) }
    }

    open suspend fun validateCredential(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        credentialId: String,
    ): ProvisioningClientResult<RemoteCredentialView> = withContext(Dispatchers.IO) {
        if (!SAFE_ID_REGEX.matches(credentialId)) {
            return@withContext ProvisioningClientResult.Failure(
                ProvisioningError(
                    kind = ProvisioningErrorKind.GATEWAY_ERROR,
                    message = "Invalid credential identifier format.",
                ),
            )
        }
        executeSigned(
            baseUrl = baseUrl,
            method = "POST",
            path = "/v1/admin/credentials/$credentialId/validate",
            rawBody = "{}",
            controlKeyId = controlKeyId,
            controlKeyBytes = controlKeyBytes,
            acceptedStatuses = setOf(200),
        ) { parseCredentialView(JSONObject(it)) }
    }

    open suspend fun revokeCredential(
        baseUrl: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        credentialId: String,
    ): ProvisioningClientResult<RemoteCredentialView> = withContext(Dispatchers.IO) {
        if (!SAFE_ID_REGEX.matches(credentialId)) {
            return@withContext ProvisioningClientResult.Failure(
                ProvisioningError(
                    kind = ProvisioningErrorKind.GATEWAY_ERROR,
                    message = "Invalid credential identifier format.",
                ),
            )
        }
        executeSigned(
            baseUrl = baseUrl,
            method = "POST",
            path = "/v1/admin/credentials/$credentialId/revoke",
            rawBody = "{}",
            controlKeyId = controlKeyId,
            controlKeyBytes = controlKeyBytes,
            acceptedStatuses = setOf(200),
        ) { parseCredentialView(JSONObject(it)) }
    }

    private fun <T> executeSigned(
        baseUrl: String,
        method: String,
        path: String,
        rawBody: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
        acceptedStatuses: Set<Int>,
        parser: (String) -> T,
    ): ProvisioningClientResult<T> {
        val normalized = validateHttpsOrigin(baseUrl)
            ?: return ProvisioningClientResult.Failure(
                ProvisioningError(
                    kind = ProvisioningErrorKind.INSECURE_TRANSPORT,
                    message = "Gateway URL must be a valid HTTPS origin.",
                ),
            )
        val tsSec = clockSeconds()
        val nonce = InstallationSecretsGenerator.generateNonce()
        val signature = InstallationSecretsGenerator.signControlRequest(
            controlKeyBytes = controlKeyBytes,
            method = method,
            pathWithSortedQuery = path,
            timestampSeconds = tsSec,
            nonce = nonce,
            rawBody = rawBody,
        )

        val builder = Request.Builder()
            .url("$normalized$path")
            .header("Accept", "application/json")
            .header("X-RORG-Key-Id", controlKeyId)
            .header("X-RORG-Timestamp", tsSec.toString())
            .header("X-RORG-Nonce", nonce)
            .header("X-RORG-Signature", signature)

        val request = when (method.uppercase()) {
            "GET" -> builder.get().build()
            "POST" -> builder.post(rawBody.toRequestBody(JSON_MEDIA_TYPE)).build()
            "PUT" -> builder.put(rawBody.toRequestBody(JSON_MEDIA_TYPE)).build()
            else -> throw IllegalArgumentException("Unsupported control-plane method: $method")
        }

        return try {
            client.newCall(request).execute().use { response ->
                val responseBody = response.body.string()
                if (response.code !in acceptedStatuses) {
                    return ProvisioningClientResult.Failure(mapError(response.code, responseBody))
                }
                ProvisioningClientResult.Success(parser(responseBody))
            }
        } catch (_: IOException) {
            ProvisioningClientResult.Failure(
                ProvisioningError(
                    kind = ProvisioningErrorKind.NETWORK_ERROR,
                    message = "Could not reach gateway over HTTPS.",
                    retryable = true,
                ),
            )
        } catch (e: Exception) {
            ProvisioningClientResult.Failure(
                ProvisioningError(
                    kind = ProvisioningErrorKind.GATEWAY_ERROR,
                    message = e.message ?: "Malformed gateway provisioning response.",
                ),
            )
        }
    }

    private fun parseCredentialView(obj: JSONObject): RemoteCredentialView {
        val permsArr = obj.optJSONArray("expectedPermissions") ?: JSONArray()
        val perms = buildList(permsArr.length()) {
            for (i in 0 until permsArr.length()) {
                permsArr.optString(i).takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }
        return RemoteCredentialView(
            credentialId = obj.getString("credentialId"),
            credentialVersion = obj.optInt("credentialVersion", 1),
            canonicalRepoId = obj.getString("canonicalRepoId"),
            displayName = obj.optString("displayName", ""),
            tokenType = obj.optString("tokenType", "fine_grained_pat"),
            expectedPermissions = perms,
            status = obj.optString("status", "ACTIVE"),
            probeStatus = obj.optString("probeStatus", "UNVERIFIED"),
            createdAt = obj.optNullableString("createdAt"),
            updatedAt = obj.optNullableString("updatedAt"),
            lastValidatedAt = obj.optNullableString("lastValidatedAt"),
            expiresAt = obj.optNullableString("expiresAt"),
            revokedGrants = obj.optInt("revokedGrants", 0),
        )
    }

    private fun mapError(httpCode: Int, rawBody: String): ProvisioningError {
        val errorObj = runCatching { JSONObject(rawBody).optJSONObject("error") }.getOrNull()
        val code = errorObj?.optString("code")?.takeIf { it.isNotBlank() }
        val serverMsg = errorObj?.optString("message")?.takeIf { it.isNotBlank() }
        val retryable = errorObj?.optBoolean("retryable", httpCode == 429 || httpCode >= 500)
            ?: (httpCode == 429 || httpCode >= 500)

        val kind = when (code) {
            "CLASSIC_PAT_REJECTED" -> ProvisioningErrorKind.CLASSIC_PAT_REJECTED
            "CREDENTIAL_EXISTS" -> ProvisioningErrorKind.CREDENTIAL_EXISTS
            "REPO_MISMATCH" -> ProvisioningErrorKind.REPO_MISMATCH
            "PAT_VALIDATION_FAILED" -> ProvisioningErrorKind.PAT_VALIDATION_FAILED
            "GRANT_REVOKED" -> ProvisioningErrorKind.GRANT_REVOKED
            "AUTH_MISSING", "AUTH_INVALID" -> ProvisioningErrorKind.AUTH_INVALID
            "RATE_LIMITED" -> ProvisioningErrorKind.RATE_LIMITED
            "PAYLOAD_TOO_LARGE" -> ProvisioningErrorKind.PAYLOAD_TOO_LARGE
            "NOT_FOUND" -> ProvisioningErrorKind.CREDENTIAL_NOT_FOUND
            else -> when (httpCode) {
                401 -> ProvisioningErrorKind.AUTH_INVALID
                404 -> ProvisioningErrorKind.CREDENTIAL_NOT_FOUND
                409 -> ProvisioningErrorKind.CREDENTIAL_EXISTS
                413 -> ProvisioningErrorKind.PAYLOAD_TOO_LARGE
                429 -> ProvisioningErrorKind.RATE_LIMITED
                else -> ProvisioningErrorKind.GATEWAY_ERROR
            }
        }
        val message = serverMsg ?: "Gateway returned HTTP $httpCode."
        return ProvisioningError(
            kind = kind,
            message = message,
            errorCode = code,
            httpCode = httpCode,
            retryable = retryable,
        )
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

    private fun JSONObject.optNullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
}

sealed class ProvisioningClientResult<out T> {
    data class Success<T>(val value: T) : ProvisioningClientResult<T>()
    data class Failure<T>(val error: ProvisioningError) : ProvisioningClientResult<T>()
}
