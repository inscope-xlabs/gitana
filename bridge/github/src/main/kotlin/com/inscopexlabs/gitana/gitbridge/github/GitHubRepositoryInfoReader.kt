// bridge/github/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/github/GitHubRepositoryInfoReader.kt
package com.inscopexlabs.gitana.gitbridge.github

import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfo
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubFailure
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubJson
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubMethod
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubRequest
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubTransport
import com.inscopexlabs.gitana.gitbridge.github.client.UpstreamErrorMapper
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Standard 1 – Stage 1: reads a repository through `GET /repos/{owner}/{repo}`.
 * Standard 1 – Stage 2: implements [RepositoryInfoPort] over the injected transport, which
 *                       owns the credential.
 * Standard 1 – Stage 3: malformed names, error statuses, redirects, transport and credential
 *                       failures and unreadable bodies all return a sanitized failure. A
 *                       repository counts as private only when GitHub says so explicitly.
 * Standard 2 – Stage 4: one suspending call and no state; the transport owns the dispatcher,
 *                       and cancellation propagates.
 * Standard 2 – Stage 5: tested over a fake transport (GitHubRepositoryInfoReaderS2Test).
 *
 * One attempt is made; the caller decides whether to retry. Spec 8.5, RTB-15, `RTB-D19`.
 */
class GitHubRepositoryInfoReader(private val transport: GitHubTransport) : RepositoryInfoPort {

    override suspend fun read(repository: String): RepositoryInfoResult {
        if (!REPOSITORY.matches(repository) || repository.substringAfter('/') in setOf(".", "..")) {
            return RepositoryInfoResult.Failed("The repository must be given as 'owner/name'", false)
        }
        return try {
            val response = transport.send(
                GitHubRequest(method = GitHubMethod.GET, path = "/repos/$repository"),
            )
            if (!response.isSuccessful) throw UpstreamErrorMapper.failure(response)
            val body = GitHubJson.parseObject(response.body)
                ?: throw GitHubFailure.malformed("repository")
            RepositoryInfoResult.Found(toInfo(body) ?: throw GitHubFailure.malformed("repository"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: GitHubFailure) {
            RepositoryInfoResult.Failed(e.error.message, e.error.retryable)
        } catch (e: BridgeException) {
            RepositoryInfoResult.Failed(e.error.message, e.error.retryable)
        } catch (e: Exception) {
            RepositoryInfoResult.Failed("The repository read failed: ${e.javaClass.simpleName}", false)
        }
    }

    /** Null when a required field is missing or mistyped. */
    private fun toInfo(body: JsonObject): RepositoryInfo? {
        val fullName = GitHubJson.string(body, "full_name") ?: return null
        val defaultBranch = GitHubJson.string(body, "default_branch") ?: return null
        val private = (body["private"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            ?: return null
        // `internal` repositories report private=true but are visible beyond the repository.
        val visibility = GitHubJson.string(body, "visibility")
        return RepositoryInfo(
            fullName = fullName,
            isPrivate = private && (visibility == null || visibility == "private"),
            defaultBranch = defaultBranch,
        )
    }

    private companion object {
        /** `RepositoryFullName` in `common.v1.json`. */
        val REPOSITORY = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,38}/[A-Za-z0-9_.-]{1,100}")
    }
}
