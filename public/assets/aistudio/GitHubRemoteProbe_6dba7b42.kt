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
 * Remote probe for a GitHub fine-grained PAT.
 *
 * The probe attempts a single read-only GET against the repository endpoint:
 *
 *     GET https://api.github.com/repos/{owner}/{repo}
 *
 * RIR-006 — read-only probe limitation
 * ------------------------------------
 * GitHub does not provide an endpoint that returns the permission set attached
 * to a fine-grained PAT. A 200 response proves only that the token can *see*
 * the repository; it does not prove that the token carries no write scopes.
 * Consequently this probe can never return ProbeStatus.PASSED on its own.
 * On success it returns ProbeStatus.PARTIAL with rir006Gap = true, and the
 * owner must explicitly accept the remaining gap before transfers are enabled.
 */
class GitHubRemoteProbe(
    private val client: OkHttpClient = OkHttpClient()
) {

    private companion object {
        const val API_BASE = "https://api.github.com"
        const val API_VERSION = "2022-11-28"
    }

    suspend fun probe(
        token: String,
        repoId: String
    ): ValidationResult = withContext(Dispatchers.IO) {

        // Re-run offline format checks first so bad input never hits the network.
        val formatResult = PatFormatValidator.validateGitHubPat(token)
        if (formatResult !is ValidationResult.Valid) return@withContext formatResult

        val repoCheck = PatFormatValidator.validateRepoId(repoId)
        if (repoCheck !is ValidationResult.Valid) return@withContext repoCheck

        val request = Request.Builder()
            .url("$API_BASE/repos/$repoId")
            .header("Authorization", "Bearer ${token.trim()}")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", API_VERSION)
            .header("User-Agent", "gitana-rorg")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                when (val code = response.code) {
                    200 -> ValidationResult.Valid(
                        // RIR-006: reachability is proven, read-only is not.
                        probeStatus = ProbeStatus.PARTIAL,
                        rir006Gap = true
                    )
                    401 -> ValidationResult.RemoteError(
                        kind = RemoteErrorKind.UNAUTHORIZED,
                        httpCode = code
                    )
                    403 -> ValidationResult.RemoteError(
                        kind = if (isRateLimited(response)) {
                            RemoteErrorKind.RATE_LIMITED
                        } else {
                            RemoteErrorKind.FORBIDDEN
                        },
                        httpCode = code
                    )
                    404 -> ValidationResult.RemoteError(
                        kind = RemoteErrorKind.NOT_FOUND,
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

    private fun isRateLimited(response: okhttp3.Response): Boolean {
        // GitHub signals rate limiting with 403 + an exhausted remaining header.
        val remaining = response.header("X-RateLimit-Remaining")
        if (remaining == "0") return true
        // Secondary rate limits include a Retry-After header.
        return response.header("Retry-After") != null
    }
}