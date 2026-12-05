// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/GrantRules.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPaths
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectionDecision
import java.util.Locale

/**
 * Standard 1 – Stage 1: the scope rules of a [SessionGrant] (v2 §8.5, plan task S5).
 * Standard 1 – Stage 2: a pure function of the grant, the request and the protected paths.
 * Standard 1 – Stage 3: anything not expressly granted is a violation, including a missing
 *                       path and an operation that does not match its arguments.
 * Standard 2 – Stage 4: a pure function. It starts nothing, holds nothing and does no I/O, so
 *                       it is safe on any thread.
 * Standard 2 – Stage 5: every rule has its own test on both channels
 *                       (SessionGrantRulesS5Test).
 */
internal object GrantRules {

    /**
     * Returns why [request] falls outside [grant], or null if it is inside.
     *
     * @param canonicalPath the RTB-49 form of the request's path, for file operations.
     */
    fun violation(
        grant: SessionGrant,
        request: RequestEnvelope,
        canonicalPath: String?,
        protectedPaths: ProtectedPaths,
    ): String? {
        val args = request.arguments
        val operation = when (args) {
            is ListBranchesArgs -> ToolOperation.LIST_BRANCHES
            is CreateBranchArgs -> ToolOperation.CREATE_BRANCH
            is ReadFileArgs -> ToolOperation.READ_FILE
            is WriteFileArgs -> ToolOperation.WRITE_FILE
            is DeleteFileArgs -> ToolOperation.DELETE_FILE
            is CreatePullRequestArgs -> ToolOperation.CREATE_PULL_REQUEST
        }
        val transport = when (grant.channel) {
            PlanChannel.LOCAL -> TransportKind.LOCALHOST
            PlanChannel.RELAY -> TransportKind.RELAY
        }
        return when {
            request.operation != operation -> "The operation does not match its arguments."
            request.principal.transport != transport -> "The session was not issued for this path."
            args.repo.lowercase(Locale.ROOT) != grant.repository.lowercase(Locale.ROOT) ->
                "The repository is outside the session."
            operation == ToolOperation.CREATE_BRANCH || operation == ToolOperation.DELETE_FILE ->
                "An agent may not use ${operation.wireName}."
            operation !in grant.operations -> "${operation.wireName} is not part of the session."
            else -> when (args) {
                is ReadFileArgs -> read(grant, args, canonicalPath, protectedPaths)
                is WriteFileArgs -> write(grant, args, canonicalPath, protectedPaths)
                is CreatePullRequestArgs -> pullRequest(grant, args)
                // The result is reduced to the task branch.
                is ListBranchesArgs -> null
                is CreateBranchArgs, is DeleteFileArgs -> "The operation is not allowed."
            }
        }
    }

    private fun read(
        grant: SessionGrant,
        args: ReadFileArgs,
        path: String?,
        protectedPaths: ProtectedPaths,
    ): String? = when {
        args.ref != grant.taskBranch -> "Only the task branch may be read."
        path.isNullOrEmpty() -> "The path is missing."
        grant.readablePaths.none { covers(it, path) } -> "The path is not listed as readable."
        protectedPaths.evaluate(path) is ProtectionDecision.Protected -> "The path is protected."
        else -> null
    }

    private fun write(
        grant: SessionGrant,
        args: WriteFileArgs,
        path: String?,
        protectedPaths: ProtectedPaths,
    ): String? = when {
        args.branch != grant.taskBranch -> "Only the task branch may be written."
        path.isNullOrEmpty() -> "The path is missing."
        !path.startsWith("${grant.taskDirectory}/") -> "The path is outside the task directory."
        path == "${grant.taskDirectory}/${TaskFile.NAME}" -> "${TaskFile.NAME} is read-only."
        protectedPaths.evaluate(path) is ProtectionDecision.Protected -> "The path is protected."
        else -> null
    }

    private fun pullRequest(grant: SessionGrant, args: CreatePullRequestArgs): String? = when {
        args.head != grant.taskBranch -> "A pull request must come from the task branch."
        args.base != grant.baseBranch -> "A pull request must target the plan's base branch."
        else -> null
    }

    /** True when [path] is [entry] or beneath it, matched on segment boundaries. */
    private fun covers(entry: String, path: String): Boolean =
        entry.isNotEmpty() && (path == entry || path.startsWith("$entry/"))
}
