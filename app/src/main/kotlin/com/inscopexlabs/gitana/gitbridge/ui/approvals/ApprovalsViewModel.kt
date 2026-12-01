package com.inscopexlabs.gitana.gitbridge.ui.approvals

import androidx.lifecycle.ViewModel
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalCoordinator
import com.inscopexlabs.gitana.gitbridge.approval.PendingApprovalSnapshot
import kotlinx.coroutines.flow.StateFlow

/**
 * Backs the operator-facing Approvals UI using the exact same [ApprovalCoordinator]
 * decision contract as [com.inscopexlabs.gitana.gitbridge.approval.ApprovalNotificationReceiver].
 */
class ApprovalsViewModel(
    private val coordinator: ApprovalCoordinator = ApprovalCoordinator(),
) : ViewModel() {

    val pendingApprovals: StateFlow<List<PendingApprovalSnapshot>> = coordinator.pendingApprovals

    fun approve(requestId: String): Boolean = coordinator.approve(requestId)

    fun decline(requestId: String): Boolean = coordinator.deny(requestId)
}
