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

    /**
     * Checks whether the token of the operator may work in the repository.
     *
     * The check answers the questions of the first step of the setup: does the repository
     * exist, is it private, may the token read it and may the token write its contents
     * (addendum, stage 2).
     */
    suspend fun checkAccess(repository: RepositoryRef): RepositoryAccess

    /**
     * Writes a blob and returns its identifier.
     *
     * The blob is the raw content of a file. It is the first step of the atomic commit
     * through the Git Data API (addendum, stage 5).
     */
    suspend fun createBlob(repository: RepositoryRef, content: ByteArray): String

    /**
     * Writes a tree and returns its identifier.
     *
     * @param baseTreeSha the tree that the new tree is built on.
     * @param entries the entries of the new tree.
     */
    suspend fun createTree(
        repository: RepositoryRef,
        baseTreeSha: String,
        entries: List<TreeEntry>,
    ): String

    /**
     * Writes a commit and returns its identifier.
     *
     * @param parents the commits that the new commit stands on.
     */
    suspend fun createCommit(
        repository: RepositoryRef,
        message: String,
        treeSha: String,
        parents: List<String>,
    ): String

    /**
     * Moves the branch to the given commit.
     */
    suspend fun updateRef(repository: RepositoryRef, branch: String, sha: String): Boolean

    /**
     * The login of the operator, as the token of the operator sees it.
     *
     * The identity is the uploader that the attestation records (decision D2).
     */
    suspend fun readAuthenticatedUser(): String

    /**
     * Reads the commit SHA that [branch] currently points at, or null when the branch does not exist.
     */
    suspend fun readBranchHead(repository: RepositoryRef, branch: String): String?

    /**
     * Reads the raw bytes of [path] at an exact [commitSha], or null when absent at that commit.
     */
    suspend fun readFileAtCommit(
        repository: RepositoryRef,
        commitSha: String,
        path: String,
    ): ByteArray?

    /**
     * The tree and parent commits of a commit.
     */
    suspend fun readCommitInfo(repository: RepositoryRef, sha: String): GitHubCommitInfo

    /**
     * The tree of a commit.
     *
     * The tree is the base of the new tree of the atomic commit (addendum, stage 5).
     */
    suspend fun readCommitTree(repository: RepositoryRef, sha: String): String

    /**
     * The files that changed between two commits.
     *
     * The comparison is the effective diff of a tier A agent, which pushed its work
     * itself (addendum, stage 5).
     */
    suspend fun compareChanges(
        repository: RepositoryRef,
        base: String,
        head: String,
    ): List<ChangedFile>

    /**
     * Reads the tree of a commit, flattened, with the mode and the size of every entry.
     *
     * The tree is read through the Git Data API, so that the mode of every file is known:
     * a symlink and a submodule can be refused before a single byte of them is read, and
     * the size of every file is known before it is downloaded. The provider reports a
     * truncated tree when the tree is too large to answer in one answer; the client fails
     * closed in that case instead of handing back a part of the tree.
     *
     * @param commitSha the commit whose tree is read.
     */
    suspend fun readTreeAtCommit(
        repository: RepositoryRef,
        commitSha: String,
    ): List<GitHubTreeEntry>

    /**
     * Reads the user that a credential speaks for.
     *
     * The credential is the one of the caller, not the token of the app: the identity of
     * an operator is proved by the provider and never by a name that the caller supplied.
     * The provider answers with a failure status when the credential is not valid.
     *
     * @param token the credential of the operator.
     */
    suspend fun readUser(token: String): GitHubUser

    /**
     * Opens a pull request from a branch of the repository onto another branch.
     *
     * @param request the title, the body and the two branches of the pull request.
     */
    suspend fun createPullRequest(
        repository: RepositoryRef,
        request: GitHubPullRequestRequest,
    ): GitHubPullRequest

    /**
     * Lists pull requests in [repository] matching optional [head] branch, [base] branch,
     * and [state] (`open`, `closed`, or `all`) for delivery reconciliation (spec §8.3, DEL-2).
     */
    suspend fun listPullRequests(
        repository: RepositoryRef,
        head: String? = null,
        base: String? = null,
        state: String = "all",
    ): List<GitHubPullRequest>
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
    val isPrivate: Boolean = false,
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

/**
 * Supplies the active GitHub token of the operator synchronously to provider adapters.
 *
 * Production composition injects [PersistentGitHubTokenSource], which loads the encrypted
 * credential from Android Keystore-backed storage asynchronously at startup and keeps only an
 * explicit in-memory working copy (ADD-004 / P4.0). The token is never logged and never written
 * into task files, agent prompts, navigation arguments, repository history, or [SavedStateHandle].
 */
interface GitHubTokenSource {

    /** Returns the active token without performing blocking I/O, or null when none is set. */
    fun currentToken(): String?

    /** Updates the in-memory working token only. Persistence requires an explicit save action. */
    fun setToken(token: String?)
}

/**
 * In-memory token holder for unit tests, Compose previews, and explicitly configured test graphs.
 *
 * The value is never written to storage. [toString] redacts it so that a token cannot reach a
 * log through an accidental string interpolation.
 */
class InMemoryGitHubTokenSource : GitHubTokenSource {

    @Volatile
    private var token: String? = null

    override fun currentToken(): String? = token

    override fun setToken(token: String?) {
        this.token = token?.takeIf { it.isNotBlank() }
    }

    override fun toString(): String = "InMemoryGitHubTokenSource(token=<redacted>)"
}
