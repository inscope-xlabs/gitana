package com.inscopexlabs.gitana.bbranch.github

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import kotlinx.coroutines.delay

/**
 * The provider stand-in that the tests of the Build Branch module use.
 *
 * The fake records what the workflow asked the provider to do, so that a test can assert
 * that the branch was created, that the task files were written and that the branch was
 * deleted, without a network (coding standards, Standard 2, Stage 5: "ViewModel testable
 * with a fake repository, no Robolectric required for logic").
 */
class FakeGitHubPort : BBranchGitHubPort {

    /** The metadata the fake reports for the repository. */
    var repositoryInfo: GitHubRepositoryInfo = GitHubRepositoryInfo(
        owner = "acme",
        name = "widgets",
        defaultBranch = "main",
        headSha = "1111111111111111111111111111111111111111",
    )

    /** When this is set, every call fails with it. */
    var failure: Throwable? = null

    /** The branches that exist, mapped to their commit. */
    val branches = linkedMapOf<String, String>()

    /** The files that exist, mapped to their bytes. */
    val files = linkedMapOf<String, ByteArray>()

    /** The files that the next listing answers with. */
    var listFilesAnswer: List<GitHubFileEntry> = emptyList()

    /** The bytes that the next download answers with. */
    var downloadAnswer: ByteArray = ByteArray(0)

    /** When this is true, every download answers with bytes that are not the stored ones. */
    var corruptDownloads: Boolean = false

    /** When this is greater than zero, every call waits that long. */
    var delayMillis: Long = 0L

    /** When this is true, the deletion of the branch fails. */
    var deleteFails: Boolean = false

    /** The access the fake reports for the repository. */
    var access: RepositoryAccess? = null

    /** The names of the calls, in the order they happened. */
    val calls = mutableListOf<String>()

    /** The messages of the commits that were written. */
    val commitMessages = mutableListOf<String>()

    /** The changes that the next comparison answers with. */
    var changesAnswer: List<ChangedFile> = emptyList()

    /** The login that the fake reports for the operator. */
    var authenticatedUser: String = "operator"

