package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.CanonicalRepoId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/**
 * Read-only verification of a fine-grained PAT (`RIR-006`, credential model §4).
 *
 * In order, stopping at the first failure:
 *  1. The repository is reachable, is the one requested, and is private.
 *  2. The repository listing shows no other private repository (`CR-RORG-004`).
 *  3. Six deliberately invalid write requests are each refused for lack of permission.
 *
 * Scope is checked before the probes so that a broad token never receives a write request.
 * The owner accepted the limits: unprobed permissions, public repositories, extra read
 * permissions, and an all-repositories token where the owner has one private repository.
 */
class GitHubPatReadOnlyVerifier(
    client: OkHttpClient = OkHttpClient(),
) : PatReadOnlyVerifier {

    // A redirect (renamed or transferred repository) must never be followed.
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    override suspend fun verify(patValue: String, canonicalRepoId: String): PatVerificationResult =
        withContext(Dispatchers.IO) {
            val token = patValue.trim()
            val repo = CanonicalRepoId.parse(canonicalRepoId)
            if (repo == null || !token.startsWith(FINE_GRAINED_PREFIX)) {
                return@withContext refused("A fine-grained token and a valid repository are required.")
            }
            try {
                checkRepository(token, repo)
                    ?: checkListing(token, repo)
                    ?: checkWriteProbes(token, repo)
                    ?: PatVerificationResult.Verified()
            } catch (_: IOException) {
                refused("GitHub could not be reached. Try again.")
            } catch (_: JSONException) {
                refused("GitHub returned an unexpected response.")
            }
        }

    private fun checkRepository(token: String, repo: CanonicalRepoId): PatVerificationResult? =
        client.newCall(request(token, "/repos/${repo.slug}").build()).execute().use { response ->
            if (response.code != 200) return refused("The token cannot read the repository (HTTP ${response.code}).")
            val body = JSONObject(response.body.string())
            when {
                !repo.matches(body.optString("full_name")) -> refused("GitHub returned a different repository.")
                !body.optBoolean("private", false) ->
                    refused("Public repositories need no token. Tokens are accepted for private repositories only.")
                else -> null
            }
        }

    private fun checkListing(token: String, repo: CanonicalRepoId): PatVerificationResult? {
        val privateRepos = mutableListOf<String>()
        for (page in 1..MAX_LIST_PAGES) {
            val request = request(token, "/user/repos?per_page=100&page=$page").build()
            val hasNext = client.newCall(request).execute().use { response ->
                if (response.code != 200) return refused("The repository list could not be read (HTTP ${response.code}).")
                val items = JSONArray(response.body.string())
                for (i in 0 until items.length()) {
                    val item = items.getJSONObject(i)
                    if (item.optBoolean("private", false)) privateRepos += item.getString("full_name")
                }
                response.header("Link").orEmpty().contains("rel=\"next\"")
            }
            if (privateRepos.any { !repo.matches(it) }) {
                return refused("The token reaches other private repositories. Limit it to this one repository.")
            }
            if (!hasNext) {
                return if (privateRepos.isEmpty()) refused("The token does not list this repository.") else null
            }
        }
        return refused("The repository list is too long to check.")
    }

    private fun checkWriteProbes(token: String, repo: CanonicalRepoId): PatVerificationResult? {
        for ((capability, path, body) in PROBES) {
            val request = request(token, "/repos/${repo.slug}$path")
                .post(body.toRequestBody(JSON))
                .build()
            val failure = client.newCall(request).execute().use { response -> judge(capability, response) }
            if (failure != null) return failure
        }
        return null
    }

    /** Only an explicit permission refusal passes. */
    private fun judge(capability: String, response: Response): PatVerificationResult? {
        val rateLimited = response.code == 429 ||
            response.header("Retry-After") != null ||
            response.header("X-RateLimit-Remaining") == "0"
        val message = response.body.string()
        return when {
            rateLimited -> refused("GitHub rate limit reached. Try again later.")
            response.isSuccessful -> PatVerificationResult.FailedWriteCapable(
                "The token has $capability. A test request succeeded: check the repository.",
            )
            response.code == 422 -> PatVerificationResult.FailedWriteCapable(
                "The token has $capability. Use a token with Contents: Read-only.",
            )
            response.code == 403 && message.contains(REFUSAL) -> null
            response.code == 410 -> refused("Enable Issues on the repository, then check again.")
            else -> refused("Could not confirm that $capability is refused (HTTP ${response.code}).")
        }
    }

    private fun request(token: String, path: String): Request.Builder =
        Request.Builder()
            .url("https://api.github.com$path")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "gitana-rorg")

    private fun refused(reason: String) = PatVerificationResult.AmbiguousRefused(reason)

    private companion object {
        const val FINE_GRAINED_PREFIX = "github_pat_"
        const val REFUSAL = "Resource not accessible by personal access token"
        const val MAX_LIST_PAGES = 10
        val JSON = "application/json".toMediaType()
        val PROBES = listOf(
            Triple("Contents write", "/git/refs", """{"ref":"refs/heads/rorg-probe","sha":"${"0".repeat(40)}"}"""),
            Triple("Pull requests write", "/pulls", "{}"),
            Triple("Issues write", "/issues", "{}"),
            Triple("Administration write", "/keys", "{}"),
            Triple("Webhooks write", "/hooks", """{"name":"rorg-invalid"}"""),
            Triple("Actions variables write", "/actions/variables", "{}"),
        )
    }
}
