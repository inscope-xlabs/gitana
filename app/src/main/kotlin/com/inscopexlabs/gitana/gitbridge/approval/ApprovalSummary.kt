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

/**
 * Credential-free, content-free metadata shown to the operator via notifications
 * and the Approvals UI (`RTB-07`, §9.1). Never contains tokens, file content, or diffs.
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

object NoOpApprovalNotifier : ApprovalNotifier {
    override fun showApprovalNotification(summary: ApprovalSummary): NotificationPostResult =
        NotificationPostResult.Posted

    override fun cancelNotification(requestId: String) = Unit
}
