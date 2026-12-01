package com.inscopexlabs.gitana.gitbridge.ui.approvals

import androidx.lifecycle.ViewModel
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalDecider
import com.inscopexlabs.gitana.gitbridge.approval.PendingApprovalSnapshot
import kotlinx.coroutines.flow.StateFlow

/**
 * Backs the operator-facing Approvals UI using the exact same [ApprovalDecider]
 * decision contract as [com.inscopexlabs.gitana.gitbridge.approval.ApprovalNotificationReceiver].
 *
 * Standard 2 – Stage 4: The ViewModel holds no Activity, no View and no coroutine
 *                       scope of its own; the pending state it exposes comes from the
 *                       injected decider, so it survives a configuration change without
 *                       a refetch. It launches no coroutine, so there is no scope to
 *                       leak and no work to cancel.
 * Standard 2 – Stage 5: The decider is constructor-injected through an interface, so
 *                       the ViewModel is driven in tests by a fake and needs no
 *                       Android runtime ([ApprovalsViewModelTest]).
 */
class ApprovalsViewModel(
    private val decider: ApprovalDecider,
) : ViewModel() {

    /** The requests that are waiting for an operator decision. */
    val pendingApprovals: StateFlow<List<PendingApprovalSnapshot>> = decider.pendingApprovals

    /** Approves the pending request with [requestId]. */
    fun approve(requestId: String): Boolean = decider.approve(requestId)

    /** Declines the pending request with [requestId]. */
    fun decline(requestId: String): Boolean = decider.decline(requestId)
}
