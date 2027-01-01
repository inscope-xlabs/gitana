package com.inscopexlabs.gitana.bbranch.github

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * The failure of a provider call that answered with a status other than 2xx.
 *
 * @property statusCode the status the provider answered with.
 */
class GitHubProviderException(
    val statusCode: Int,
    override val message: String,
) : IOException(message) {
    /** True when GitHub rejected the presented credential (HTTP 401 Unauthorized). */
    val isAuthenticationFailure: Boolean get() = statusCode == 401
}

/**
 * The GitHub implementation of [BBranchGitHubPort].
 *
 * The client is deliberately small and narrow. It uses the OkHttp dependency that the
 * application already has, it talks to the REST API of the repository provider directly, and
 * it shares nothing with the bridge, relay, session or approval flows of the host application
 * (POC plan, section 2).
 *
 * The token is read from the [GitHubTokenSource] for every call, so that the operator can
 * change it without rebuilding the client. It is never written to a task file, a log, or an
 * agent prompt (POC plan, section 9, rules 3 and 10).
 *
 * Standard 2, Stage 4: the network work runs on the injected [dispatcher], never on the
 * thread of the caller.
 * Standard 2, Stage 5: the HTTP client, the base address and the dispatcher are
 * constructor parameters, so a test can drive the client with a stubbed transport.
 */
