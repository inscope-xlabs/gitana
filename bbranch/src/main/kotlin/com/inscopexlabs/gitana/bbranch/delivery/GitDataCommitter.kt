package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.TreeEntry
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationOutcomeState
import com.inscopexlabs.gitana.bbranch.provision.OperationType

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
     * @param deletedPaths the paths that the commit removes from the base tree.
     * @param createBranchIfMissing true when the branch has to be created from the parent
     *   before the commit is written onto it.
     */
    suspend fun commit(
        repository: RepositoryRef,
        branch: String,
        files: Map<String, ByteArray>,
        message: String,
        parentSha: String,
        operationId: String,
        deletedPaths: List<String> = emptyList(),
        createBranchIfMissing: Boolean = false,
    ): CommitResult {
        if (journal.isDone(operationId)) {
            return CommitResult(
                sha = shaOfDetail(journal.detail(operationId)) ?: "",
                noop = true,
                paths = files.keys.toList(),
            )
        }
        adoptInterruptedCommit(repository, branch, files, parentSha, operationId, deletedPaths)?.let { return it }
        if (createBranchIfMissing) {
            val existingHead = gitHub.readBranchHead(repository, branch)
            if (existingHead != null && existingHead != parentSha) {
                throw IllegalStateException(
                    "The branch " + branch + " in " + repository.fullName +
                        " already points at " + existingHead + " instead of the expected base " +
                        parentSha + ".",
                )
            }
        }
        val entries = files.map { (path, content) ->
            TreeEntry(
                path = path,
                mode = "100644",
                type = "blob",
                sha = gitHub.createBlob(repository, content),
            )
        } + deletedPaths.map { path ->
            // An entry without an identifier removes the path from the base tree.
            TreeEntry(path = path, mode = "100644", type = "blob", sha = null)
        }
        val baseTree = gitHub.readCommitTree(repository, parentSha)
        val tree = gitHub.createTree(repository, baseTree, entries)
        val commit = gitHub.createCommit(repository, message, tree, listOf(parentSha))
        if (createBranchIfMissing) {
            val headBeforeCreate = gitHub.readBranchHead(repository, branch)
            if (headBeforeCreate == null) {
                journal.recordIntent(
                    OperationIntent(
                        operationId = operationId,
                        taskId = taskIdFromBranch(branch, operationId),
                        operationType = OperationType.CREATE_BRANCH,
                        repository = repository.fullName,
                        branch = branch,
                        baseSha = parentSha,
                        recordedAtMillis = System.currentTimeMillis(),
                    ),
                )
                gitHub.createBranch(repository, branch, parentSha)
            } else if (headBeforeCreate != parentSha) {
                throw IllegalStateException(
                    "The branch " + branch + " in " + repository.fullName +
                        " already points at " + headBeforeCreate + " instead of the expected base " +
                        parentSha + ".",
                )
            }
        }
        // PR-6: the branch update is announced even when the branch already existed.
        if (journal.intent(operationId) == null) {
            journal.recordIntent(
                OperationIntent(
                    operationId = operationId,
                    taskId = taskIdFromBranch(branch, operationId),
                    operationType = OperationType.COMMIT,
                    repository = repository.fullName,
                    branch = branch,
                    baseSha = parentSha,
                    recordedAtMillis = System.currentTimeMillis(),
                ),
            )
        }
        gitHub.updateRef(repository, branch, commit)
        files.forEach { (path, content) ->
            val stored = gitHub.downloadFile(repository, branch, path)
            if (!stored.contentEquals(content)) {
                throw IllegalStateException("The file " + path + " does not carry what was committed.")
            }
        }
        journal.record(operationId, DETAIL_PREFIX + commit)
        return CommitResult(sha = commit, noop = false, paths = files.keys.toList())
    }

    /**
     * Recognises a commit that reached the branch before its outcome was recorded (PIR-014).
     *
     * It applies only to an unfinished operation, and only when the branch head is a single
     * commit on [parentSha] that changes nothing outside the delivery and holds its content.
     */
    private suspend fun adoptInterruptedCommit(
        repository: RepositoryRef,
        branch: String,
        files: Map<String, ByteArray>,
        parentSha: String,
        operationId: String,
        deletedPaths: List<String>,
    ): CommitResult? {
        val state = journal.state(operationId)
        if (state != OperationOutcomeState.STARTED && state != OperationOutcomeState.OUTCOME_UNKNOWN) {
            return null
        }
        val head = gitHub.readBranchHead(repository, branch) ?: return null
        if (head == parentSha) return null
        if (gitHub.readCommitInfo(repository, head).parents != listOf(parentSha)) return null
        val changed = gitHub.compareChanges(repository, parentSha, head).map { it.path }
        if (changed.isEmpty() || !(files.keys + deletedPaths).containsAll(changed)) return null
        val holdsFiles = files.all { (path, content) ->
            gitHub.readFileAtCommit(repository, head, path)?.contentEquals(content) == true
        }
        val holdsDeletions = deletedPaths.all { gitHub.readFileAtCommit(repository, head, it) == null }
        if (!holdsFiles || !holdsDeletions) return null
        journal.record(operationId, DETAIL_PREFIX + head)
        return CommitResult(sha = head, noop = true, paths = files.keys.toList())
    }

    private fun taskIdFromBranch(branch: String, fallback: String): String =
        branch.substringAfterLast('/').ifBlank { branch.ifBlank { fallback } }

    companion object {

        /** The prefix of the detail that the journal records for a commit. */
        const val DETAIL_PREFIX: String = "the delivery was committed as "

        /**
         * The commit that a recorded detail names, or null when it names none.
         *
         * The detail is the only place where the commit of a finished operation is kept,
         * so a retry of the operation answers with the commit that was written before
         * instead of writing a second one.
         */
        fun shaOfDetail(detail: String?): String? {
            val trimmed = detail?.trim() ?: return null
            if (!trimmed.startsWith(DETAIL_PREFIX)) {
                return null
            }
            val sha = trimmed.removePrefix(DETAIL_PREFIX).trim()
            return if (sha.isNotEmpty() && sha.none { character -> character.isWhitespace() }) sha else null
        }
    }
}
