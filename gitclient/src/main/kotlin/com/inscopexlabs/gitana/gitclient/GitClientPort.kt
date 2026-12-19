package com.inscopexlabs.gitana.gitclient

/**
 * Typed git-client surface for multi-file commits without a free-form shell.
 *
 * Backends:
 * - [com.inscopexlabs.gitana.gitclient.github.GitHubGitDataClient] — GitHub Git Data API
 * - [com.inscopexlabs.gitana.gitclient.jgit.JGitLocalGitClient] — local JGit repository
 *
 * This is intentionally separate from the RTB bridge tool surface, which must not
 * clone, checkout, or maintain a working tree.
 */
interface GitClientPort {

    /**
     * Creates [CreateBranchRequest.newBranch] from [CreateBranchRequest.baseRef].
     *
     * Does not create orphan/empty history; use [publishTree] with [CommitBase.EMPTY]
     * when the branch should start from an empty tree.
     */
    suspend fun createBranch(request: CreateBranchRequest): CreateBranchResult

    /**
     * Builds blobs + tree + commit and updates [PublishTreeRequest.branch].
     *
     * With [CommitBase.EMPTY], the commit has no parents (orphan-style asset branch).
     * With [CommitBase.FROM_REF], the tip of [PublishTreeRequest.baseRef] is the parent
     * and may seed [base_tree] when the backend supports it.
     */
    suspend fun publishTree(request: PublishTreeRequest): PublishTreeResult
}