class BBranchGitHubClient(
    private val tokenSource: GitHubTokenSource,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BBranchGitHubPort {

    override suspend fun readRepository(repository: RepositoryRef): GitHubRepositoryInfo =
        withContext(dispatcher) {
            val info = JSONObject(get("/repos/" + repository.owner + "/" + repository.name))
            val defaultBranch = info.getString("default_branch")
            val reference = JSONObject(
                get("/repos/" + repository.owner + "/" + repository.name + "/git/ref/heads/" + encodePath(defaultBranch)),
            )
            GitHubRepositoryInfo(
                owner = repository.owner,
                name = repository.name,
                defaultBranch = defaultBranch,
                headSha = reference.getJSONObject("object").getString("sha"),
                isPrivate = info.optBoolean("private", false),
            )
        }

    override suspend fun createBranch(
        repository: RepositoryRef,
        branch: String,
        baseSha: String,
    ): GitHubBranch = withContext(dispatcher) {
        val body = JSONObject()
            .put("ref", "refs/heads/" + branch)
            .put("sha", baseSha)
        val answer = JSONObject(
            post("/repos/" + repository.owner + "/" + repository.name + "/git/refs", body),
        )
        GitHubBranch(
            name = answer.getString("ref").removePrefix("refs/heads/"),
            sha = answer.getJSONObject("object").getString("sha"),
        )
    }

    override suspend fun writeFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
        content: String,
    ): GitHubFileEntry = withContext(dispatcher) {
        val body = JSONObject()
            .put("message", "Build Branch task file")
            .put("content", Base64.getEncoder().encodeToString(content.toByteArray(Charsets.UTF_8)))
            .put("branch", branch)
        val answer = JSONObject(
            put("/repos/" + repository.owner + "/" + repository.name + "/contents/" + encodePath(path), body),
        )
        val stored = answer.getJSONObject("content")
        GitHubFileEntry(
            path = stored.getString("path"),
            sizeBytes = stored.getLong("size"),
            sha = stored.getString("sha"),
            isDirectory = false,
        )
    }

    override suspend fun listFiles(
        repository: RepositoryRef,
        branch: String,
        directory: String,
    ): List<GitHubFileEntry> = withContext(dispatcher) {
        val answer = get(
            "/repos/" + repository.owner + "/" + repository.name + "/contents/" + encodePath(directory) +
                "?ref=" + encodeQuery(branch),
        )
        val array = org.json.JSONArray(answer)
        val entries = mutableListOf<GitHubFileEntry>()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            entries += GitHubFileEntry(
                path = item.getString("path"),
                sizeBytes = item.optLong("size", 0L),
                sha = item.optString("sha", ""),
                isDirectory = item.optString("type", "file") == "dir",
            )
        }
        entries
    }

    override suspend fun downloadFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
    ): ByteArray = withContext(dispatcher) {
        val answer = JSONObject(
            get(
                "/repos/" + repository.owner + "/" + repository.name + "/contents/" + encodePath(path) +
                    "?ref=" + encodeQuery(branch),
            ),
        )
        val encoded = answer.getString("content").replace("\n", "")
        Base64.getDecoder().decode(encoded)
    }

    override suspend fun deleteBranch(repository: RepositoryRef, branch: String): Boolean =
        withContext(dispatcher) {
            delete("/repos/" + repository.owner + "/" + repository.name + "/git/refs/heads/" + encodePath(branch))
            true
        }

    override suspend fun branchExists(repository: RepositoryRef, branch: String): Boolean =
        withContext(dispatcher) {
            try {
                get("/repos/" + repository.owner + "/" + repository.name + "/git/ref/heads/" + encodePath(branch))
                true
            } catch (failure: GitHubProviderException) {
                if (failure.statusCode == 404) false else throw failure
            }
        }

    override suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess = withContext(dispatcher) {
        val answer = try {
            JSONObject(get("/repos/" + repository.owner + "/" + repository.name))
        } catch (failure: GitHubProviderException) {
            return@withContext when (failure.statusCode) {
                404 -> RepositoryAccess(
                    repository = repository,
                    exists = false,
                    isPrivate = false,
                    canRead = false,
                    canWrite = false,
                    defaultBranch = "",
                    headSha = "",
                    message = "The repository " + repository.fullName +
                        " was not found. Check the owner and the name.",
                )

                403 -> RepositoryAccess(
                    repository = repository,
                    exists = true,
                    isPrivate = false,
                    canRead = false,
                    canWrite = false,
                    defaultBranch = "",
                    headSha = "",
                    message = "The token cannot read the repository. Give the token the permission " +
                        "Metadata: read and try again.",
                    missingPermission = "Metadata: read",
                )

                else -> throw failure
            }
        }
        val permissions = answer.optJSONObject("permissions")
        val canRead = permissions?.optBoolean("pull", false) ?: false
        val canWrite = permissions?.optBoolean("push", false) ?: false
        val isPrivate = answer.optBoolean("private", false)
        val defaultBranch = answer.optString("default_branch", "")
        val headSha = try {
            JSONObject(
                get("/repos/" + repository.owner + "/" + repository.name + "/git/ref/heads/" + encodePath(defaultBranch)),
            ).getJSONObject("object").getString("sha")
        } catch (failure: GitHubProviderException) {
            ""
        }
        val message = when {
            !canRead -> "The token cannot read the repository. Give the token the permission " +
                "Metadata: read and try again."

            !canWrite -> "The token cannot write the contents of the repository. Give the token the " +
                "permission Contents: read and write and try again."

            else -> "The repository is ready. The default branch is " + defaultBranch +
                " and the base commit is " + headSha.take(12) + "."
        }
        RepositoryAccess(
            repository = repository,
            exists = true,
            isPrivate = isPrivate,
            canRead = canRead,
            canWrite = canWrite,
            defaultBranch = defaultBranch,
            headSha = headSha,
            message = message,
            missingPermission = when {
                !canRead -> "Metadata: read"
                !canWrite -> "Contents: read and write"
                else -> null
            },
        )
    }

    override suspend fun createBlob(repository: RepositoryRef, content: ByteArray): String = withContext(dispatcher) {
        val body = JSONObject()
            .put("content", Base64.getEncoder().encodeToString(content))
            .put("encoding", "base64")
        JSONObject(
            post("/repos/" + repository.owner + "/" + repository.name + "/git/blobs", body),
        ).getString("sha")
    }

    override suspend fun createTree(
        repository: RepositoryRef,
        baseTreeSha: String,
        entries: List<TreeEntry>,
    ): String = withContext(dispatcher) {
        val body = JSONObject()
            .put("base_tree", baseTreeSha)
            .put(
                "tree",
                org.json.JSONArray().apply {
                    entries.forEach { entry ->
                        put(
                            JSONObject()
                                .put("path", entry.path)
                                .put("mode", entry.mode)
                                .put("type", entry.type)
                                .put("sha", entry.sha ?: JSONObject.NULL),
                        )
                    }
                },
            )
        JSONObject(
            post("/repos/" + repository.owner + "/" + repository.name + "/git/trees", body),
        ).getString("sha")
    }

    override suspend fun createCommit(
        repository: RepositoryRef,
        message: String,
        treeSha: String,
        parents: List<String>,
    ): String = withContext(dispatcher) {
        val body = JSONObject()
            .put("message", message)
            .put("tree", treeSha)
            .put("parents", org.json.JSONArray(parents))
        JSONObject(
            post("/repos/" + repository.owner + "/" + repository.name + "/git/commits", body),
        ).getString("sha")
    }

    override suspend fun updateRef(repository: RepositoryRef, branch: String, sha: String): Boolean =
        withContext(dispatcher) {
            val body = JSONObject().put("sha", sha).put("force", false)
            put("/repos/" + repository.owner + "/" + repository.name + "/git/refs/heads/" + encodePath(branch), body)
            true
        }

    override suspend fun readAuthenticatedUser(): String = withContext(dispatcher) {
        JSONObject(get("/user")).getString("login")
    }

    override suspend fun readBranchHead(repository: RepositoryRef, branch: String): String? =
        withContext(dispatcher) {
            try {
                val reference = JSONObject(
                    get("/repos/" + repository.owner + "/" + repository.name + "/git/ref/heads/" + encodePath(branch)),
                )
                reference.getJSONObject("object").getString("sha")
            } catch (failure: GitHubProviderException) {
                if (failure.statusCode == 404) null else throw failure
            }
        }

    override suspend fun readFileAtCommit(
        repository: RepositoryRef,
        commitSha: String,
        path: String,
    ): ByteArray? = withContext(dispatcher) {
        try {
            val raw = get(
                "/repos/" + repository.owner + "/" + repository.name + "/contents/" + encodePath(path) +
                    "?ref=" + encodeQuery(commitSha),
            )
            if (raw.trimStart().startsWith("[")) {
                return@withContext null
            }
            val answer = JSONObject(raw)
            if (answer.optString("type", "file") != "file") {
                return@withContext null
            }
            val encoded = answer.getString("content").replace("\n", "")
            Base64.getDecoder().decode(encoded)
        } catch (failure: GitHubProviderException) {
            if (failure.statusCode == 404) null else throw failure
        }
    }

    override suspend fun readCommitInfo(repository: RepositoryRef, sha: String): GitHubCommitInfo =
        withContext(dispatcher) {
            val commit = JSONObject(
                get("/repos/" + repository.owner + "/" + repository.name + "/git/commits/" + encodePath(sha)),
            )
            val treeSha = commit.getJSONObject("tree").getString("sha")
            val parentsArray = commit.optJSONArray("parents")
            val parents = if (parentsArray == null) {
                emptyList()
            } else {
                (0 until parentsArray.length()).map { idx ->
                    parentsArray.getJSONObject(idx).getString("sha")
                }
            }
            GitHubCommitInfo(
                sha = commit.optString("sha", sha),
                treeSha = treeSha,
                parents = parents,
            )
        }

    override suspend fun readCommitTree(repository: RepositoryRef, sha: String): String =
        readCommitInfo(repository, sha).treeSha

    override suspend fun compareChanges(
        repository: RepositoryRef,
        base: String,
        head: String,
    ): List<ChangedFile> = withContext(dispatcher) {
        val answer = JSONObject(
            get("/repos/" + repository.owner + "/" + repository.name + "/compare/" + base + "..." + head),
        )
        val files = answer.optJSONArray("files") ?: return@withContext emptyList()
        (0 until files.length()).map { index ->
            val item = files.getJSONObject(index)
            ChangedFile(
                path = item.getString("filename"),
                status = item.optString("status", "modified"),
                previousPath = item.optString("previous_filename", "").takeIf { it.isNotEmpty() },
                mode = item.optString("mode", "100644"),
            )
        }
    }

    override suspend fun readTreeAtCommit(
        repository: RepositoryRef,
        commitSha: String,
    ): List<GitHubTreeEntry> = withContext(dispatcher) {
        val treeSha = readCommitTree(repository, commitSha)
        val answer = JSONObject(
            get(
                "/repos/" + repository.owner + "/" + repository.name + "/git/trees/" + encodePath(treeSha) +
                    "?recursive=1",
            ),
        )
        if (answer.optBoolean("truncated", false)) {
            // The provider answers with a part of the tree when the tree is too large. The
            // caller has to see the whole tree or nothing, so the read fails closed here.
            throw GitHubProviderException(
                422,
                "The provider truncated the tree of the commit " + commitSha + "; the tree is too large to read.",
            )
        }
        val array = answer.optJSONArray("tree") ?: return@withContext emptyList()
        (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            GitHubTreeEntry(
                path = item.getString("path"),
                mode = item.optString("mode", "100644"),
                type = item.optString("type", "blob"),
                sha = item.optString("sha", ""),
                sizeBytes = item.optLong("size", 0L),
            )
        }
    }

    override suspend fun readUser(token: String): GitHubUser = withContext(dispatcher) {
        if (token.isBlank()) {
            throw IllegalArgumentException("No credential was given to read the operator.")
        }
        val answer = JSONObject(
            execute(
                Request.Builder().url(baseUrl + "/user").get().build(),
                token,
            ),
        )
        GitHubUser(
            login = answer.optString("login", ""),
            id = answer.optString("id", ""),
        )
    }

    override suspend fun createPullRequest(
        repository: RepositoryRef,
        request: GitHubPullRequestRequest,
    ): GitHubPullRequest = withContext(dispatcher) {
        val body = JSONObject()
            .put("title", request.title)
            .put("body", request.body)
            .put("head", request.head)
            .put("base", request.base)
        val answer = JSONObject(
            post("/repos/" + repository.owner + "/" + repository.name + "/pulls", body),
        )
        GitHubPullRequest(
            number = answer.getInt("number"),
            url = answer.optString("html_url", ""),
            headSha = answer.optJSONObject("head")?.optString("sha", "") ?: "",
            baseSha = answer.optJSONObject("base")?.optString("sha", "") ?: "",
            state = answer.optString("state", "open"),
            headRef = answer.optJSONObject("head")?.optString("ref", "") ?: request.head,
            baseRef = answer.optJSONObject("base")?.optString("ref", "") ?: request.base,
        )
    }

    override suspend fun listPullRequests(
        repository: RepositoryRef,
        head: String?,
        base: String?,
        state: String,
    ): List<GitHubPullRequest> = withContext(dispatcher) {
        val params = buildList {
            add("state=" + encodeQuery(state))
            if (!head.isNullOrBlank()) {
                val qualifiedHead = if (head.contains(':')) head else repository.owner + ":" + head
                add("head=" + encodeQuery(qualifiedHead))
            }
            if (!base.isNullOrBlank()) {
                add("base=" + encodeQuery(base))
            }
        }
        val query = if (params.isEmpty()) "" else "?" + params.joinToString("&")
        val array = org.json.JSONArray(
            get("/repos/" + repository.owner + "/" + repository.name + "/pulls" + query),
        )
        (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            val headObj = item.optJSONObject("head")
            val baseObj = item.optJSONObject("base")
            GitHubPullRequest(
                merged = !item.isNull("merged_at"),
                number = item.getInt("number"),
                url = item.optString("html_url", ""),
                headSha = headObj?.optString("sha", "") ?: "",
                baseSha = baseObj?.optString("sha", "") ?: "",
                state = item.optString("state", "open"),
                headRef = headObj?.optString("ref", "") ?: "",
                baseRef = baseObj?.optString("ref", "") ?: "",
            )
        }
    }

    private suspend fun get(path: String): String = execute(
        Request.Builder().url(baseUrl + path).get().build(),
    )

    private suspend fun post(path: String, body: JSONObject): String = execute(
        Request.Builder()
            .url(baseUrl + path)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build(),
    )

    private suspend fun put(path: String, body: JSONObject): String = execute(
        Request.Builder()
            .url(baseUrl + path)
            .put(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build(),
    )

    private suspend fun delete(path: String): String = execute(
        Request.Builder().url(baseUrl + path).delete().build(),
    )

    /**
     * Sends the request and reads the answer.
     *
     * @param credential the credential of the request. When it is null, the token of the
     * app is used; the operator identity is read with the credential of the operator, so
     * that the identity is proved by the provider and not by the app.
     */
    private suspend fun execute(request: Request, credential: String? = null): String {
        val token = if (credential != null) {
            credential
        } else {
            val persistence = tokenSource as? CredentialPersistence
            if (persistence != null && persistence.status.value == CredentialStatus.LOADING) {
                persistence.awaitLoaded()
                if (persistence.status.value == CredentialStatus.LOADING && tokenSource.currentToken() == null) {
                    throw IllegalStateException("GitHub credential is still loading.")
                }
            }
            tokenSource.currentToken()
                ?: throw IllegalStateException("No GitHub token was set for the Build Branch task.")
        }
        val authorized = request.newBuilder()
            .header("Authorization", "Bearer " + token)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        httpClient.newCall(authorized).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = if (response.code == 401) {
                    "GitHub rejected the credential (HTTP 401). Replace or remove the saved token."
                } else {
                    "The repository provider answered with the status " + response.code + "."
                }
                throw GitHubProviderException(response.code, message)
            }
            return body
        }
    }

    /**
     * Percent encodes every segment of a repository path.
     *
     * The separators are kept, so that a path stays a path, and every other character is
     * encoded, so that a path cannot break out of the request (spec v3, section 5.5).
     */
    private fun encodePath(path: String): String =
        path.split("/").joinToString("/") { segment -> encodeSegment(segment) }

    private fun encodeQuery(value: String): String = encodeSegment(value)

    private fun encodeSegment(segment: String): String =
        segment.toByteArray(Charsets.UTF_8).joinToString("") { byte ->
            val value = byte.toInt() and 0xFF
            val character = value.toChar()
            if (character.isLetterOrDigit() || character in "-._~") {
                character.toString()
            } else {
                "%" + value.toString(16).uppercase().padStart(2, '0')
            }
        }

    companion object {

        /** The address of the provider API. */
        const val DEFAULT_BASE_URL: String = "https://api.github.com"

        /** The media type of the request bodies. */
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /** The HTTP client that the client uses when the caller does not supply one. */
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
