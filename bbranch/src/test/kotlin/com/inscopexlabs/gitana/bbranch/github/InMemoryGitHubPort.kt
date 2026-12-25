package com.inscopexlabs.gitana.bbranch.github

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * An in-memory stand-in for [BBranchGitHubPort].
 *
 * It exists so that the operator interface can be exercised end to end without a network and
 * without a real repository, which is what Standard 1, Stage 1 asks for ("core behavior
 * implemented with hard-coded or dummy data").
 *
 * The port keeps the branches and the files of one repository in memory. When
 * [simulateAgentOutput] is on, the port also plays the part of the external agent: as soon as
 * the task files are written, it commits a stand-in output file into the task output
 * directory, so that the whole lifecycle of the POC can be demonstrated on a device.
 *
 * The double lives in the test source set, so that it can never be reached from the
 * production code of the app.
 */
class InMemoryGitHubPort(
    private val defaultBranch: String = "main",
    private val headSha: String = "0000000000000000000000000000000000000000",
    private val simulateAgentOutput: Boolean = true,
    private val simulatedOutputFileName: String = "result.md",
    private val simulatedOutputContent: String =
        "# Simulated agent output\n\nThis file was written by the in-memory provider stand-in, " +
            "not by a real agent.\n",
    private val repositoryExists: Boolean = true,
    private val isPrivate: Boolean = true,
    private val canRead: Boolean = true,
    private val canWrite: Boolean = true,
) : BBranchGitHubPort {

    /**
     * Whether commits get a 40-character hexadecimal identifier, as the real provider gives them.
     *
     * It is off by default, because older tests look for the `commit-` prefix. A test that runs
     * a gate over a real commit, which checks the format of the identifier, turns it on.
     */
    var hexCommitShas: Boolean = false

    private val branches = linkedMapOf<String, String>()
    private val files = linkedMapOf<String, ByteArray>()
    private val blobs = linkedMapOf<String, ByteArray>()
    private val trees = linkedMapOf<String, List<TreeEntry>>()
    private val commitInfos = linkedMapOf<String, GitHubCommitInfo>()
    private val commitSnapshots = linkedMapOf<String, LinkedHashMap<String, ByteArray>>()

    override suspend fun readRepository(repository: RepositoryRef): GitHubRepositoryInfo {
        branches.putIfAbsent(defaultBranch, headSha)
        return GitHubRepositoryInfo(
            owner = repository.owner,
            name = repository.name,
            defaultBranch = defaultBranch,
            headSha = branches.getValue(defaultBranch),
        )
    }

    override suspend fun createBranch(
        repository: RepositoryRef,
        branch: String,
        baseSha: String,
    ): GitHubBranch {
        if (branches.containsKey(branch)) {
            throw IllegalStateException("The branch already exists: " + branch)
        }
        branches[branch] = baseSha
        return GitHubBranch(name = branch, sha = baseSha)
    }

    override suspend fun writeFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
        content: String,
    ): GitHubFileEntry {
        requireBranch(branch)
        val bytes = content.toByteArray(Charsets.UTF_8)
        files[key(branch, path)] = bytes
        if (simulateAgentOutput && path.endsWith("/outputs/.gitkeep")) {
            val directory = path.removeSuffix(".gitkeep")
            val outputPath = directory + simulatedOutputFileName
            files[key(branch, outputPath)] = simulatedOutputContent.toByteArray(Charsets.UTF_8)
        }
        return GitHubFileEntry(
            path = path,
            sizeBytes = bytes.size.toLong(),
            sha = shaOf(bytes),
            isDirectory = false,
        )
    }

    override suspend fun listFiles(
        repository: RepositoryRef,
        branch: String,
        directory: String,
    ): List<GitHubFileEntry> {
        requireBranch(branch)
        val prefix = if (directory.endsWith("/")) directory else directory + "/"
        return files.entries
            .filter { it.key.startsWith(branch + "|" + prefix) }
            .map { entry ->
                GitHubFileEntry(
                    path = entry.key.substring((branch + "|").length),
                    sizeBytes = entry.value.size.toLong(),
                    sha = shaOf(entry.value),
                    isDirectory = false,
                )
            }
            .sortedBy { it.path }
    }

    override suspend fun downloadFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
    ): ByteArray {
        requireBranch(branch)
        return files[key(branch, path)]
            ?: throw NoSuchElementException("The file does not exist: " + path)
    }

    override suspend fun deleteBranch(repository: RepositoryRef, branch: String): Boolean {
        requireBranch(branch)
        branches.remove(branch)
        files.keys.filter { it.startsWith(branch + "|") }.forEach { files.remove(it) }
        return true
    }

    override suspend fun branchExists(repository: RepositoryRef, branch: String): Boolean =
        branches.containsKey(branch)

    override suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess {
        if (!repositoryExists) {
            return RepositoryAccess(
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
        }
        val message = when {
            !canRead -> "The token cannot read the repository. Give the token the permission " +
                "Metadata: read and try again."

            !canWrite -> "The token cannot write the contents of the repository. Give the token the " +
                "permission Contents: read and write and try again."

            else -> "The repository is ready. The default branch is " + defaultBranch +
                " and the base commit is " + headSha.take(12) + "."
        }
        return RepositoryAccess(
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

    override suspend fun createBlob(repository: RepositoryRef, content: ByteArray): String {
        val sha = "blob-" + shaOf(content)
        blobs[sha] = content
        return sha
    }

    override suspend fun createTree(
        repository: RepositoryRef,
        baseTreeSha: String,
        entries: List<TreeEntry>,
    ): String {
        val sha = "tree-" + shaOf(
            (baseTreeSha + "|" + entries.joinToString(",") { it.path + ":" + (it.sha ?: "null") })
                .toByteArray(Charsets.UTF_8),
        )
        trees[sha] = entries
        return sha
    }

    override suspend fun createCommit(
        repository: RepositoryRef,
        message: String,
        treeSha: String,
        parents: List<String>,
    ): String {
        val digest = shaOf(
            (message + "|" + treeSha + "|" + parents.joinToString(",")).toByteArray(Charsets.UTF_8),
        )
        val sha = if (hexCommitShas) digest.take(40) else "commit-" + digest
        commitInfos[sha] = GitHubCommitInfo(sha = sha, treeSha = treeSha, parents = parents)
        val snapshot = linkedMapOf<String, ByteArray>()
        parents.firstOrNull()?.let { parentSha ->
            commitSnapshots[parentSha]?.let { snapshot.putAll(it) }
                ?: branches.entries.firstOrNull { it.value == parentSha }?.let { (branchName, _) ->
                    val branchPrefix = branchName + "|"
                    files.entries.filter { it.key.startsWith(branchPrefix) }.forEach { (k, v) ->
                        snapshot[k.removePrefix(branchPrefix)] = v
                    }
                }
        }
        trees[treeSha]?.forEach { entry ->
            if (entry.sha == null) {
                snapshot.remove(entry.path)
            } else {
                blobs[entry.sha]?.let { bytes -> snapshot[entry.path] = bytes }
            }
        }
        commitSnapshots[sha] = snapshot
        return sha
    }

    override suspend fun updateRef(repository: RepositoryRef, branch: String, sha: String): Boolean {
        val treeSha = commitInfos[sha]?.treeSha ?: sha
        trees[treeSha]?.forEach { entry ->
            if (entry.sha == null) {
                files.remove(key(branch, entry.path))
            } else {
                blobs[entry.sha]?.let { bytes -> files[key(branch, entry.path)] = bytes }
            }
        }
        branches[branch] = sha
        return true
    }

    override suspend fun readAuthenticatedUser(): String = "operator"

    override suspend fun readBranchHead(repository: RepositoryRef, branch: String): String? =
        branches[branch]

    override suspend fun readFileAtCommit(
        repository: RepositoryRef,
        commitSha: String,
        path: String,
    ): ByteArray? {
        commitSnapshots[commitSha]?.let { return it[path] }
        return branches.entries.firstOrNull { it.value == commitSha }?.let { (branchName, _) ->
            files[key(branchName, path)]
        }
    }

    override suspend fun readCommitInfo(repository: RepositoryRef, sha: String): GitHubCommitInfo =
        commitInfos[sha] ?: GitHubCommitInfo(sha = sha, treeSha = "tree-" + sha, parents = emptyList())

    override suspend fun readCommitTree(repository: RepositoryRef, sha: String): String =
        readCommitInfo(repository, sha).treeSha

    override suspend fun compareChanges(
        repository: RepositoryRef,
        base: String,
        head: String,
    ): List<ChangedFile> = emptyList()

    override suspend fun readTreeAtCommit(
        repository: RepositoryRef,
        commitSha: String,
    ): List<GitHubTreeEntry> {
        val snapshot = commitSnapshots[commitSha]
            ?: branches.entries.firstOrNull { it.value == commitSha }?.let { (branchName, _) ->
                val branchPrefix = branchName + "|"
                files.entries
                    .filter { it.key.startsWith(branchPrefix) }
                    .associate { (key, value) -> key.removePrefix(branchPrefix) to value }
            }
            ?: emptyMap()
        return snapshot.map { (path, bytes) ->
            GitHubTreeEntry(
                path = path,
                mode = "100644",
                type = "blob",
                sha = "blob-" + shaOf(bytes),
                sizeBytes = bytes.size.toLong(),
            )
        }
    }

    override suspend fun readUser(token: String): GitHubUser {
        if (token.isBlank()) {
            throw IllegalArgumentException("No credential was given to read the operator.")
        }
        return GitHubUser(login = "operator", id = "9876543")
    }

    private val openedPullRequests = mutableListOf<Pair<RepositoryRef, GitHubPullRequest>>()

    override suspend fun createPullRequest(
        repository: RepositoryRef,
        request: GitHubPullRequestRequest,
    ): GitHubPullRequest {
        val number = 101 + openedPullRequests.size
        val pr = GitHubPullRequest(
            number = number,
            url = "https://github.com/" + repository.owner + "/" + repository.name + "/pull/" + number,
            headSha = branches[request.head].orEmpty(),
            baseSha = branches[request.base].orEmpty(),
            state = "open",
            headRef = request.head,
            baseRef = request.base,
        )
        openedPullRequests += repository to pr
        return pr
    }

    override suspend fun listPullRequests(
        repository: RepositoryRef,
        head: String?,
        base: String?,
        state: String,
    ): List<GitHubPullRequest> {
        val normalizedHead = head?.substringAfter(':')
        return openedPullRequests
            .filter { (repo, pr) ->
                repo == repository &&
                    (state == "all" || pr.state.equals(state, ignoreCase = true)) &&
                    (normalizedHead.isNullOrBlank() || pr.headRef == normalizedHead) &&
                    (base.isNullOrBlank() || pr.baseRef == base)
            }
            .map { it.second }
    }

    private fun requireBranch(branch: String) {
        if (!branches.containsKey(branch)) {
            throw NoSuchElementException("The branch does not exist: " + branch)
        }
    }

    private fun key(branch: String, path: String): String = branch + "|" + path

    private fun shaOf(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }
}
