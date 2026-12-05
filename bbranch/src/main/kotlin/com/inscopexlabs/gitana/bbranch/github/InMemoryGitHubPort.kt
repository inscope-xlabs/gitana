package com.inscopexlabs.gitana.bbranch.github

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * An in-memory stand-in for [BBranchGitHubPort].
 *
 * It exists so that the operator interface can be exercised end to end without a network and
 * without a real repository, which is what Standard 1, Stage 1 asks for ("core behavior
 * implemented with hard-coded or dummy data").
 *
 * It is replaced by [BBranchGitHubClient] as soon as the real client is in place. The POC
 * never ships both at the same time: the composition root picks exactly one of them.
 */
class InMemoryGitHubPort : BBranchGitHubPort {

    override suspend fun readRepository(repository: RepositoryRef): GitHubRepositoryInfo =
        TODO("Standard 1, Stage 1: return the metadata of the stub repository.")

    override suspend fun createBranch(
        repository: RepositoryRef,
        branch: String,
        baseSha: String,
    ): GitHubBranch = TODO("Standard 1, Stage 1: record the stub branch.")

    override suspend fun writeFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
        content: String,
    ): GitHubFileEntry = TODO("Standard 1, Stage 1: record the stub file.")

    override suspend fun listFiles(
        repository: RepositoryRef,
        branch: String,
        directory: String,
    ): List<GitHubFileEntry> = TODO("Standard 1, Stage 1: return the stub files of the stub directory.")

    override suspend fun downloadFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
    ): ByteArray = TODO("Standard 1, Stage 1: return the stub bytes of the stub file.")

    override suspend fun deleteBranch(repository: RepositoryRef, branch: String): Boolean =
        TODO("Standard 1, Stage 1: forget the stub branch.")

    override suspend fun branchExists(repository: RepositoryRef, branch: String): Boolean =
        TODO("Standard 1, Stage 1: report whether the stub branch is still known.")
}
