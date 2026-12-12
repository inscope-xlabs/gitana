package com.inscopexlabs.gitana.bbranch.v31.delivery

import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.transfer.InMemoryTransferCommitter

/**
 * In-memory reader for the target branch (for example `main`) used in POC tests.
 *
 * The double lives in the test source set, so that it can never be reached from the
 * production code of the app.
 */
class InMemoryTargetBranchReader : TargetBranchReader {

    private val heads = mutableMapOf<Pair<RepositoryRef, String>, TargetBranchHead>()

    fun seed(
        repository: RepositoryRef,
        branch: String,
        sha: String,
        tree: Map<String, ByteArray>,
        modes: Map<String, String> = emptyMap(),
    ) {
        heads[repository to branch] = TargetBranchHead(branch, sha, tree, modes)
    }

    fun seed(
        branch: String,
        sha: String,
        tree: Map<String, ByteArray>,
        modes: Map<String, String> = emptyMap(),
    ) = seed(InMemoryTransferCommitter.DEFAULT_REPOSITORY, branch, sha, tree, modes)

    override suspend fun head(repository: RepositoryRef, branch: String): TargetBranchHead =
        heads[repository to branch]
            ?: throw IllegalStateException("Target branch $branch in ${repository.fullName} has not been seeded.")
}

/**
 * In-memory delivery branch committer that materializes `delivery/<task-id>` from an explicit
 * base commit SHA and produces a deterministic 40-char commit SHA.
 */
class InMemoryDeliveryBranchCommitter : DeliveryBranchCommitter {

    private val branchHeads = mutableMapOf<Pair<RepositoryRef, String>, String>()
    private val branchTrees = mutableMapOf<Pair<RepositoryRef, String>, Map<String, ByteArray>>()
    private val branchBaseShas = mutableMapOf<Pair<RepositoryRef, String>, String>()
    private val commitMessages = mutableMapOf<Pair<RepositoryRef, String>, String>()
    private val operations = mutableMapOf<Pair<RepositoryRef, String>, String>()

    override suspend fun commit(
        repository: RepositoryRef,
        taskId: String,
        branch: String,
        baseSha: String,
        baseTree: Map<String, ByteArray>,
        files: Map<String, ByteArray>,
        deletedPaths: List<String>,
        message: String,
        operationId: String,
    ): String {
        operations[repository to operationId]?.let { existing -> return existing }
        val tree = baseTree.toMutableMap()
        files.forEach { (path, bytes) -> tree[path] = bytes }
        deletedPaths.forEach { path -> tree.remove(path) }
        val sha = sha256Hex(
            (repository.fullName + "|" + branch + "|" + baseSha + "|" + message + "|" +
                files.keys.sorted().joinToString(",") + "|" +
                deletedPaths.sorted().joinToString(",")).toByteArray(Charsets.UTF_8),
        ).substring(0, 40)
        val key = repository to branch
        branchHeads[key] = sha
        branchTrees[key] = tree
        branchBaseShas[key] = baseSha
        commitMessages[key] = message
        operations[repository to operationId] = sha
        return sha
    }

    fun head(repository: RepositoryRef, branch: String): String? = branchHeads[repository to branch]

    fun head(branch: String): String? = head(InMemoryTransferCommitter.DEFAULT_REPOSITORY, branch)

    fun tree(repository: RepositoryRef, branch: String): Map<String, ByteArray> =
        branchTrees[repository to branch] ?: emptyMap()

    fun tree(branch: String): Map<String, ByteArray> = tree(InMemoryTransferCommitter.DEFAULT_REPOSITORY, branch)

    fun baseSha(repository: RepositoryRef, branch: String): String? = branchBaseShas[repository to branch]

    fun baseSha(branch: String): String? = baseSha(InMemoryTransferCommitter.DEFAULT_REPOSITORY, branch)

    fun message(repository: RepositoryRef, branch: String): String? = commitMessages[repository to branch]

    fun message(branch: String): String? = message(InMemoryTransferCommitter.DEFAULT_REPOSITORY, branch)
}

/**
 * In-memory pull request client recording opened final PRs.
 */
class InMemoryPullRequestClient : PullRequestClient {

    private val opened = mutableListOf<Pair<RepositoryRef, OpenedPullRequest>>()

    override suspend fun createPullRequest(
        repository: RepositoryRef,
        spec: PullRequestSpec,
    ): OpenedPullRequest {
        val number = opened.size + 101
        val pr = OpenedPullRequest(
            number = number,
            url = "https://github.com/${repository.fullName}/pull/$number",
            headBranch = spec.headBranch,
            baseBranch = spec.baseBranch,
            baseSha = spec.baseSha,
            headCommitSha = spec.headCommitSha,
        )
        opened += repository to pr
        return pr
    }

    fun all(repository: RepositoryRef): List<OpenedPullRequest> =
        opened.filter { it.first == repository }.map { it.second }

    fun all(): List<OpenedPullRequest> = opened.map { it.second }
}
