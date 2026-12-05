package com.inscopexlabs.gitana.bbranch.github

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * The GitHub implementation of [BBranchGitHubPort].
 *
 * The client is deliberately small and narrow. It uses the OkHttp dependency that the
 * application already has, it talks to the REST API of the repository provider directly, and
 * it shares nothing with the bridge, relay, session or approval flows of the host application
 * (POC plan, section 2).
 *
 * The token is held in memory for the lifetime of the client and is never written to a task
 * file, a log, or an agent prompt (POC plan, section 9, rules 3 and 10).
 */
class BBranchGitHubClient(
    // TODO(Standard 1, Stage 2): take the token and the HTTP client as constructor
    // parameters, so that the client can be driven by a fake transport in a unit test.
) : BBranchGitHubPort {

    override suspend fun readRepository(repository: RepositoryRef): GitHubRepositoryInfo =
        TODO("Standard 1, Stage 1: read the repository metadata and the head commit of the default branch.")

    override suspend fun createBranch(
        repository: RepositoryRef,
        branch: String,
        baseSha: String,
    ): GitHubBranch = TODO("Standard 1, Stage 1: create refs/heads/<branch> at <baseSha> and read it back.")

    override suspend fun writeFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
        content: String,
    ): GitHubFileEntry = TODO("Standard 1, Stage 1: write the file with the contents API and read it back.")

    override suspend fun listFiles(
        repository: RepositoryRef,
        branch: String,
        directory: String,
    ): List<GitHubFileEntry> = TODO("Standard 1, Stage 1: list the regular files of the output directory.")

    override suspend fun downloadFile(
        repository: RepositoryRef,
        branch: String,
        path: String,
    ): ByteArray = TODO("Standard 1, Stage 1: download the bytes of one file.")

    override suspend fun deleteBranch(repository: RepositoryRef, branch: String): Boolean =
        TODO("Standard 1, Stage 1: delete refs/heads/<branch> and verify that it is gone.")

    override suspend fun branchExists(repository: RepositoryRef, branch: String): Boolean =
        TODO("Standard 1, Stage 1: report whether the branch reference still exists.")
}
