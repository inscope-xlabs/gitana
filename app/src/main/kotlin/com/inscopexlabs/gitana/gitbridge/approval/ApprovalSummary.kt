package com.inscopexlabs.gitana.gitbridge.approval

import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import kotlinx.coroutines.flow.StateFlow

/**
 * Credential-free, content-free metadata shown to the operator via notifications
 * and the Approvals UI (`RTB-07`, §9.1). Never contains tokens, file content, or diffs.
 *
 * Standard 2 – Stage 4: The summary is an immutable value with no scope and no
 *                       work of its own, so it can be carried across a process
 *                       boundary without holding anything alive.
 * Standard 2 – Stage 5: The summary is built from the request and the approval
 *                       decision only, so it can be asserted in a test without an
 *                       Android runtime and without a notification channel.
 */
data class ApprovalSummary(
    val requestId: String,
    val approvalToken: String,
    val operation: ToolOperation,
    val repo: String,
    val targetBranch: String?,
    val targetPath: String?,
    val reason: String,
    val principalId: String,
    val transport: TransportKind,
    val acceptedAtMillis: Long,
    val deadlineMillis: Long,
    val expiresAtMillis: Long,
) {
    companion object {
        fun from(
            request: RequestEnvelope,
            reason: String,
            approvalToken: String,
            acceptedAtMillis: Long,
            deadlineMillis: Long,
        ): ApprovalSummary {
            val (branch, path) = when (val args = request.arguments) {
                is ReadFileArgs -> args.ref to args.path
                is WriteFileArgs -> args.branch to args.path
                is DeleteFileArgs -> args.branch to args.path
                is CreateBranchArgs -> args.newBranch to null
                is CreatePullRequestArgs -> "${args.head} -> ${args.base}" to null
                is ListBranchesArgs -> null to null
            }
            return ApprovalSummary(
                requestId = request.requestId,
                approvalToken = approvalToken,
                operation = request.operation,
                repo = request.arguments.repo,
                targetBranch = branch,
                targetPath = path,
                reason = reason.ifBlank { "Requires operator approval" },
                principalId = request.principal.id,
                transport = request.principal.transport,
                acceptedAtMillis = acceptedAtMillis,
                deadlineMillis = deadlineMillis,
                expiresAtMillis = request.expiresAtMillis,
            )
        }
    }
}

enum class NotificationDeliveryState {
    PENDING,
    POSTED,
    PERMISSION_UNAVAILABLE,
    FAILED,
}

sealed interface NotificationPostResult {
    data object Posted : NotificationPostResult
    data object PermissionUnavailable : NotificationPostResult
    data class Failed(val reason: String) : NotificationPostResult
}

data class PendingApprovalSnapshot(
    val summary: ApprovalSummary,
    val notificationState: NotificationDeliveryState,
    val notificationNote: String = "",
)

/** Abstraction for delivering and cancelling approval notifications in Android or unit tests. */
interface ApprovalNotifier {
    fun showApprovalNotification(summary: ApprovalSummary): NotificationPostResult
    fun cancelNotification(requestId: String)
}

/**
 * A notifier that delivers nothing.
 *
 * It is a class rather than a shared singleton so that every consumer holds
 * its own instance and no static instance is reachable from the code that
 * depends on it (Standard 2, Stage 5).
 */
class NoOpApprovalNotifier : ApprovalNotifier {
    override fun showApprovalNotification(summary: ApprovalSummary): NotificationPostResult =
        NotificationPostResult.Posted

    override fun cancelNotification(requestId: String) = Unit
}

/**
 * The operator decisions the approvals UI can take on a pending request.
 *
 * [ApprovalCoordinator] implements this, and so can a fake in a test: the
 * approvals ViewModel depends on this interface alone, so it can be driven
 * without a coordinator, a notification channel or an Android runtime
 * (Standard 2, Stage 5).
 */
interface ApprovalDecider {

    /** The requests that are waiting for an operator decision. */
    val pendingApprovals: StateFlow<List<PendingApprovalSnapshot>>

    /** Approves the pending request with [requestId]; false when it is not pending. */
    fun approve(requestId: String): Boolean

    /** Declines the pending request with [requestId]; false when it is not pending. */
    fun decline(requestId: String): Boolean
}
