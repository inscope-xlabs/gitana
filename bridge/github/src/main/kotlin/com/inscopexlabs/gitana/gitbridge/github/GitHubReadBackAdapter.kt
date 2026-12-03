// bridge/github/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/github/GitHubReadBackAdapter.kt
package com.inscopexlabs.gitana.gitbridge.github

import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.ports.BranchTipState
import com.inscopexlabs.gitana.gitbridge.core.ports.FileState
import com.inscopexlabs.gitana.gitbridge.core.ports.GitHubReadBackPort
import com.inscopexlabs.gitana.gitbridge.core.ports.PullRequestState
import com.inscopexlabs.gitana.gitbridge.core.ports.ReadBackObservation
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubFailure
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubJson
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubMethod
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubRequest
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubResponse
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubTransport
import com.inscopexlabs.gitana.gitbridge.github.client.UpstreamErrorMapper
import com.inscopexlabs.gitana.gitbridge.github.client.encodePathSegments
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Strictly read-only C1 adapter implementing [GitHubReadBackPort] over [GitHubTransport]
 * (`RTB-07`, `RTB-15`, `RTB-44`, spec 8.1 & 8.4).
 *
 * All queries are `GET` requests returning bounded hashes and metadata only; file content and pull
 * request bodies are never parsed, stored, or forwarded.
 */
