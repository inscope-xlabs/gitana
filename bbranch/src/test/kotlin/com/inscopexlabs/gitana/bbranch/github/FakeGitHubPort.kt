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
class FakeGitHubPort(
    private val isolateRepositories: Boolean = false,
) : BBranchGitHubPort {

    /** The metadata the fake reports for the repository. */
    var repositoryInfo: GitHubRepositoryInfo = GitHubRepositoryInfo(
        owner = "acme",
        name = "widgets",
        defaultBranch = "main",
        headSha = "1111111111111111111111111111111111111111",
    )

    /** When this is set, every call fails with it. */
    var failure: Throwable? = null

    /** When this is set, branch creation and file writes fail with it (reads still succeed). */
    var writeFailure: Throwable? = null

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

    /** The (call, repository) pairs, in the order they happened. */
    val repositoryCalls = mutableListOf<Pair<String, RepositoryRef>>()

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
        recordCall("readRepository", repository)
        failure?.let { throw it }
        if (delayMillis > 0L) {
            delay(delayMillis)
        }
        return repositoryInfo.copy(owner = repository.owner, name = repository.name)
    }

    override suspend fun createBranch(
        repository: RepositoryRef,
        branch: String,
        baseSha: String,
    ): GitHubBranch {
        recordCall("createBranch", repository)
        failure?.let { throw it }
        writeFailure?.let { throw it }
        branches[branchKey(repository, branch)] = baseSha
        return GitHubBranch(branch, baseSha)
    }

    override suspend fun writeFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
        content: String,
    ): GitHubFileEntry {
        recordCall("writeFile", repository)
        failure?.let { throw it }
        writeFailure?.let { throw it }
        val bytes = content.toByteArray(Charsets.UTF_8)
        files[key(repository, branch, path)] = bytes
        writtenFiles += path
        val bKey = branchKey(repository, branch)
        val previousHead = branches[bKey]
        if (previousHead != null) {
            val raw = (if (isolateRepositories) repository.fullName + "|" else "") +
                branch + "|" + path + "|" + previousHead + "|" + content
            val commitSha = "commit-" + shaOf(raw.toByteArray(Charsets.UTF_8))
            val cKey = commitKey(repository, commitSha)
            commitInfos[cKey] = GitHubCommitInfo(
                sha = commitSha,
                treeSha = "tree-" + commitSha,
                parents = listOf(previousHead),
            )
            val prefix = bKey + "|"
            val snapshot = linkedMapOf<String, ByteArray>()
            files.entries.filter { it.key.startsWith(prefix) }.forEach { (k, v) ->
                snapshot[k.removePrefix(prefix)] = v
            }
            commitSnapshots[cKey] = snapshot
            branches[bKey] = commitSha
        }
        return GitHubFileEntry(path, bytes.size.toLong(), "sha-" + path.hashCode(), isDirectory = false)
    }

    override suspend fun listFiles(
        repository: RepositoryRef,
        branch: String,
        directory: String,
    ): List<GitHubFileEntry> {
        recordCall("listFiles", repository)
        failure?.let { throw it }
        if (listFilesAnswer.isNotEmpty()) {
            return listFilesAnswer
        }
        val branchPrefix = branchKey(repository, branch) + "|"
        val prefix = branchPrefix + directory.trimEnd('/') + "/"
        return files.entries
            .filter { it.key.startsWith(prefix) }
            .map { entry ->
                GitHubFileEntry(
                    path = entry.key.substring(branchPrefix.length),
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
        recordCall("downloadFile", repository)
        failure?.let { throw it }
        if (corruptDownloads) {
            return "corrupted".toByteArray()
        }
        return files[key(repository, branch, path)] ?: downloadAnswer
    }

    override suspend fun deleteBranch(repository: RepositoryRef, branch: String): Boolean {
        recordCall("deleteBranch", repository)
        failure?.let { throw it }
        if (deleteFails) {
            throw IllegalStateException("The branch could not be deleted.")
        }
        branches.remove(branchKey(repository, branch))
        return true
    }

    override suspend fun branchExists(repository: RepositoryRef, branch: String): Boolean {
        recordCall("branchExists", repository)
        failure?.let { throw it }
        return branches.containsKey(branchKey(repository, branch))
    }

    override suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess {
        recordCall("checkAccess", repository)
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

    /** Commit metadata keyed by commit SHA (or repo:SHA when isolated). */
    private val commitInfos = linkedMapOf<String, GitHubCommitInfo>()

    /** File snapshots keyed by commit SHA (or repo:SHA when isolated) for pinned baseline reads and verification. */
    private val commitSnapshots = linkedMapOf<String, LinkedHashMap<String, ByteArray>>()

    /** The mode of every entry of a commit, keyed by commit key and path. */
    private val commitModes = linkedMapOf<String, LinkedHashMap<String, String>>()

    /** The type of every entry of a commit, keyed by commit key and path. */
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

    /** The pull requests that the fake opened with their target repository, in the order they happened. */
    val pullRequestsByRepository = mutableListOf<Pair<RepositoryRef, GitHubPullRequestRequest>>()

    /** The number that the fake gives to the next pull request. */
    var pullRequestNumber: Int = 101

    /** The identifier that the fake reports for the operator. */
    var authenticatedUserId: String = "9876543"

    /** When this is set, the read of the operator fails with it. */
    var userFailure: Throwable? = null

    /** Simulates an ambiguous timeout/failure after applying the ref update on the next `updateRef`. */
    var simulateAmbiguousUpdateRefError: Throwable? = null

    override suspend fun createBlob(repository: RepositoryRef, content: ByteArray): String {
        recordCall("createBlob", repository)
        failure?.let { throw it }
        val sha = "blob-" + shaOf(content)
        blobs[blobKey(repository, sha)] = content
        return sha
    }

    override suspend fun createTree(
        repository: RepositoryRef,
        baseTreeSha: String,
        entries: List<TreeEntry>,
    ): String {
        recordCall("createTree", repository)
        failure?.let { throw it }
        val sha = "tree-" + entries.joinToString(",") { it.path + ":" + (it.sha ?: "null") }
        trees[treeKey(repository, sha)] = entries
        return sha
    }

    override suspend fun createCommit(
        repository: RepositoryRef,
        message: String,
        treeSha: String,
        parents: List<String>,
    ): String {
        recordCall("createCommit", repository)
        failure?.let { throw it }
        commitMessages += message
        val raw = (if (isolateRepositories) repository.fullName + "|" else "") +
            message + "|" + treeSha + "|" + parents.joinToString(",")
        val digest = shaOf(raw.toByteArray(Charsets.UTF_8))
        val sha = if (isolateRepositories) digest.take(40) else "commit-" + digest
        val cKey = commitKey(repository, sha)
        commitTrees[cKey] = treeSha
        commitInfos[cKey] = GitHubCommitInfo(sha = sha, treeSha = treeSha, parents = parents)
        val snapshot = linkedMapOf<String, ByteArray>()
        val modes = linkedMapOf<String, String>()
        val types = linkedMapOf<String, String>()
        parents.firstOrNull()?.let { parentSha ->
            val pKey = commitKey(repository, parentSha)
            commitSnapshots[pKey]?.let { snapshot.putAll(it) }
                ?: branches.entries
                    .filter { entry -> !isolateRepositories || entry.key.startsWith(repository.fullName + ":") }
                    .firstOrNull { it.value == parentSha }
                    ?.let { (bKey, _) ->
                        val prefix = bKey + "|"
                        files.entries.filter { it.key.startsWith(prefix) }.forEach { (k, v) ->
                            snapshot[k.removePrefix(prefix)] = v
                        }
                    }
            commitModes[pKey]?.let { modes.putAll(it) }
            commitTypes[pKey]?.let { types.putAll(it) }
        }
        trees[treeKey(repository, treeSha)]?.forEach { entry ->
            modes[entry.path] = entry.mode
            types[entry.path] = entry.type
            if (entry.sha == null) {
                snapshot.remove(entry.path)
                modes.remove(entry.path)
                types.remove(entry.path)
            } else {
                blobs[blobKey(repository, entry.sha)]?.let { bytes -> snapshot[entry.path] = bytes }
            }
        }
        commitSnapshots[cKey] = snapshot
        commitModes[cKey] = modes
        commitTypes[cKey] = types
        return sha
    }

    override suspend fun updateRef(repository: RepositoryRef, branch: String, sha: String): Boolean {
        recordCall("updateRef", repository)
        failure?.let { throw it }
        val treeSha = commitTrees[commitKey(repository, sha)] ?: sha
        trees[treeKey(repository, treeSha)]?.forEach { entry ->
            if (entry.sha == null) {
                files.remove(key(repository, branch, entry.path))
            } else {
                blobs[blobKey(repository, entry.sha)]?.let { bytes -> files[key(repository, branch, entry.path)] = bytes }
            }
        }
        branches[branchKey(repository, branch)] = sha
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
        recordCall("readBranchHead", repository)
        failure?.let { throw it }
        return branches[branchKey(repository, branch)]
    }

    override suspend fun readFileAtCommit(
        repository: RepositoryRef,
        commitSha: String,
        path: String,
    ): ByteArray? {
        recordCall("readFileAtCommit", repository)
        failure?.let { throw it }
        commitSnapshots[commitKey(repository, commitSha)]?.let { return it[path] }
        return branches.entries
            .filter { entry -> !isolateRepositories || entry.key.startsWith(repository.fullName + ":") }
            .firstOrNull { it.value == commitSha }
            ?.let { (bKey, _) -> files[bKey + "|" + path] }
    }

    override suspend fun readCommitInfo(repository: RepositoryRef, sha: String): GitHubCommitInfo {
        recordCall("readCommitInfo", repository)
        failure?.let { throw it }
        val cKey = commitKey(repository, sha)
        return commitInfos[cKey] ?: GitHubCommitInfo(
            sha = sha,
            treeSha = commitTrees[cKey] ?: ("tree-" + sha),
            parents = emptyList(),
        )
    }

    override suspend fun readCommitTree(repository: RepositoryRef, sha: String): String {
        recordCall("readCommitTree", repository)
        failure?.let { throw it }
        return commitTrees[commitKey(repository, sha)] ?: ("tree-" + sha)
    }

    override suspend fun compareChanges(
        repository: RepositoryRef,
        base: String,
        head: String,
    ): List<ChangedFile> {
        recordCall("compareChanges", repository)
        failure?.let { throw it }
        if (changesAnswer.isNotEmpty()) {
            return changesAnswer
        }
        val baseSnapshot = snapshotAtCommit(repository, base)
        val headSnapshot = snapshotAtCommit(repository, head)
        if (baseSnapshot.isEmpty() && headSnapshot.isEmpty()) {
            return emptyList()
        }
        val paths = (baseSnapshot.keys + headSnapshot.keys).toSortedSet()
        return paths.mapNotNull { path ->
            val before = baseSnapshot[path]
            val after = headSnapshot[path]
            when {
                before == null && after != null -> ChangedFile(path, "added")
                before != null && after == null -> ChangedFile(path, "removed")
                before != null && after != null && !before.contentEquals(after) ->
                    ChangedFile(path, "modified")
                else -> null
            }
        }
    }

    override suspend fun readTreeAtCommit(
        repository: RepositoryRef,
        commitSha: String,
    ): List<GitHubTreeEntry> {
        recordCall("readTreeAtCommit", repository)
        failure?.let { throw it }
        if (truncateTree) {
            throw GitHubProviderException(
                422,
                "The provider truncated the tree of the commit " + commitSha + "; the tree is too large to read.",
            )
        }
        val cKey = commitKey(repository, commitSha)
        val snapshot = snapshotAtCommit(repository, commitSha)
        val modes = commitModes[cKey] ?: emptyMap()
        val types = commitTypes[cKey] ?: emptyMap()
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

    /** Stored pull requests per repository, used by [listPullRequests]. */
    val openedPullRequests: MutableList<Pair<RepositoryRef, GitHubPullRequest>> = mutableListOf()

    override suspend fun createPullRequest(
        repository: RepositoryRef,
        request: GitHubPullRequestRequest,
    ): GitHubPullRequest {
        recordCall("createPullRequest", repository)
        failure?.let { throw it }
        pullRequests += request
        pullRequestsByRepository += repository to request
        val number = pullRequestNumber++
        val headSha = branches[branchKey(repository, request.head)].orEmpty()
        val baseSha = branches[branchKey(repository, request.base)].orEmpty()
        val pr = GitHubPullRequest(
            number = number,
            url = "https://github.com/" + repository.owner + "/" + repository.name + "/pull/" + number,
            headSha = headSha,
            baseSha = baseSha,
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
        recordCall("listPullRequests", repository)
        failure?.let { throw it }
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

    /** The metadata of a commit that the fake wrote, or null when it wrote none. */
    fun commitInfo(sha: String): GitHubCommitInfo? = commitInfos[sha]

    /** The metadata of a commit that the fake wrote in [repository], or null when it wrote none. */
    fun commitInfo(repository: RepositoryRef, sha: String): GitHubCommitInfo? =
        commitInfos[commitKey(repository, sha)]

    /** Stores [content] under [path] of [branch], as if an agent had committed it. */
    fun simulateAgentCommit(branch: String, path: String, content: String) {
        files[branch + "|" + path] = content.toByteArray(Charsets.UTF_8)
    }

    /** Seeds a branch head in [repository]. */
    fun seedBranch(repository: RepositoryRef, branch: String, sha: String) {
        branches[branchKey(repository, branch)] = sha
    }

    /** Returns the branch head in [repository]. */
    fun branchHead(repository: RepositoryRef, branch: String): String? =
        branches[branchKey(repository, branch)]

    /** Returns the bytes of [path] on [branch] in [repository]. */
    fun fileContent(repository: RepositoryRef, branch: String, path: String): ByteArray? =
        files[key(repository, branch, path)]

    /** Seeds a baseline file at [commitSha] (and optionally [branch]) for patch tests. */
    fun seedCommitFile(commitSha: String, path: String, content: String, branch: String? = null) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        commitSnapshots.getOrPut(commitSha) { linkedMapOf() }[path] = bytes
        if (branch != null) {
            files[branch + "|" + path] = bytes
        }
    }

    /** Seeds a baseline file at [commitSha] (and optionally [branch]) inside [repository]. */
    fun seedCommitFile(
        repository: RepositoryRef,
        commitSha: String,
        path: String,
        content: String,
        branch: String? = null,
    ) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        commitSnapshots.getOrPut(commitKey(repository, commitSha)) { linkedMapOf() }[path] = bytes
        if (branch != null) {
            files[key(repository, branch, path)] = bytes
        }
    }

    private fun snapshotAtCommit(repository: RepositoryRef, commitSha: String): Map<String, ByteArray> {
        commitSnapshots[commitKey(repository, commitSha)]?.let { return it }
        return branches.entries
            .filter { entry -> !isolateRepositories || entry.key.startsWith(repository.fullName + ":") }
            .firstOrNull { it.value == commitSha }
            ?.let { (bKey, _) ->
                val prefix = bKey + "|"
                files.entries
                    .filter { it.key.startsWith(prefix) }
                    .associate { (key, value) -> key.removePrefix(prefix) to value }
            }
            ?: emptyMap()
    }

    private fun recordCall(name: String, repository: RepositoryRef) {
        calls += name
        repositoryCalls += name to repository
    }

    private fun branchKey(repository: RepositoryRef, branch: String): String =
        if (isolateRepositories) repository.fullName + ":" + branch else branch

    private fun commitKey(repository: RepositoryRef, sha: String): String =
        if (isolateRepositories) repository.fullName + ":" + sha else sha

    private fun treeKey(repository: RepositoryRef, treeSha: String): String =
        if (isolateRepositories) repository.fullName + ":" + treeSha else treeSha

    private fun blobKey(repository: RepositoryRef, blobSha: String): String =
        if (isolateRepositories) repository.fullName + ":" + blobSha else blobSha

    private fun key(repository: RepositoryRef, branch: String, path: String): String =
        branchKey(repository, branch) + "|" + path
}
