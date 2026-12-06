package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.TreeEntry
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal

/**
 * The result of the commit of a delivery.
 *
 * @property sha the identifier of the commit.
 * @property noop true when the delivery was already committed and nothing was written.
 * @property paths the paths that were committed.
 */
data class CommitResult(
    val sha: String,
    val noop: Boolean,
    val paths: List<String>,
)

/**
 * The atomic commit of a delivery.
 *
 * The commit writes every file of the delivery in **one** commit: a blob per file, one
 * tree, one commit and one update of the branch. Nothing is written half way, so the
 * branch never carries a part of a delivery (addendum, stage 5, stages 7 and 8).
 *
 * The commit is idempotent: the operation id carries the digest of the delivery, and a
 * retry of a delivery that was already committed does nothing and reports that it was
 * already there.
 *
 * Every file is read back after the commit, so that the commit is not only made but
 * proven.
 */
class GitDataCommitter(
    private val gitHub: BBranchGitHubPort,
    private val journal: OperationJournal,
) {

    /**
     * Commits the files of a delivery onto the branch.
     *
     * @param repository the repository in the owner/name form.
     * @param branch the branch of the task.
     * @param files the files of the delivery, by their path.
     * @param message the message of the commit, with the trailers of the attestation.
     * @param parentSha the commit that the branch points at.
     * @param operationId the identity of this commit, with the digest of the delivery.
     */
    suspend fun commit(
        repository: RepositoryRef,
        branch: String,
        files: Map<String, ByteArray>,
        message: String,
        parentSha: String,
        operationId: String,
    ): CommitResult {
        if (journal.isDone(operationId)) {
            return CommitResult(sha = "", noop = true, paths = files.keys.toList())
        }
        val entries = files.map { (path, content) ->
            TreeEntry(
                path = path,
                mode = "100644",
                type = "blob",
                sha = gitHub.createBlob(repository, content),
            )
        }
        val baseTree = gitHub.readCommitTree(repository, parentSha)
        val tree = gitHub.createTree(repository, baseTree, entries)
        val commit = gitHub.createCommit(repository, message, tree, listOf(parentSha))
        gitHub.updateRef(repository, branch, commit)
        files.forEach { (path, content) ->
            val stored = gitHub.downloadFile(repository, branch, path)
            if (!stored.contentEquals(content)) {
                throw IllegalStateException("The file " + path + " does not carry what was committed.")
            }
        }
        journal.record(operationId, "the delivery was committed as " + commit)
        return CommitResult(sha = commit, noop = false, paths = files.keys.toList())
    }
}