class GitHubReadBackAdapter(
    private val transport: GitHubTransport,
) : GitHubReadBackPort {

    override suspend fun readBranchTip(
        repository: String,
        branch: String,
    ): ReadBackObservation<BranchTipState> {
        val repo = parseRepository(repository) ?: return invalidRepo()
        val cleanBranch = branch.trim().removePrefix("refs/heads/")
        if (cleanBranch.isBlank() || !BRANCH_NAME.matches(cleanBranch)) {
            return invalidArg("The branch name is invalid for reconciliation read-back")
        }
        return guardedRead {
            val response = get("/repos/${repo.owner}/${repo.name}/git/ref/heads/${encodePathSegments(cleanBranch)}")
            if (response.status == HTTP_NOT_FOUND) return@guardedRead ReadBackObservation.Missing
            if (!response.isSuccessful) throw UpstreamErrorMapper.failure(response)

            val json = parseExactBranchRefObject(response.body, cleanBranch)
                ?: return@guardedRead if (isPrefixOnlyBranchArray(response.body, cleanBranch)) {
                    ReadBackObservation.Missing
                } else {
                    ReadBackObservation.Ambiguous("GitHub returned an unreadable branch reference response")
                }
            val obj = GitHubJson.obj(json, "object")
                ?: return@guardedRead ReadBackObservation.Ambiguous("GitHub branch reference omitted object metadata")
            val objType = GitHubJson.string(obj, "type")
            if (objType != null && objType != "commit") {
                return@guardedRead ReadBackObservation.Ambiguous("Branch reference points to '$objType' instead of a commit")
            }
            val sha = GitHubJson.string(obj, "sha")?.takeIf { it.isNotBlank() }
                ?: return@guardedRead ReadBackObservation.Ambiguous("GitHub branch reference omitted commit SHA")
            val ref = GitHubJson.string(json, "ref")?.takeIf { it.isNotBlank() }
                ?: "refs/heads/$cleanBranch"

            ReadBackObservation.Found(BranchTipState(ref = ref, commitSha = sha))
        }
    }

    override suspend fun readCommitSha(
        repository: String,
        ref: String,
    ): ReadBackObservation<String> {
        val repo = parseRepository(repository) ?: return invalidRepo()
        val cleanRef = ref.trim().removePrefix("refs/heads/")
        if (cleanRef.isBlank()) {
            return invalidArg("The commit reference must not be blank")
        }
        return guardedRead {
            val response = get("/repos/${repo.owner}/${repo.name}/commits/${encodePathSegments(cleanRef)}")
            if (response.status == HTTP_NOT_FOUND) return@guardedRead ReadBackObservation.Missing
            if (!response.isSuccessful) throw UpstreamErrorMapper.failure(response)

            val json = GitHubJson.parseObject(response.body)
                ?: return@guardedRead ReadBackObservation.Ambiguous("GitHub returned an unreadable commit response")
            val sha = GitHubJson.string(json, "sha")?.takeIf { it.isNotBlank() }
                ?: return@guardedRead ReadBackObservation.Ambiguous("GitHub commit response omitted SHA")
            ReadBackObservation.Found(sha)
        }
    }

    override suspend fun readFileState(
        repository: String,
        path: String,
        ref: String,
    ): ReadBackObservation<FileState> {
        val repo = parseRepository(repository) ?: return invalidRepo()
        val cleanRef = ref.trim().removePrefix("refs/heads/")
        if (path.isBlank() || cleanRef.isBlank()) {
            return invalidArg("The file path and ref must not be blank")
        }
        return guardedRead {
            val response = get(
                path = "/repos/${repo.owner}/${repo.name}/contents/${encodePathSegments(path)}",
                query = mapOf("ref" to cleanRef),
            )
            if (response.status == HTTP_NOT_FOUND) return@guardedRead ReadBackObservation.Missing
            if (!response.isSuccessful) throw UpstreamErrorMapper.failure(response)

            if (GitHubJson.parseArray(response.body) != null) {
                return@guardedRead ReadBackObservation.Ambiguous("Target path is a directory, not a file")
            }
            val json = GitHubJson.parseObject(response.body)
                ?: return@guardedRead ReadBackObservation.Ambiguous("GitHub returned an unreadable contents response")
            val entryType = GitHubJson.string(json, "type")
            if (entryType != null && entryType != "file") {
                return@guardedRead ReadBackObservation.Ambiguous("Target path is '$entryType', not a regular file")
            }
            val sha = GitHubJson.string(json, "sha")?.takeIf { it.isNotBlank() }
                ?: return@guardedRead ReadBackObservation.Ambiguous("GitHub contents response omitted file blob SHA")
            val size = (json["size"] as? JsonPrimitive)?.content?.trim()?.toLongOrNull()

            ReadBackObservation.Found(FileState(path = path, blobSha = sha, size = size))
        }
    }

    override suspend fun findOpenPullRequests(
        repository: String,
        head: String,
        base: String,
    ): ReadBackObservation<List<PullRequestState>> {
        val repo = parseRepository(repository) ?: return invalidRepo()
        val cleanBase = base.trim().removePrefix("refs/heads/")
        val resolvedHead = resolveHead(repo.owner, head)
            ?: return invalidArg("The pull request head reference is invalid")
        if (cleanBase.isBlank() || !BRANCH_NAME.matches(cleanBase)) {
            return invalidArg("The pull request base reference is invalid")
        }
        return guardedRead {
            val response = get(
                path = "/repos/${repo.owner}/${repo.name}/pulls",
                query = mapOf(
                    "state" to "open",
                    "head" to resolvedHead,
                    "base" to cleanBase,
                ),
            )
            if (response.status == HTTP_NOT_FOUND) return@guardedRead ReadBackObservation.Missing
            if (!response.isSuccessful) throw UpstreamErrorMapper.failure(response)

            val items = GitHubJson.parseArray(response.body)
                ?: return@guardedRead ReadBackObservation.Ambiguous("GitHub returned an unreadable pull request list")
            val parsed = mutableListOf<PullRequestState>()
            for (element in items) {
                val obj = element as? JsonObject
                    ?: return@guardedRead ReadBackObservation.Ambiguous("Pull request list contained a non-object entry")
                val state = toPullRequestState(obj)
                    ?: return@guardedRead ReadBackObservation.Ambiguous("GitHub pull request entry omitted required identifiers")
                parsed += state
            }
            ReadBackObservation.Found(parsed)
        }
    }

    override suspend fun readPullRequest(
        repository: String,
        pullRequestNumber: Int,
    ): ReadBackObservation<PullRequestState> {
        val repo = parseRepository(repository) ?: return invalidRepo()
        if (pullRequestNumber <= 0) {
            return invalidArg("Pull request number must be positive")
        }
        return guardedRead {
            val response = get("/repos/${repo.owner}/${repo.name}/pulls/$pullRequestNumber")
            if (response.status == HTTP_NOT_FOUND) return@guardedRead ReadBackObservation.Missing
            if (!response.isSuccessful) throw UpstreamErrorMapper.failure(response)

            val json = GitHubJson.parseObject(response.body)
                ?: return@guardedRead ReadBackObservation.Ambiguous("GitHub returned an unreadable pull request response")
            val pr = toPullRequestState(json)
                ?: return@guardedRead ReadBackObservation.Ambiguous("GitHub pull request response omitted required fields")
            ReadBackObservation.Found(pr)
        }
    }

    private fun toPullRequestState(json: JsonObject): PullRequestState? {
        val number = GitHubJson.int(json, "number")?.takeIf { it > 0 } ?: return null
        val url = GitHubJson.string(json, "html_url")?.takeIf { it.isNotBlank() } ?: return null
        val state = GitHubJson.string(json, "state")?.takeIf { it.isNotBlank() } ?: return null
        val headObj = GitHubJson.obj(json, "head")
        val baseObj = GitHubJson.obj(json, "base")
        return PullRequestState(
            number = number,
            url = url,
            state = state,
            headRef = headObj?.let { GitHubJson.string(it, "ref") },
            headSha = headObj?.let { GitHubJson.string(it, "sha") },
            baseRef = baseObj?.let { GitHubJson.string(it, "ref") },
            title = GitHubJson.string(json, "title"),
        )
    }

    private suspend fun get(
        path: String,
        query: Map<String, String> = emptyMap(),
    ): GitHubResponse = transport.send(
        GitHubRequest(
            method = GitHubMethod.GET,
            path = path,
            query = query,
            mutating = false,
        ),
    )

    private suspend fun <T> guardedRead(
        block: suspend () -> ReadBackObservation<T>,
    ): ReadBackObservation<T> = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: GitHubFailure) {
        ReadBackObservation.Unavailable(
            reason = failure.error.message,
            errorCode = failure.error.code,
            retryable = failure.error.retryable,
        )
    } catch (failure: BridgeException) {
        ReadBackObservation.Unavailable(
            reason = failure.error.message,
            errorCode = failure.error.code,
            retryable = failure.error.retryable,
        )
    } catch (failure: Exception) {
        ReadBackObservation.Unavailable(
            reason = "GitHub read-back failed: ${failure::class.simpleName ?: "Exception"}",
            errorCode = ErrorCode.UPSTREAM_UNAVAILABLE,
            retryable = false,
        )
    }

    private fun parseRepository(repo: String): Repository? {
        val separator = repo.indexOf('/')
        if (separator <= 0 || separator >= repo.length - 1) return null
        val owner = repo.substring(0, separator)
        val name = repo.substring(separator + 1)
        if (!OWNER_NAME.matches(owner) || !REPOSITORY_NAME.matches(name)) return null
        return Repository(owner = owner.lowercase(), name = name.lowercase())
    }

    private fun parseExactBranchRefObject(body: String, cleanBranch: String): JsonObject? {
        GitHubJson.parseObject(body)?.let { return it }
        val items = GitHubJson.parseArray(body) ?: return null
        if (items.any { it !is JsonObject }) return null
        val targetRef = "refs/heads/$cleanBranch"
        val exactMatches = items.filterIsInstance<JsonObject>().filter {
            GitHubJson.string(it, "ref") == targetRef
        }
        return if (exactMatches.size == 1) exactMatches.first() else null
    }

    private fun isPrefixOnlyBranchArray(body: String, cleanBranch: String): Boolean {
        val items = GitHubJson.parseArray(body) ?: return false
        if (items.any { it !is JsonObject }) return false
        val targetRef = "refs/heads/$cleanBranch"
        return items.filterIsInstance<JsonObject>().none { GitHubJson.string(it, "ref") == targetRef }
    }

    private fun resolveHead(approvedOwner: String, rawHead: String): String? {
        val trimmed = rawHead.trim().removePrefix("refs/heads/")
        val separator = trimmed.indexOf(':')
        if (separator < 0) {
            if (!BRANCH_NAME.matches(trimmed)) return null
            return "$approvedOwner:$trimmed"
        }
        val owner = trimmed.substring(0, separator)
        val branch = trimmed.substring(separator + 1).removePrefix("refs/heads/")
        if (!PR_OWNER_NAME.matches(owner) || !BRANCH_NAME.matches(branch)) return null
        return "$owner:$branch"
    }

    private fun <T> invalidRepo(): ReadBackObservation<T> = ReadBackObservation.Unavailable(
        reason = "Repository name is invalid for reconciliation read-back",
        errorCode = ErrorCode.VALIDATION_FAILED,
        retryable = false,
    )

    private fun <T> invalidArg(message: String): ReadBackObservation<T> = ReadBackObservation.Unavailable(
        reason = message,
        errorCode = ErrorCode.VALIDATION_FAILED,
        retryable = false,
    )

    private data class Repository(val owner: String, val name: String)

    private companion object {
        const val HTTP_NOT_FOUND: Int = 404
        val OWNER_NAME: Regex = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,38}$")
        val PR_OWNER_NAME: Regex = Regex("^[A-Za-z0-9][A-Za-z0-9-]{0,38}$")
        val REPOSITORY_NAME: Regex = Regex("^[A-Za-z0-9_.-]{1,100}$")
        val BRANCH_NAME: Regex = Regex(
            "^(?!/)(?!.*//)(?!.*\\.\\.)(?!.*@\\{)(?!.*[\\x00-\\x20\\x7f~^:?*\\[\\\\])" +
                "(?!.*(?:^|/)\\.)(?!.*\\.lock(?:/|$))(?!.*[/.]$)(?!@$).+$",
        )
    }
}
