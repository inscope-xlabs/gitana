package com.inscopexlabs.gitana.gitbridge.approval

/**
 * Routes validated notification and UI approval actions to the shared [ApprovalCoordinator].
 *
 * Notification actions MUST carry a non-blank `approvalToken` matching the currently active
 * pending request so stale or replayed intents can never authorize a subsequent or expired
 * request.
 *
 * Standard 2 – Stage 4: The receiver holds no scope and launches nothing; every decision is
 *                       taken in the caller's thread and a late action is rejected rather
 *                       than queued.
 * Standard 2 – Stage 5: The coordinator is constructor-injected and the decisions are
 *                       returned as booleans, so every path is asserted in tests with a fake
 *                       coordinator and no Android runtime
 *                       ([ApprovalCoordinatorB6Test]).
 */
class ApprovalNotificationReceiver(
    private val coordinator: ApprovalCoordinator,
) {
    /** Handles the user's Approve action for [requestId] (UI/in-process path). */
    fun onApprove(requestId: String): Boolean = coordinator.approve(requestId)

    /** Handles a token-verified Approve action from an Android notification PendingIntent. */
    fun onApprove(requestId: String, approvalToken: String?): Boolean {
        if (requestId.isBlank() || approvalToken.isNullOrBlank()) return false
        return coordinator.approve(requestId, approvalToken)
    }

    /** Handles the user's Decline action for [requestId] (UI/in-process path). */
    fun onDeny(requestId: String): Boolean = coordinator.deny(requestId)

    /** Handles a token-verified Decline action from an Android notification PendingIntent. */
    fun onDeny(requestId: String, approvalToken: String?): Boolean {
        if (requestId.isBlank() || approvalToken.isNullOrBlank()) return false
        return coordinator.deny(requestId, approvalToken)
    }

    /**
     * Validates an Android notification intent action, request ID, and approval token before
     * forwarding to [coordinator]. Unknown actions or missing/stale tokens return `false`.
     */
    fun onNotificationIntentAction(
        action: String?,
        requestId: String?,
        approvalToken: String?,
    ): Boolean {
        if (requestId.isNullOrBlank() || approvalToken.isNullOrBlank()) return false
        return when (action) {
            ACTION_APPROVE -> coordinator.approve(requestId, approvalToken)
            ACTION_DECLINE -> coordinator.deny(requestId, approvalToken)
            else -> false
        }
    }

    companion object {
        const val ACTION_APPROVE = "com.inscopexlabs.gitana.gitbridge.action.APPROVE_REQUEST"
        const val ACTION_DECLINE = "com.inscopexlabs.gitana.gitbridge.action.DECLINE_REQUEST"
        const val EXTRA_REQUEST_ID = "extra_request_id"
        const val EXTRA_APPROVAL_TOKEN = "extra_approval_token"
    }
}
