// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/ports/GitHubReadBackPort.kt
package com.inscopexlabs.gitana.gitbridge.core.ports

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode

/**
 * Result of a strictly read-only C1 upstream observation for outcome reconciliation (`RTB-07`, `RTB-44`).
 *
 * Implementations MUST never return file contents, commit patches, or raw response bodies.
 */
sealed interface ReadBackObservation<out T> {
    /** Upstream read succeeded with bounded metadata/hash [value]. */
    data class Found<T>(val value: T) : ReadBackObservation<T>

    /** Upstream confirmed the queried target is absent (HTTP 404). */
    data object Missing : ReadBackObservation<Nothing>

    /** Upstream returned incomplete, conflicting, or non-scalar metadata (e.g. a directory instead of a file). */
    data class Ambiguous(val reason: String) : ReadBackObservation<Nothing>

    /** Upstream could not be queried (rate-limited, auth/policy rejection, 5xx, transport failure). */
    data class Unavailable(
        val reason: String,
        val errorCode: ErrorCode,
        val retryable: Boolean,
    ) : ReadBackObservation<Nothing>
}

/** Observed branch reference state (metadata and commit SHA only). */
data class BranchTipState(
    val ref: String,
    val commitSha: String,
)

/** Observed repository file state (Git blob SHA and path metadata only; never file contents). */
data class FileState(
    val path: String,
    val blobSha: String,
    val size: Long? = null,
)

/** Observed pull request metadata (never carries pull request body). */
data class PullRequestState(
    val number: Int,
    val url: String,
    val state: String,
    val headRef: String? = null,
    val headSha: String? = null,
    val baseRef: String? = null,
    val title: String? = null,
)

/**
 * Strictly read-only C1 port for B9 outcome reconciliation (`RTB-43`, `RTB-44`, spec 8.1 & 8.4).
 *
 * Exposes read operations only — no write methods exist on this boundary so blind replay is
 * impossible by construction.
 */
interface GitHubReadBackPort {
    /** Reads `GET /repos/{owner}/{repo}/git/ref/heads/{branch}`. */
    suspend fun readBranchTip(repository: String, branch: String): ReadBackObservation<BranchTipState>

    /** Resolves `GET /repos/{owner}/{repo}/commits/{ref}` to its commit SHA. */
    suspend fun readCommitSha(repository: String, ref: String): ReadBackObservation<String>

    /** Reads `GET /repos/{owner}/{repo}/contents/{path}?ref={ref}` without retaining file content. */
    suspend fun readFileState(repository: String, path: String, ref: String): ReadBackObservation<FileState>

    /** Queries `GET /repos/{owner}/{repo}/pulls?state=open&head=...&base=...` without retaining bodies. */
    suspend fun findOpenPullRequests(
        repository: String,
        head: String,
        base: String,
    ): ReadBackObservation<List<PullRequestState>>

    /** Reads `GET /repos/{owner}/{repo}/pulls/{pull_number}` without retaining body text. */
    suspend fun readPullRequest(
        repository: String,
        pullRequestNumber: Int,
    ): ReadBackObservation<PullRequestState>
}
