package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.CanonicalRepoId
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.RemoteErrorKind
import com.inscopexlabs.gitana.rorg.model.ValidationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Remote validator for a GitHub fine-grained PAT (Phase 2 / P1.3 §4.1 Stages 1–3).
 *
 * Stages executed:
 *  1. Offline fine-grained PAT format check and canonical repository parsing.
 *  2. `GET /repos/{owner}/{repo}` — confirms `200 OK` and verifies the returned
 *     `full_name` (lowercased) matches the requested [CanonicalRepoId] so
 *     renamed or redirected repositories fail closed (`REPO_MISMATCH`).
 *  3. `GET /repos/{owner}/{repo}/branches?per_page=1` — confirms read access
 *     to repository contents (`contents:read`).
 *  4. Best-effort `GET /user` to populate `githubAccountLogin` when permitted
 *     (never fails validation if the token lacks account read scope).
 *
 * Also parses the `github-authentication-token-expiration` response header when
 * GitHub provides it.
 *
 * RIR-006 — read-only probe limitation
 * ------------------------------------
 * GitHub exposes no endpoint that returns a fine-grained PAT's permission set.
 * Passing Stages 1–3 proves repository identity and read capability only; it
 * never proves write scopes are absent. Consequently this probe returns
 * [ProbeStatus.PARTIAL] with `rir006Gap = true`. Candidate non-mutating write
 * probes are modelled separately in [WriteProbeEvaluator] and are NOT sent
 * automatically until validated on a disposable repository (P1.3 §4.2).
 */
open class GitHubRemoteProbe(
    private val client: OkHttpClient = OkHttpClient(),
) {

    private companion object {
        const val API_BASE = "https://api.github.com"
        const val API_VERSION = "2022-11-28"
        const val EXPIRATION_HEADER = "github-authentication-token-expiration"
        val GITHUB_EXPIRY_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.US)
    }

    open suspend fun probe(
        token: String,
        repoId: String,
    ): ValidationResult = withContext(Dispatchers.IO) {

        val formatResult = PatFormatValidator.validateGitHubPat(token)
        if (formatResult !is ValidationResult.Valid) return@withContext formatResult

        val canonical = CanonicalRepoId.parse(repoId)
            ?: return@withContext PatFormatValidator.validateRepoId(repoId)

        val trimmedToken = token.trim()

        // Stage 2: repository reachability & canonical identity verification.
        val repoRequest = buildGetRequest("$API_BASE/repos/${canonical.slug}", trimmedToken)
        val expiresAtEpochMs: Long?
        try {
            client.newCall(repoRequest).execute().use { response ->
                val body = response.body.string()
                expiresAtEpochMs = parseExpirationHeader(response.header(EXPIRATION_HEADER))
                when (val code = response.code) {
                    200 -> {
                        val returnedFullName = extractFullName(body)
                        if (returnedFullName == null || !canonical.matches(returnedFullName)) {
                            return@withContext ValidationResult.RemoteError(
                                kind = RemoteErrorKind.REPO_MISMATCH,
                                httpCode = code,
                            )
                        }
                    }
                    else -> return@withContext mapHttpError(response, code)
                }
            }
        } catch (_: IOException) {
            return@withContext ValidationResult.RemoteError(kind = RemoteErrorKind.NETWORK)
        }

        // Stage 3: contents read capability check (branch list).
        val branchesRequest = buildGetRequest(
            "$API_BASE/repos/${canonical.slug}/branches?per_page=1",
            trimmedToken,
        )
        val branchExpiry: Long?
        try {
            client.newCall(branchesRequest).execute().use { response ->
                branchExpiry = parseExpirationHeader(response.header(EXPIRATION_HEADER))
                when (val code = response.code) {
                    200 -> Unit
                    else -> return@withContext mapHttpError(response, code)
                }
            }
        } catch (_: IOException) {
            return@withContext ValidationResult.RemoteError(kind = RemoteErrorKind.NETWORK)
        }

        // Best-effort account login resolution (does not fail if token lacks user read).
        val accountLogin = fetchAccountLoginBestEffort(trimmedToken)

        ValidationResult.Valid(
            probeStatus = ProbeStatus.PARTIAL,
            rir006Gap = true,
            canonicalRepoId = canonical.value,
            githubAccountLogin = accountLogin,
            expiresAtEpochMs = expiresAtEpochMs ?: branchExpiry,
            detectedScopes = listOf(CredentialMetadata.SCOPE_CONTENTS_READ),
        )
    }

    private fun buildGetRequest(url: String, token: String): Request =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", API_VERSION)
            .header("User-Agent", "gitana-rorg")
            .get()
            .build()

    private fun fetchAccountLoginBestEffort(token: String): String? {
        val request = buildGetRequest("$API_BASE/user", token)
        return try {
            client.newCall(request).execute().use { response ->
                if (response.code != 200) return null
                val login = JSONObject(response.body.string()).optString("login", "").trim()
                login.ifEmpty { null }
            }
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
    }

    private fun extractFullName(jsonBody: String): String? = try {
        val name = JSONObject(jsonBody).optString("full_name", "").trim()
        name.ifEmpty { null }
    } catch (_: JSONException) {
        null
    }

    private fun mapHttpError(response: Response, code: Int): ValidationResult.RemoteError =
        when (code) {
            401 -> ValidationResult.RemoteError(
                kind = RemoteErrorKind.UNAUTHORIZED,
                httpCode = code,
            )
            403 -> ValidationResult.RemoteError(
                kind = if (isRateLimited(response)) {
                    RemoteErrorKind.RATE_LIMITED
                } else {
                    RemoteErrorKind.FORBIDDEN
                },
                httpCode = code,
            )
            404 -> ValidationResult.RemoteError(
                kind = RemoteErrorKind.NOT_FOUND,
                httpCode = code,
            )
            429 -> ValidationResult.RemoteError(
                kind = RemoteErrorKind.RATE_LIMITED,
                httpCode = code,
            )
            else -> ValidationResult.RemoteError(
                kind = RemoteErrorKind.UNEXPECTED,
                httpCode = code,
            )
        }

    private fun isRateLimited(response: Response): Boolean {
        val remaining = response.header("X-RateLimit-Remaining")
        if (remaining == "0") return true
        return response.header("Retry-After") != null
    }

    internal fun parseExpirationHeader(raw: String?): Long? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        return try {
            Instant.parse(value).toEpochMilli()
        } catch (_: DateTimeParseException) {
            try {
                OffsetDateTime.parse(value).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                try {
                    java.time.ZonedDateTime.parse(value, GITHUB_EXPIRY_FORMATTER)
                        .withZoneSameInstant(ZoneOffset.UTC)
                        .toInstant()
                        .toEpochMilli()
                } catch (_: DateTimeParseException) {
                    null
                }
            }
        }
    }
}
