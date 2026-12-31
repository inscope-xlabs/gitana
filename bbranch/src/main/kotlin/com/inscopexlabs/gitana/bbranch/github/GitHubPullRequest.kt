package com.inscopexlabs.gitana.bbranch.github

/**
 * What a pull request is opened with.
 *
 * @property title the title of the pull request.
 * @property body the body of the pull request.
 * @property head the branch that carries the work, in the "owner:branch" form when the
 * work comes from another repository.
 * @property base the branch the work is opened against.
 */
data class GitHubPullRequestRequest(
    val title: String,
    val body: String,
    val head: String,
    val base: String,
)

/**
 * The pull request that the provider opened.
 *
 * @property number the number of the pull request.
 * @property url the address of the pull request.
 * @property headSha the commit the head of the pull request points at.
 * @property baseSha the commit the base of the pull request points at.
 * @property state pull request state reported by the provider (e.g. "open" or "closed").
 * @property headRef head branch name without the refs/heads/ prefix.
 * @property baseRef base branch name without the refs/heads/ prefix.
 */
data class GitHubPullRequest(
    val number: Int,
    val url: String,
    val headSha: String,
    val baseSha: String,
    val state: String = "open",
    val headRef: String = "",
    val baseRef: String = "",
    val merged: Boolean = false,
)
