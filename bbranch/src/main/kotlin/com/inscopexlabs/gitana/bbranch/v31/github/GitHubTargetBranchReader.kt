package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.v31.delivery.TargetBranchHead
import com.inscopexlabs.gitana.bbranch.v31.delivery.TargetBranchReader

/**
 * The reader of the head of the target branch, as the provider holds it.
 *
 * The reader answers with the content and the mode of every regular file of the tree, so
 * that the delivery manager can tell a regular file from anything else and can write the
 * mode of a file it materialises.
 *
 * @property gitHub the provider port.
 * @property repository the repository that the task is worked on.
 * @property treeReader the reader of the tree of a commit.
 */
class GitHubTargetBranchReader(
    private val gitHub: BBranchGitHubPort,
    private val repository: RepositorySource,
    private val treeReader: GitHubTreeReader = GitHubTreeReader(gitHub),
) : TargetBranchReader {

    override suspend fun head(branch: String): TargetBranchHead {
        val repo = repository.require()
        val sha = gitHub.readBranchHead(repo, branch)
            ?: throw IllegalStateException("The branch " + branch + " does not exist.")
        val snapshot = treeReader.read(repo, sha)
        return TargetBranchHead(
            branch = branch,
            sha = sha,
            tree = snapshot.tree,
            modes = snapshot.modes,
        )
    }
}
