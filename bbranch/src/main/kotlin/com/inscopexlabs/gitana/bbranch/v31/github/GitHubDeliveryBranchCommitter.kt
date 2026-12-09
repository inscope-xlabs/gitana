package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.delivery.GitRefValidator

/**
 * The committer that materialises the branch `delivery/<task-id>`.
 *
 * The branch is written from an explicit commit SHA and never from a pseudo-ref such as
 * `main@<sha>`: a base that is not a commit SHA is refused before anything is written.
 * The tree of the delivery is built on the tree of that commit, so the delivery carries
 * the accepted work and nothing else.
 *
 * The branch is created when it does not exist and moved when it points at the base. A
 * branch that points at another commit is never moved: a reference is never force
 * updated, so a delivery onto another base needs the operator authorised rebuild of
 * section 7.2 of the addendum, which retires the old branch first.
 *
 * The commit is idempotent: the operation id is the identity of the commit, and a retry
 * answers with the commit that was written before and writes nothing.
 *
 * @property gitHub the provider port.
 * @property journal the journal that makes the commit idempotent.
 * @property repository the repository that the task is worked on.
 */
class GitHubDeliveryBranchCommitter(
    private val gitHub: BBranchGitHubPort,
    private val journal: OperationJournal,
    private val repository: RepositorySource,
) : DeliveryBranchCommitter {

    private val committer = GitDataCommitter(gitHub, journal)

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
        val repo = repository.require()
        if (!GitRefValidator.isExplicitCommitSha(baseSha)) {
            throw IllegalArgumentException(
                "The delivery branch " + branch + " is not written from \"" + baseSha +
                    "\"; it needs an explicit commit SHA and never a pseudo-ref.",
            )
        }
        journal.detail(operationId)?.let { recorded ->
            val sha = GitDataCommitter.shaOfDetail(recorded)
                ?: throw IllegalStateException(
                    "The operation " + operationId + " was recorded, but the record names no commit.",
                )
            return sha
        }
        val head = gitHub.readBranchHead(repo, branch)
        if (head != null && head != baseSha) {
            throw IllegalStateException(
                "The delivery branch " + branch + " already points at " + head +
                    "; it is not moved to another base without an operator authorised rebuild.",
            )
        }
        // The tree of the provider is the authority. The tree that the delivery manager
        // hands over is the tree as the manager saw it, and it is not the base of the
        // commit.
        val result = committer.commit(
            repository = repo,
            branch = branch,
            files = files,
            message = message,
            parentSha = baseSha,
            operationId = operationId,
            deletedPaths = deletedPaths,
            createBranchIfMissing = true,
        )
        return result.sha
    }
}
