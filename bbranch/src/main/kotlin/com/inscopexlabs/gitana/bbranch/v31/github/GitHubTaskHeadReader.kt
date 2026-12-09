package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.transfer.TaskHead
import com.inscopexlabs.gitana.bbranch.v31.transfer.TaskHeadReader

/**
 * The reader of the head of a task branch, as the provider holds it.
 *
 * The reader reads the branch `task/<task-id>` and then the tree of the commit that the
 * branch points at, through the Git Data API. The tree is read with the limits of
 * [GitHubTreeReader]: a symlink, a submodule and a tree that is too large are refused
 * instead of being answered in part.
 *
 * The reader is a suspending boundary. The provider is reached over the network, so the
 * reading happens on the dispatcher of the provider client and never on the thread of the
 * caller.
 *
 * @property gitHub the provider port.
 * @property repository the repository that the task is worked on.
 * @property treeReader the reader of the tree of a commit.
 */
class GitHubTaskHeadReader(
    private val gitHub: BBranchGitHubPort,
    private val repository: RepositorySource,
    private val treeReader: GitHubTreeReader = GitHubTreeReader(gitHub),
) : TaskHeadReader {

    override suspend fun head(taskId: String): TaskHead {
        val repo = repository.require()
        val branch = V31.taskBranch(taskId)
        val sha = gitHub.readBranchHead(repo, branch)
            ?: throw IllegalStateException("The branch of the task " + taskId + " does not exist.")
        val snapshot = treeReader.read(repo, sha)
        return TaskHead(sha = sha, tree = snapshot.tree)
    }
}
