package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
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
 * @property treeReader the reader of the tree of a commit.
 */
class GitHubTargetBranchReader(
    private val gitHub: BBranchGitHubPort,
    private val treeReader: GitHubTreeReader = GitHubTreeReader(gitHub),
) : TargetBranchReader {

    override suspend fun head(repository: RepositoryRef, branch: String): TargetBranchHead {
        val sha = gitHub.readBranchHead(repository, branch)
            ?: throw IllegalStateException("The branch " + branch + " does not exist.")
        val snapshot = treeReader.read(repository, sha)
        return TargetBranchHead(
            branch = branch,
            sha = sha,
            tree = snapshot.tree,
            modes = snapshot.modes,
        )
    }
}
