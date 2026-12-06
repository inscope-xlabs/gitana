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

    /** Stores [content] under [path] of [branch], as if an agent had committed it. */
    fun simulateAgentCommit(branch: String, path: String, content: String) {
        files[key(branch, path)] = content.toByteArray(Charsets.UTF_8)
    }

    private fun key(branch: String, path: String): String = branch + "|" + path
}
