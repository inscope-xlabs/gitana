package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.RemoteErrorKind
import com.inscopexlabs.gitana.rorg.model.ValidationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Remote probe for a Cloudflare API token.
 *
 * Uses the token verification endpoint:
 *
 *     GET https://api.cloudflare.com/client/v4/user/tokens/verify
 *
 * Unlike GitHub, Cloudflare returns the token's status directly, so a 200
 * with `"status": "active"` is a real PASSED result. A 200 with any other
 * status (e.g. "disabled", "expired") is reported as FAILED.
 *
 * RIR-011 — local revoke limitation
 * ---------------------------------
 * This probe only *reads* token status. It never revokes a token upstream.
 * Local revocation (deleting the encrypted copy on device) does not invalidate
 * the token on Cloudflare's side; the owner must delete it in the Cloudflare
 * dashboard. See `CloudflareTokenStore.revokeLocal`.
 */
class CloudflareRemoteProbe(
    private val client: OkHttpClient = OkHttpClient()
) {

    private companion object {
        const val VERIFY_URL =
            "https://api.cloudflare.com/client/v4/user/tokens/verify"
        const val STATUS_ACTIVE = "\"active\""
    }

    suspend fun probe(token: String): ValidationResult = withContext(Dispatchers.IO) {

        val formatResult = PatFormatValidator.validateCloudflareToken(token)
        if (formatResult !is ValidationResult.Valid) return@withContext formatResult

        val request = Request.Builder()
            .url(VERIFY_URL)
            .header("Authorization", "Bearer ${token.trim()}")
            .header("User-Agent", "gitana-rorg")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                when (val code = response.code) {
                    200 -> {
                        // Cloudflare wraps results in { success, result: { status } }.
                        val success = body.contains("\"success\":true")
                        val active = body.contains("\"status\":$STATUS_ACTIVE")
                        if (success && active) {
                            ValidationResult.Valid(
                                probeStatus = ProbeStatus.PASSED,
                                rir006Gap = false
                            )
                        } else {
                            ValidationResult.RemoteError(
                                kind = RemoteErrorKind.UNEXPECTED,
                                httpCode = code
                            )
                        }
                    }
                    401 -> ValidationResult.RemoteError(
                        kind = RemoteErrorKind.UNAUTHORIZED,
                        httpCode = code
                    )
                    403 -> ValidationResult.RemoteError(
                        kind = RemoteErrorKind.FORBIDDEN,
                        httpCode = code
                    )
                    429 -> ValidationResult.RemoteError(
                        kind = RemoteErrorKind.RATE_LIMITED,
                        httpCode = code
                    )
                    else -> ValidationResult.RemoteError(
                        kind = RemoteErrorKind.UNEXPECTED,
                        httpCode = code
                    )
                }
            }
        } catch (e: IOException) {
            ValidationResult.RemoteError(kind = RemoteErrorKind.NETWORK)
        }
    }
}