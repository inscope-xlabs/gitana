// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/ports/RepositoryInfoPort.kt
package com.inscopexlabs.gitana.gitbridge.core.ports

/** The facts about a repository that a Session Plan depends on. */
data class RepositoryInfo(
    /** The current canonical `owner/name`, as the host reports it. */
    val fullName: String,
    /** True only when the repository is private. Any other visibility is false. */
    val isPrivate: Boolean,
    val defaultBranch: String,
)

/** Result of [RepositoryInfoPort.read]. */
sealed class RepositoryInfoResult {
    data class Found(val info: RepositoryInfo) : RepositoryInfoResult()

    /** Nothing is known about the repository. [reason] is sanitized. */
    data class Failed(val reason: String, val retryable: Boolean) : RepositoryInfoResult()
}

/**
 * A fixed internal read of one repository's visibility and default branch. It is not an
 * agent operation and is not reachable from any transport (plan tasks S2, S3).
 */
interface RepositoryInfoPort {
    /** Reads [repository], given as a lowercase `owner/name`. Cancellation propagates. */
    suspend fun read(repository: String): RepositoryInfoResult
}
