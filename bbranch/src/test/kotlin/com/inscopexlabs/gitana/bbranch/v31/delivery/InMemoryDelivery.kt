package com.inscopexlabs.gitana.bbranch.v31.delivery

import com.inscopexlabs.gitana.bbranch.contract.sha256Hex

/**
 * In-memory reader for the target branch (for example `main`) used in POC tests.
 *
 * The double lives in the test source set, so that it can never be reached from the
 * production code of the app.
 */
class InMemoryTargetBranchReader : TargetBranchReader {

    private val heads = mutableMapOf<String, TargetBranchHead>()

    fun seed(
        branch: String,
        sha: String,
        tree: Map<String, ByteArray>,
        modes: Map<String, String> = emptyMap(),
    ) {
        heads[branch] = TargetBranchHead(branch, sha, tree, modes)
    }

    override suspend fun head(branch: String): TargetBranchHead =
        heads[branch] ?: throw IllegalStateException("Target branch $branch has not been seeded.")
}

/**
 * In-memory delivery branch committer that materializes `delivery/<task-id>` from an explicit
 * base commit SHA and produces a deterministic 40-char commit SHA.
 */
class InMemoryDeliveryBranchCommitter : DeliveryBranchCommitter {

    private val branchHeads = mutableMapOf<String, String>()
    private val branchTrees = mutableMapOf<String, Map<String, ByteArray>>()
    private val branchBaseShas = mutableMapOf<String, String>()
    private val commitMessages = mutableMapOf<String, String>()
    private val operations = mutableMapOf<String, String>()

    override suspend fun commit(
        taskId: String,
        branch: String,
        baseSha: String,
        baseTree: Map<String, ByteArray>,
        files: Map<String, ByteArray>,
        deletedPaths: List<String>,
        message: String,
        operationId: String,
    ): String {
        operations[operationId]?.let { existing -> return existing }
        val tree = baseTree.toMutableMap()
        files.forEach { (path, bytes) -> tree[path] = bytes }
        deletedPaths.forEach { path -> tree.remove(path) }
        val sha = sha256Hex(
            (branch + "|" + baseSha + "|" + message + "|" +
                files.keys.sorted().joinToString(",") + "|" +
                deletedPaths.sorted().joinToString(",")).toByteArray(Charsets.UTF_8),
        ).substring(0, 40)
        branchHeads[branch] = sha
        branchTrees[branch] = tree
        branchBaseShas[branch] = baseSha
        commitMessages[branch] = message
        operations[operationId] = sha
        return sha
    }

    fun head(branch: String): String? = branchHeads[branch]

    fun tree(branch: String): Map<String, ByteArray> = branchTrees[branch] ?: emptyMap()

    fun baseSha(branch: String): String? = branchBaseShas[branch]

    fun message(branch: String): String? = commitMessages[branch]
}

/**
 * In-memory pull request client recording opened final PRs.
 */
class InMemoryPullRequestClient : PullRequestClient {

    private val opened = mutableListOf<OpenedPullRequest>()

    override suspend fun createPullRequest(spec: PullRequestSpec): OpenedPullRequest {
        val number = opened.size + 101
        val pr = OpenedPullRequest(
            number = number,
            url = "https://github.com/inscope-xlabs/gitana/pull/$number",
            headBranch = spec.headBranch,
            baseBranch = spec.baseBranch,
            baseSha = spec.baseSha,
            headCommitSha = spec.headCommitSha,
        )
        opened += pr
        return pr
    }

    fun all(): List<OpenedPullRequest> = opened.toList()
}