    private fun shaOf(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte) }

    /** The files that were written, in the order they happened. */
    val writtenFiles = mutableListOf<String>()

    override suspend fun readRepository(repository: RepositoryRef): GitHubRepositoryInfo {
        calls += "readRepository"
        failure?.let { throw it }
        if (delayMillis > 0L) {
            delay(delayMillis)
        }
        return repositoryInfo
    }

    override suspend fun createBranch(
        repository: RepositoryRef,
        branch: String,
        baseSha: String,
    ): GitHubBranch {
        calls += "createBranch"
        failure?.let { throw it }
        branches[branch] = baseSha
        return GitHubBranch(branch, baseSha)
    }

    override suspend fun writeFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
        content: String,
    ): GitHubFileEntry {
        calls += "writeFile"
        failure?.let { throw it }
        val bytes = content.toByteArray(Charsets.UTF_8)
        files[key(branch, path)] = bytes
        writtenFiles += path
        return GitHubFileEntry(path, bytes.size.toLong(), "sha-" + path.hashCode(), isDirectory = false)
    }

    override suspend fun listFiles(
        repository: RepositoryRef,
        branch: String,
        directory: String,
    ): List<GitHubFileEntry> {
        calls += "listFiles"
        failure?.let { throw it }
        if (listFilesAnswer.isNotEmpty()) {
            return listFilesAnswer
        }
        val prefix = directory.trimEnd('/') + "/"
        return files.entries
            .filter { it.key.startsWith(branch + "|" + prefix) }
            .map { entry ->
                GitHubFileEntry(
                    path = entry.key.substring((branch + "|").length),
                    sizeBytes = entry.value.size.toLong(),
                    sha = "sha-" + entry.key.hashCode(),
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
        calls += "downloadFile"
        failure?.let { throw it }
        if (corruptDownloads) {
            return "corrupted".toByteArray()
        }
        return files[key(branch, path)] ?: downloadAnswer
    }

    override suspend fun deleteBranch(repository: RepositoryRef, branch: String): Boolean {
        calls += "deleteBranch"
        failure?.let { throw it }
        if (deleteFails) {
            throw IllegalStateException("The branch could not be deleted.")
        }
        branches.remove(branch)
        return true
    }

    override suspend fun branchExists(repository: RepositoryRef, branch: String): Boolean {
        calls += "branchExists"
        failure?.let { throw it }
        return branches.containsKey(branch)
    }

    override suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess {
        calls += "checkAccess"
        failure?.let { throw it }
        return access ?: RepositoryAccess(
            repository = repository,
            exists = true,
            isPrivate = true,
            canRead = true,
            canWrite = true,
            defaultBranch = repositoryInfo.defaultBranch,
            headSha = repositoryInfo.headSha,
            message = "The repository is ready.",
        )
    }

    /** The blobs that were written, by their identifier. */
    private val blobs = linkedMapOf<String, ByteArray>()

    /** The trees that were written, by their identifier. */
    private val trees = linkedMapOf<String, List<TreeEntry>>()

    /** The tree of every commit that was written. */
    private val commitTrees = linkedMapOf<String, String>()

    /** Commit metadata keyed by commit SHA. */
    private val commitInfos = linkedMapOf<String, GitHubCommitInfo>()

    /** File snapshots keyed by commit SHA for pinned baseline reads and verification. */
    private val commitSnapshots = linkedMapOf<String, LinkedHashMap<String, ByteArray>>()

    /** The mode of every entry of a commit, keyed by commit SHA and path. */
    private val commitModes = linkedMapOf<String, LinkedHashMap<String, String>>()

    /** The type of every entry of a commit, keyed by commit SHA and path. */
    private val commitTypes = linkedMapOf<String, LinkedHashMap<String, String>>()

    /**
     * Extra tree entries that the fake reports for a commit, keyed by commit SHA.
     *
     * The tests use them for the entries that the fake cannot derive from a snapshot: a
     * symlink, a submodule or a path that the commit does not carry.
     */
    val extraTreeEntries = linkedMapOf<String, MutableList<GitHubTreeEntry>>()

    /** When this is true, the next tree read reports a truncated tree. */
    var truncateTree: Boolean = false

    /** The pull requests that the fake opened, in the order they happened. */
    val pullRequests = mutableListOf<GitHubPullRequestRequest>()

    /** The number that the fake gives to the next pull request. */
    var pullRequestNumber: Int = 101

    /** The identifier that the fake reports for the operator. */
    var authenticatedUserId: String = "9876543"

    /** When this is set, the read of the operator fails with it. */
    var userFailure: Throwable? = null

    /** Simulates an ambiguous timeout/failure after applying the ref update on the next `updateRef`. */
    var simulateAmbiguousUpdateRefError: Throwable? = null

    override suspend fun createBlob(repository: RepositoryRef, content: ByteArray): String {
        calls += "createBlob"
        failure?.let { throw it }
        val sha = "blob-" + shaOf(content)
        blobs[sha] = content
        return sha
    }

    override suspend fun createTree(
        repository: RepositoryRef,
        baseTreeSha: String,
        entries: List<TreeEntry>,
    ): String {
        calls += "createTree"
        failure?.let { throw it }
        val sha = "tree-" + entries.joinToString(",") { it.path + ":" + (it.sha ?: "null") }
        trees[sha] = entries
        return sha
    }

    override suspend fun createCommit(
        repository: RepositoryRef,
        message: String,
        treeSha: String,
        parents: List<String>,
    ): String {
        calls += "createCommit"
        failure?.let { throw it }
        commitMessages += message
        val sha = "commit-" + shaOf(
            (message + "|" + treeSha + "|" + parents.joinToString(",")).toByteArray(Charsets.UTF_8),
        )
        commitTrees[sha] = treeSha
        commitInfos[sha] = GitHubCommitInfo(sha = sha, treeSha = treeSha, parents = parents)
        val snapshot = linkedMapOf<String, ByteArray>()
        val modes = linkedMapOf<String, String>()
        val types = linkedMapOf<String, String>()
        parents.firstOrNull()?.let { parentSha ->
            commitSnapshots[parentSha]?.let { snapshot.putAll(it) }
                ?: branches.entries.firstOrNull { it.value == parentSha }?.let { (branchName, _) ->
                    val prefix = branchName + "|"
                    files.entries.filter { it.key.startsWith(prefix) }.forEach { (k, v) ->
                        snapshot[k.removePrefix(prefix)] = v
                    }
                }
            commitModes[parentSha]?.let { modes.putAll(it) }
            commitTypes[parentSha]?.let { types.putAll(it) }
        }
        trees[treeSha]?.forEach { entry ->
            modes[entry.path] = entry.mode
            types[entry.path] = entry.type
            if (entry.sha == null) {
                snapshot.remove(entry.path)
                modes.remove(entry.path)
                types.remove(entry.path)
            } else {
                blobs[entry.sha]?.let { bytes -> snapshot[entry.path] = bytes }
            }
        }
        commitSnapshots[sha] = snapshot
        commitModes[sha] = modes
        commitTypes[sha] = types
        return sha
    }

    override suspend fun updateRef(repository: RepositoryRef, branch: String, sha: String): Boolean {
        calls += "updateRef"
        failure?.let { throw it }
        val tree = commitTrees[sha] ?: sha
        trees[tree]?.forEach { entry ->
            if (entry.sha == null) {
                files.remove(key(branch, entry.path))
            } else {
                blobs[entry.sha]?.let { bytes -> files[key(branch, entry.path)] = bytes }
            }
        }
        branches[branch] = sha
        simulateAmbiguousUpdateRefError?.let { err ->
            simulateAmbiguousUpdateRefError = null
            throw err
        }
        return true
    }

    override suspend fun readAuthenticatedUser(): String {
        calls += "readAuthenticatedUser"
        failure?.let { throw it }
        return authenticatedUser
    }

    override suspend fun readBranchHead(repository: RepositoryRef, branch: String): String? {
        calls += "readBranchHead"
        failure?.let { throw it }
        return branches[branch]
    }

    override suspend fun readFileAtCommit(
        repository: RepositoryRef,
        commitSha: String,
        path: String,
    ): ByteArray? {
        calls += "readFileAtCommit"
        failure?.let { throw it }
        commitSnapshots[commitSha]?.let { return it[path] }
        return branches.entries.firstOrNull { it.value == commitSha }?.let { (branchName, _) ->
            files[key(branchName, path)]
        }
    }

    override suspend fun readCommitInfo(repository: RepositoryRef, sha: String): GitHubCommitInfo {
        calls += "readCommitInfo"
        failure?.let { throw it }
        return commitInfos[sha] ?: GitHubCommitInfo(
            sha = sha,
            treeSha = commitTrees[sha] ?: ("tree-" + sha),
            parents = emptyList(),
        )
    }

    override suspend fun readCommitTree(repository: RepositoryRef, sha: String): String {
        calls += "readCommitTree"
        failure?.let { throw it }
        return commitTrees[sha] ?: ("tree-" + sha)
    }

    override suspend fun compareChanges(
        repository: RepositoryRef,
        base: String,
        head: String,
    ): List<ChangedFile> {
        calls += "compareChanges"
        failure?.let { throw it }
        return changesAnswer
    }

    override suspend fun readTreeAtCommit(
        repository: RepositoryRef,
        commitSha: String,
    ): List<GitHubTreeEntry> {
        calls += "readTreeAtCommit"
        failure?.let { throw it }
        if (truncateTree) {
            throw GitHubProviderException(
                422,
                "The provider truncated the tree of the commit " + commitSha + "; the tree is too large to read.",
            )
        }
        val snapshot = commitSnapshots[commitSha]
            ?: branches.entries.firstOrNull { it.value == commitSha }?.let { (branchName, _) ->
                val prefix = branchName + "|"
                files.entries
                    .filter { it.key.startsWith(prefix) }
                    .associate { (key, value) -> key.removePrefix(prefix) to value }
            }
            ?: emptyMap()
        val modes = commitModes[commitSha] ?: emptyMap()
        val types = commitTypes[commitSha] ?: emptyMap()
        val derived = snapshot.entries.map { (path, bytes) ->
            GitHubTreeEntry(
                path = path,
                mode = modes[path] ?: "100644",
                type = types[path] ?: "blob",
                sha = "blob-" + shaOf(bytes),
                sizeBytes = bytes.size.toLong(),
            )
        }
        return derived + extraTreeEntries[commitSha].orEmpty()
    }

    override suspend fun readUser(token: String): GitHubUser {
        calls += "readUser"
        failure?.let { throw it }
        userFailure?.let { throw it }
        if (token.isBlank()) {
            throw IllegalArgumentException("No credential was given to read the operator.")
        }
        return GitHubUser(login = authenticatedUser, id = authenticatedUserId)
    }

    override suspend fun createPullRequest(
        repository: RepositoryRef,
        request: GitHubPullRequestRequest,
    ): GitHubPullRequest {
        calls += "createPullRequest"
        failure?.let { throw it }
        pullRequests += request
        val number = pullRequestNumber++
        return GitHubPullRequest(
            number = number,
            url = "https://github.com/" + repository.owner + "/" + repository.name + "/pull/" + number,
            headSha = "",
            baseSha = "",
        )
    }

    /** The metadata of a commit that the fake wrote, or null when it wrote none. */
    fun commitInfo(sha: String): GitHubCommitInfo? = commitInfos[sha]

    /** Stores [content] under [path] of [branch], as if an agent had committed it. */
    fun simulateAgentCommit(branch: String, path: String, content: String) {
        files[key(branch, path)] = content.toByteArray(Charsets.UTF_8)
    }

    /** Seeds a baseline file at [commitSha] (and optionally [branch]) for patch tests. */
    fun seedCommitFile(commitSha: String, path: String, content: String, branch: String? = null) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        commitSnapshots.getOrPut(commitSha) { linkedMapOf() }[path] = bytes
        if (branch != null) {
            files[key(branch, path)] = bytes
        }
    }

    private fun key(branch: String, path: String): String = branch + "|" + path
}
