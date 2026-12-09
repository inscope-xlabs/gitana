package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferCommitter

/**
 * The committer that writes a transfer onto the branch of the task.
 *
 * The commit is one commit: a blob per file, one tree, one commit and one update of the
 * branch `task/<task-id>`. The commit stands on exactly one parent, the head that the
 * transfer was prepared against, so the branch of the response is never merged into the
 * branch of the task: the branch of the task is the only parent that the commit has.
 *
 * The commit is idempotent. The operation id is the identity of the commit, and a retry
 * of a transfer that was already written answers with the commit that was written before
 * and writes nothing.
 *
 * The head that the transfer was prepared against is read again before the commit is
 * written. A head that moved in between means that the accepted work was prepared against
 * a revision that is no longer the head, so the transfer is refused instead of written on
 * top of work that arrived later.
 *
 * @property gitHub the provider port.
 * @property journal the journal that makes the commit idempotent.
 * @property repository the repository that the task is worked on.
 */
class GitHubTransferCommitter(
    private val gitHub: BBranchGitHubPort,
    private val journal: OperationJournal,
    private val repository: RepositorySource,
) : TransferCommitter {

    private val committer = GitDataCommitter(gitHub, journal)

    override suspend fun commit(
        taskId: String,
        files: Map<String, ByteArray>,
        deletedPaths: List<String>,
        message: String,
        parentSha: String,
        operationId: String,
    ): String {
        val repo = repository.require()
        val branch = V31.taskBranch(taskId)
        journal.detail(operationId)?.let { recorded ->
            val sha = GitDataCommitter.shaOfDetail(recorded)
                ?: throw IllegalStateException(
                    "The operation " + operationId + " was recorded, but the record names no commit.",
                )
            return sha
        }
        val head = gitHub.readBranchHead(repo, branch)
            ?: throw IllegalStateException("The branch of the task " + taskId + " does not exist.")
        if (head != parentSha) {
            throw IllegalStateException(
                "The branch of the task " + taskId + " moved from " + parentSha + " to " + head +
                    "; the transfer is not written.",
            )
        }
        val result = committer.commit(
            repository = repo,
            branch = branch,
            files = files,
            message = message,
            parentSha = parentSha,
            operationId = operationId,
            deletedPaths = deletedPaths,
        )
        return result.sha
    }
}
