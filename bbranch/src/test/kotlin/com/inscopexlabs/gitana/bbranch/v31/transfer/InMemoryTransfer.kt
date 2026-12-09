package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.contract.sha256Hex

/**
 * The committer that the tests of the POC use.
 *
 * It keeps the branch of the task in memory, writes the content of the transfer in one
 * commit and moves the head of the branch to it. A deletion is applied as well, so that
 * the accepted work may remove a file.
 *
 * The double lives in the test source set, so that it can never be reached from the
 * production code of the app.
 */
class InMemoryTransferCommitter : TransferCommitter {

    private val trees = mutableMapOf<String, MutableMap<String, ByteArray>>()
    private val heads = mutableMapOf<String, String>()
    private val operations = mutableSetOf<String>()

    /** The reason of the failure of the next commit, when one is set. */
    var failNextCommitWith: String? = null

    override suspend fun commit(
        taskId: String,
        files: Map<String, ByteArray>,
        deletedPaths: List<String>,
        message: String,
        parentSha: String,
        operationId: String,
    ): String {
        failNextCommitWith?.let { reason ->
            failNextCommitWith = null
            throw IllegalStateException(reason)
        }
        val known = heads[taskId]
        if (!operations.add(operationId)) {
            return known ?: parentSha
        }
        val tree = trees.getOrPut(taskId) { mutableMapOf() }
        files.forEach { (path, bytes) -> tree[path] = bytes }
        deletedPaths.forEach { path -> tree.remove(path) }
        val digest = sha256Hex(
            (parentSha + "|" + message + "|" + files.keys.sorted().joinToString(",") + "|" +
                deletedPaths.sorted().joinToString(",")).toByteArray(Charsets.UTF_8),
        )
        heads[taskId] = "commit-" + digest
        return heads.getValue(taskId)
    }

    /** The tree of the branch of the task. */
    fun tree(taskId: String): Map<String, ByteArray> = trees[taskId]?.toMap() ?: emptyMap()

    /** The head of the branch of the task. */
    fun head(taskId: String): String? = heads[taskId]

    /** Seeds the branch of the task with a tree and a head. */
    fun seed(taskId: String, sha: String, tree: Map<String, ByteArray>) {
        trees[taskId] = tree.toMutableMap()
        heads[taskId] = sha
    }

    /** Moves the head of the branch of the task, as another writer would. */
    fun moveHead(taskId: String, sha: String, tree: Map<String, ByteArray> = tree(taskId)) {
        trees[taskId] = tree.toMutableMap()
        heads[taskId] = sha
    }
}

/**
 * The reader of the head of a branch that the in-memory committer holds.
 *
 * @property committer the committer that holds the branch.
 */
class InMemoryTaskHeadReader(private val committer: InMemoryTransferCommitter) : TaskHeadReader {

    override suspend fun head(taskId: String): TaskHead =
        TaskHead(sha = committer.head(taskId) ?: EMPTY_HEAD, tree = committer.tree(taskId))

    companion object {

        /** The head of a branch that does not exist yet. */
        const val EMPTY_HEAD: String = "0000000000000000000000000000000000000000"
    }
}
