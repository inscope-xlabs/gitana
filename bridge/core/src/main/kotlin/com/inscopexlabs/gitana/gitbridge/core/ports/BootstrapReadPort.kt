// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/ports/BootstrapReadPort.kt
package com.inscopexlabs.gitana.gitbridge.core.ports

/** A read that could not be completed. [reason] is sanitized and carries no content. */
data class ReadFailure(val reason: String, val retryable: Boolean)

/** The head of one branch. */
sealed class BranchHeadRead {
    data class Found(val sha: String) : BranchHeadRead()
    object Missing : BranchHeadRead()
    data class Failed(val failure: ReadFailure) : BranchHeadRead()
}

/** One file changed by a commit. [status] is the host's word for the change, such as `added`. */
data class CommitChange(val path: String, val status: String)

/** The shape of one commit. */
sealed class CommitRead {
    data class Found(val parents: List<String>, val changes: List<CommitChange>) : CommitRead()
    data class Failed(val failure: ReadFailure) : CommitRead()
}

/** What is at one path of one commit. */
sealed class PathRead {
    object Missing : PathRead()

    /** A readable text file. */
    class File(val content: String) : PathRead() {
        override fun toString(): String = "File(content=<redacted>)"
    }

    /** A directory, submodule, binary or otherwise unreadable entry. */
    object Other : PathRead()
    data class Failed(val failure: ReadFailure) : PathRead()
}

/**
 * Fixed internal reads that bootstrap uses to decide what exists, before and after each write
 * (plan task S3; RTB-44). They are not agent operations, are reachable from no transport and
 * cannot change anything. Cancellation propagates.
 */
interface BootstrapReadPort {
    suspend fun branchHead(repository: String, branch: String): BranchHeadRead

    suspend fun commit(repository: String, sha: String): CommitRead

    /** Reads [path], a canonical repository path, at the commit [sha]. */
    suspend fun path(repository: String, path: String, sha: String): PathRead
}
