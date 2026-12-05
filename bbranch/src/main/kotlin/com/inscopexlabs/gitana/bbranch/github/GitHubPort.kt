package com.inscopexlabs.gitana.bbranch.github

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * The provider operations the Build Branch workflow needs.
 *
 * This is the port that the workflow depends on. The GitHub implementation lives behind it,
 * so the workflow can be driven by a fake in a test (coding standards, Standard 2, Stage 5:
 * "Interfaces for data sources").
 */
interface BBranchGitHubPort {

    /**
     * Reads the repository identity and the commit the default branch points at.
     *
     * @return the repository metadata.
     */
    suspend fun readRepository(repository: RepositoryRef): GitHubRepositoryInfo

    /**
     * Creates [branch] from [baseSha].
     *
     * @return the created branch.
     */
    suspend fun createBranch(
        repository: RepositoryRef,
        branch: String,
        baseSha: String,
    ): GitHubBranch

    /**
     * Writes [content] to [path] on [branch] and reads the file back.
     *
     * @return the reference of the stored file.
     */
    suspend fun writeFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
        content: String,
    ): GitHubFileEntry

    /**
     * Lists the regular files directly under [directory] on [branch].
     */
    suspend fun listFiles(
        repository: RepositoryRef,
        branch: String,
        directory: String,
    ): List<GitHubFileEntry>

    /**
     * Downloads the bytes of [path] on [branch].
     */
    suspend fun downloadFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
    ): ByteArray

    /**
     * Deletes [branch] and verifies that the reference is gone.
     */
    suspend fun deleteBranch(repository: RepositoryRef, branch: String): Boolean

    /**
     * Reports whether [branch] still exists.
     */
    suspend fun branchExists(repository: RepositoryRef, branch: String): Boolean
}

/**
 * The metadata of a repository, as the provider reports it.
 *
 * @property owner the repository owner.
 * @property name the repository name.
 * @property defaultBranch the name of the default branch.
 * @property headSha the commit the default branch points at.
 */
data class GitHubRepositoryInfo(
    val owner: String,
    val name: String,
    val defaultBranch: String,
    val headSha: String,
)

/**
 * A branch reference on the provider.
 *
 * @property name the branch name without the refs/heads/ prefix.
 * @property sha the commit the branch points at.
 */
data class GitHubBranch(
    val name: String,
    val sha: String,
)

/**
 * A file on the provider.
 *
 * @property path the repository relative path.
 * @property sizeBytes the size the provider reported.
 * @property sha the blob identifier the provider reported.
 * @property isDirectory true when the path is a directory rather than a regular file.
 */
data class GitHubFileEntry(
    val path: String,
    val sizeBytes: Long,
    val sha: String,
    val isDirectory: Boolean = false,
)
