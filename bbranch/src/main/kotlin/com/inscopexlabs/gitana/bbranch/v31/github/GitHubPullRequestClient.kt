package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubPullRequestRequest
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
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
 */
class GitHubPullRequestClient(
    private val gitHub: BBranchGitHubPort,
) : PullRequestClient {

    override suspend fun createPullRequest(
        repository: RepositoryRef,
        spec: PullRequestSpec,
    ): OpenedPullRequest {
        val opened = gitHub.createPullRequest(
            repository = repository,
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

    /**
     * Searches open and closed pull requests matching [headBranch] -> [baseBranch] in
     * [repository] whose head commit equals [expectedHeadSha] (DEL-2, spec §8.3).
     * Returns null when absent or throws [IllegalStateException] when ambiguous/mismatched.
     */
    suspend fun findPullRequest(
        repository: RepositoryRef,
        headBranch: String,
        baseBranch: String,
        expectedHeadSha: String,
        expectedBaseSha: String? = null,
    ): OpenedPullRequest? {
        val matches = gitHub.listPullRequests(
            repository = repository,
            head = headBranch,
            base = baseBranch,
            state = "all",
        ).filter { pr ->
            (pr.headRef.isBlank() || pr.headRef == headBranch) &&
                (pr.baseRef.isBlank() || pr.baseRef == baseBranch)
        }
        if (matches.isEmpty()) return null
        if (matches.size > 1) {
            throw IllegalStateException(
                "Multiple pull requests match $headBranch -> $baseBranch in ${repository.fullName}: " +
                    matches.joinToString(",") { "#${it.number}" },
            )
        }
        val pr = matches.single()
        if (pr.headSha != expectedHeadSha || (expectedBaseSha != null && pr.baseSha != expectedBaseSha)) {
            throw IllegalStateException(
                "Pull request #${pr.number} SHA mismatch: expected head=$expectedHeadSha" +
                    (expectedBaseSha?.let { " base=$it" } ?: "") +
                    ", observed head=${pr.headSha} base=${pr.baseSha}.",
            )
        }
        return OpenedPullRequest(
            number = pr.number,
            url = pr.url,
            headBranch = headBranch,
            baseBranch = baseBranch,
            baseSha = pr.baseSha,
            headCommitSha = pr.headSha,
        )
    }
}
