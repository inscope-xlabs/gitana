package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * The committer that the tests of the POC use.
 *
 * It keeps the branch of the task in memory, scoped by repository and task id, writes the
 * content of the transfer in one commit and moves the head of the branch to it. A deletion
 * is applied as well, so that the accepted work may remove a file.
 *
 * The double lives in the test source set, so that it can never be reached from the
 * production code of the app.
 */
class InMemoryTransferCommitter : TransferCommitter {

    private val trees = mutableMapOf<Pair<RepositoryRef, String>, MutableMap<String, ByteArray>>()
    private val heads = mutableMapOf<Pair<RepositoryRef, String>, String>()
    private val operations = mutableSetOf<Pair<RepositoryRef, String>>()

    /** The reason of the failure of the next commit, when one is set. */
    var failNextCommitWith: String? = null

    override suspend fun commit(
        repository: RepositoryRef,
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
        val key = repository to taskId
        val known = heads[key]
        if (!operations.add(repository to operationId)) {
            return known ?: parentSha
        }
        val tree = trees.getOrPut(key) { mutableMapOf() }
        files.forEach { (path, bytes) -> tree[path] = bytes }
        deletedPaths.forEach { path -> tree.remove(path) }
        val digest = sha256Hex(
            (repository.fullName + "|" + parentSha + "|" + message + "|" +
                files.keys.sorted().joinToString(",") + "|" +
                deletedPaths.sorted().joinToString(",")).toByteArray(Charsets.UTF_8),
        )
        heads[key] = "commit-" + digest
        return heads.getValue(key)
    }

    /** The tree of the branch of the task in [repository]. */
    fun tree(repository: RepositoryRef, taskId: String): Map<String, ByteArray> =
        trees[repository to taskId]?.toMap() ?: emptyMap()

    /** The tree of the branch of the task in the default fixture repository. */
    fun tree(taskId: String): Map<String, ByteArray> = tree(DEFAULT_REPOSITORY, taskId)

    /** The head of the branch of the task in [repository]. */
    fun head(repository: RepositoryRef, taskId: String): String? = heads[repository to taskId]

    /** The head of the branch of the task in the default fixture repository. */
    fun head(taskId: String): String? = head(DEFAULT_REPOSITORY, taskId)

    /** Seeds the branch of the task in [repository] with a tree and a head. */
    fun seed(repository: RepositoryRef, taskId: String, sha: String, tree: Map<String, ByteArray>) {
        val key = repository to taskId
        trees[key] = tree.toMutableMap()
        heads[key] = sha
    }

    /** Seeds the branch of the task in the default fixture repository with a tree and a head. */
    fun seed(taskId: String, sha: String, tree: Map<String, ByteArray>) =
        seed(DEFAULT_REPOSITORY, taskId, sha, tree)

    /** Moves the head of the branch of the task in [repository], as another writer would. */
    fun moveHead(
        repository: RepositoryRef,
        taskId: String,
        sha: String,
        tree: Map<String, ByteArray> = tree(repository, taskId),
    ) {
        val key = repository to taskId
        trees[key] = tree.toMutableMap()
        heads[key] = sha
    }

    /** Moves the head of the branch of the task in the default fixture repository. */
    fun moveHead(taskId: String, sha: String, tree: Map<String, ByteArray> = tree(taskId)) =
        moveHead(DEFAULT_REPOSITORY, taskId, sha, tree)

    companion object {
        val DEFAULT_REPOSITORY: RepositoryRef = RepositoryRef("inscope-xlabs", "gitana")
    }
}

/**
 * The reader of the head of a branch that the in-memory committer holds.
 *
 * @property committer the committer that holds the branch.
 */
class InMemoryTaskHeadReader(private val committer: InMemoryTransferCommitter) : TaskHeadReader {

    override suspend fun head(repository: RepositoryRef, taskId: String): TaskHead =
        TaskHead(sha = committer.head(repository, taskId) ?: EMPTY_HEAD, tree = committer.tree(repository, taskId))

    companion object {

        /** The head of a branch that does not exist yet. */
        const val EMPTY_HEAD: String = "0000000000000000000000000000000000000000"
    }
}
