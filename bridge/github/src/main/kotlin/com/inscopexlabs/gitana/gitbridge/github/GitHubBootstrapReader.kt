// bridge/github/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/github/GitHubBootstrapReader.kt
package com.inscopexlabs.gitana.gitbridge.github

import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.core.ports.BootstrapReadPort
import com.inscopexlabs.gitana.gitbridge.core.ports.BranchHeadRead
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitChange
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitRead
import com.inscopexlabs.gitana.gitbridge.core.ports.PathRead
import com.inscopexlabs.gitana.gitbridge.core.ports.ReadFailure
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubFailure
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubJson
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubMethod
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubRequest
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubResponse
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubTransport
import com.inscopexlabs.gitana.gitbridge.github.client.UpstreamErrorMapper
import com.inscopexlabs.gitana.gitbridge.github.client.encodePathSegments
import com.inscopexlabs.gitana.gitbridge.github.codec.Base64Content
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Standard 1 – Stage 1: reads a branch head, a commit and a path through the GitHub REST API.
 * Standard 1 – Stage 2: implements [BootstrapReadPort] over the injected transport, which owns
 *                       the credential. Every request is a `GET`.
 * Standard 1 – Stage 3: only a 404 means "missing". Other statuses, transport and credential
 *                       failures and unreadable bodies return a sanitized failure.
 *
 * Callers pass a repository and paths already checked by the Session Plan. Spec 8.4, RTB-15, RTB-44.
 */
class GitHubBootstrapReader(private val transport: GitHubTransport) : BootstrapReadPort {

    override suspend fun branchHead(repository: String, branch: String): BranchHeadRead =
        guarded({ BranchHeadRead.Failed(it) }) {
            val response = get("/repos/$repository/git/ref/heads/${encodePathSegments(branch)}")
            if (response.status == HTTP_NOT_FOUND) return@guarded BranchHeadRead.Missing
            val target = GitHubJson.obj(parse(response, "reference"), "object")
            val sha = target?.takeIf { GitHubJson.string(it, "type") == "commit" }
                ?.let { GitHubJson.string(it, "sha") }
                ?: throw GitHubFailure.malformed("reference")
            BranchHeadRead.Found(sha)
        }

    override suspend fun commit(repository: String, sha: String): CommitRead =
        guarded({ CommitRead.Failed(it) }) {
            val body = parse(get("/repos/$repository/commits/${encodePathSegments(sha)}"), "commit")
            val parents = (body["parents"] as? JsonArray ?: throw GitHubFailure.malformed("commit"))
                .map { entry ->
                    (entry as? JsonObject)?.let { GitHubJson.string(it, "sha") }
                        ?: throw GitHubFailure.malformed("commit")
                }
            val changes = (body["files"] as? JsonArray ?: throw GitHubFailure.malformed("commit"))
                .map { entry ->
                    val file = entry as? JsonObject ?: throw GitHubFailure.malformed("commit")
                    CommitChange(
                        path = GitHubJson.string(file, "filename")
                            ?: throw GitHubFailure.malformed("commit"),
                        status = GitHubJson.string(file, "status")
                            ?: throw GitHubFailure.malformed("commit"),
                    )
                }
            CommitRead.Found(parents, changes)
        }

    override suspend fun path(repository: String, path: String, sha: String): PathRead =
        guarded({ PathRead.Failed(it) }) {
            val response = get(
                "/repos/$repository/contents/${encodePathSegments(path)}",
                mapOf("ref" to sha),
            )
            if (response.status == HTTP_NOT_FOUND) return@guarded PathRead.Missing
            if (!response.isSuccessful) throw UpstreamErrorMapper.failure(response)
            // A directory is answered with an array of its entries.
            if (GitHubJson.parseArray(response.body) != null) return@guarded PathRead.Other
            val body = parse(response, "contents")
            val encoded = GitHubJson.string(body, "content")
            if (GitHubJson.string(body, "type") != "file" ||
                GitHubJson.string(body, "encoding") != "base64" ||
                encoded == null
            ) {
                return@guarded PathRead.Other
            }
            when (val decoded = Base64Content.decode(encoded)) {
                is Base64Content.DecodeResult.Decoded -> PathRead.File(decoded.content)
                is Base64Content.DecodeResult.Rejected -> PathRead.Other
            }
        }

    private suspend fun get(path: String, query: Map<String, String> = emptyMap()): GitHubResponse =
        transport.send(GitHubRequest(method = GitHubMethod.GET, path = path, query = query))

    private fun parse(response: GitHubResponse, what: String): JsonObject {
        if (!response.isSuccessful) throw UpstreamErrorMapper.failure(response)
        return GitHubJson.parseObject(response.body) ?: throw GitHubFailure.malformed(what)
    }

    private suspend fun <T> guarded(failed: (ReadFailure) -> T, block: suspend () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: GitHubFailure) {
            failed(ReadFailure(e.error.message, e.error.retryable))
        } catch (e: BridgeException) {
            failed(ReadFailure(e.error.message, e.error.retryable))
        } catch (e: Exception) {
            failed(ReadFailure("The repository read failed: ${e.javaClass.simpleName}", false))
        }

    private companion object {
        const val HTTP_NOT_FOUND = 404
    }
}
