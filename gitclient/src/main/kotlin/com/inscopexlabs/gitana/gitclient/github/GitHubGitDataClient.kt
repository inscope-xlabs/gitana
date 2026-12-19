package com.inscopexlabs.gitana.gitclient.github

import com.inscopexlabs.gitana.gitclient.CommitBase
import com.inscopexlabs.gitana.gitclient.CreateBranchRequest
import com.inscopexlabs.gitana.gitclient.CreateBranchResult
import com.inscopexlabs.gitana.gitclient.GitClientException
import com.inscopexlabs.gitana.gitclient.GitClientPort
import com.inscopexlabs.gitana.gitclient.PublishTreeRequest
import com.inscopexlabs.gitana.gitclient.PublishTreeResult
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * GitHub **Git Data API** backend: blobs → tree → commit → ref.
 *
 * No local working tree. Suitable for multi-file publishes (e.g. launcher icon packs)
 * and orphan-style branches ([CommitBase.EMPTY]).
 */
class GitHubGitDataClient(
    private val transport: GitHubApiTransport,
) : GitClientPort {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun createBranch(request: CreateBranchRequest): CreateBranchResult {
        val (owner, name) = splitRepo(request.repository)
        val sha = resolveCommitSha(owner, name, request.baseRef)
        val body = buildJsonObject {
            put("ref", "refs/heads/${request.newBranch}")
            put("sha", sha)
        }.toString()
        val response = transport.send("POST", "/repos/$owner/$name/git/refs", body)
        if (!response.isSuccessful) {
            throw GitClientException(
                "BRANCH_NOT_CREATED",
                "GitHub refused to create ${request.newBranch}: HTTP ${response.status}",
            )
        }
        val obj = parseObject(response.body)
        val ref = obj.string("ref") ?: "refs/heads/${request.newBranch}"
        val objectSha = obj.obj("object")?.string("sha") ?: sha
        return CreateBranchResult(ref = ref, sha = objectSha)
    }

    override suspend fun publishTree(request: PublishTreeRequest): PublishTreeResult {
        if (request.files.isEmpty()) {
            throw GitClientException("EMPTY_TREE", "publishTree requires at least one file")
        }
        val (owner, name) = splitRepo(request.repository)
        val branch = request.branch.trim().removePrefix("refs/heads/")

        val parentSha: String?
        val baseTreeSha: String?
        when (request.base) {
            CommitBase.EMPTY -> {
                parentSha = null
                baseTreeSha = null
            }
            CommitBase.FROM_REF -> {
                val base = request.baseRef?.trim().orEmpty()
                if (base.isEmpty()) {
                    throw GitClientException("BASE_REF_REQUIRED", "FROM_REF requires baseRef")
                }
                parentSha = resolveCommitSha(owner, name, base)
                baseTreeSha = resolveTreeSha(owner, name, parentSha)
            }
        }

        val treeEntries = request.files.map { file ->
            val blobSha = createBlob(owner, name, file.content)
            buildJsonObject {
                put("path", file.path.trimStart('/'))
                put("mode", file.mode)
                put("type", "blob")
                put("sha", blobSha)
            }
        }

        val treeBody = buildJsonObject {
            if (baseTreeSha != null) put("base_tree", baseTreeSha)
            put("tree", JsonArray(treeEntries))
        }.toString()
        val treeResponse = transport.send("POST", "/repos/$owner/$name/git/trees", treeBody)
        if (!treeResponse.isSuccessful) {
            throw GitClientException(
                "TREE_NOT_CREATED",
                "GitHub refused the tree: HTTP ${treeResponse.status}",
            )
        }
        val treeSha = parseObject(treeResponse.body).string("sha")
            ?: throw GitClientException("TREE_MALFORMED", "Tree response lacked sha")

        val commitBody = buildJsonObject {
            put("message", request.message)
            put("tree", treeSha)
            if (parentSha != null) {
                put("parents", buildJsonArray { add(JsonPrimitive(parentSha)) })
            }
            put(
                "author",
                buildJsonObject {
                    put("name", request.authorName)
                    put("email", request.authorEmail)
                },
            )
        }.toString()
        val commitResponse = transport.send("POST", "/repos/$owner/$name/git/commits", commitBody)
        if (!commitResponse.isSuccessful) {
            throw GitClientException(
                "COMMIT_NOT_CREATED",
                "GitHub refused the commit: HTTP ${commitResponse.status}",
            )
        }
        val commitSha = parseObject(commitResponse.body).string("sha")
            ?: throw GitClientException("COMMIT_MALFORMED", "Commit response lacked sha")

        val ref = "refs/heads/$branch"
        val existing = transport.send("GET", "/repos/$owner/$name/git/ref/heads/$branch", null)
        if (existing.isSuccessful) {
            val update = buildJsonObject {
                put("sha", commitSha)
                put("force", request.base == CommitBase.EMPTY)
            }.toString()
            val updated = transport.send("PATCH", "/repos/$owner/$name/git/refs/heads/$branch", update)
            if (!updated.isSuccessful) {
                throw GitClientException(
                    "REF_NOT_UPDATED",
                    "GitHub refused to update $ref: HTTP ${updated.status}",
                )
            }
        } else {
            val create = buildJsonObject {
                put("ref", ref)
                put("sha", commitSha)
            }.toString()
            val created = transport.send("POST", "/repos/$owner/$name/git/refs", create)
            if (!created.isSuccessful) {
                throw GitClientException(
                    "REF_NOT_CREATED",
                    "GitHub refused to create $ref: HTTP ${created.status}",
                )
            }
        }

        return PublishTreeResult(
            branch = branch,
            commitSha = commitSha,
            treeSha = treeSha,
            ref = ref,
        )
    }

    private suspend fun createBlob(owner: String, name: String, content: ByteArray): String {
        val encoded = Base64.getEncoder().encodeToString(content)
        val body = buildJsonObject {
            put("content", encoded)
            put("encoding", "base64")
        }.toString()
        val response = transport.send("POST", "/repos/$owner/$name/git/blobs", body)
        if (!response.isSuccessful) {
            throw GitClientException("BLOB_NOT_CREATED", "GitHub refused a blob: HTTP ${response.status}")
        }
        return parseObject(response.body).string("sha")
            ?: throw GitClientException("BLOB_MALFORMED", "Blob response lacked sha")
    }

    private suspend fun resolveCommitSha(owner: String, name: String, ref: String): String {
        val response = transport.send("GET", "/repos/$owner/$name/commits/${encode(ref)}", null)
        if (!response.isSuccessful) {
            throw GitClientException("REF_NOT_FOUND", "Could not resolve $ref: HTTP ${response.status}")
        }
        return parseObject(response.body).string("sha")
            ?: throw GitClientException("COMMIT_MALFORMED", "Commit lookup lacked sha")
    }

    private suspend fun resolveTreeSha(owner: String, name: String, commitSha: String): String {
        val response = transport.send("GET", "/repos/$owner/$name/git/commits/$commitSha", null)
        if (!response.isSuccessful) {
            throw GitClientException("COMMIT_NOT_FOUND", "Could not load commit $commitSha")
        }
        return parseObject(response.body).obj("tree")?.string("sha")
            ?: throw GitClientException("TREE_MALFORMED", "Commit lacked tree sha")
    }

    private fun splitRepo(repository: String): Pair<String, String> {
        val parts = repository.trim().split('/')
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            throw GitClientException("REPO_INVALID", "repository must be owner/name")
        }
        return parts[0] to parts[1]
    }

    private fun encode(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private fun parseObject(body: String): JsonObject =
        json.parseToJsonElement(body).jsonObject

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.obj(key: String): JsonObject? =
        this[key] as? JsonObject
}
