package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubPullRequestRequest
import com.inscopexlabs.gitana.bbranch.v31.delivery.OpenedPullRequest
import com.inscopexlabs.gitana.bbranch.v31.delivery.PullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.delivery.PullRequestSpec

/**
 * The client that opens the final pull request.
 *
 * The pull request is opened from the branch `delivery/<task-id>` onto the target
 * branch, with the title and the body that the delivery manager composed. The client
 * writes nothing else: the gate of the delivery decided before this call that the tree
 * of the delivery carries only accepted work.
 *
 * @property gitHub the provider port.
 * @property repository the repository that the task is worked on.
 */
class GitHubPullRequestClient(
    private val gitHub: BBranchGitHubPort,
    private val repository: RepositorySource,
) : PullRequestClient {

    override suspend fun createPullRequest(spec: PullRequestSpec): OpenedPullRequest {
        val repo = repository.require()
        val opened = gitHub.createPullRequest(
            repository = repo,
            request = GitHubPullRequestRequest(
                title = spec.title,
                body = spec.body,
                head = spec.headBranch,
                base = spec.baseBranch,
            ),
        )
        return OpenedPullRequest(
            number = opened.number,
            url = opened.url,
            headBranch = spec.headBranch,
            baseBranch = spec.baseBranch,
            baseSha = opened.baseSha.ifBlank { spec.baseSha },
            headCommitSha = opened.headSha.ifBlank { spec.headCommitSha },
        )
    }
}
