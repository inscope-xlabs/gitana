package com.inscopexlabs.gitana.gitbridge.ui.approvals

import com.inscopexlabs.gitana.gitbridge.approval.ApprovalDecider
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalSummary
import com.inscopexlabs.gitana.gitbridge.approval.NotificationDeliveryState
import com.inscopexlabs.gitana.gitbridge.approval.PendingApprovalSnapshot
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standard 2 – Stage 5: The approvals ViewModel is driven by a fake decider,
 *                       so its state transitions are asserted without an Android
 *                       runtime, a coordinator or a notification channel.
 */
class ApprovalsViewModelTest {

    /** A decider the test moves by hand. */
    private class FakeDecider : ApprovalDecider {

        private val state = MutableStateFlow<List<PendingApprovalSnapshot>>(emptyList())
        override val pendingApprovals: StateFlow<List<PendingApprovalSnapshot>> = state

        val decided = mutableListOf<Pair<String, Boolean>>()

        fun publish(requestId: String) {
            state.value = state.value + PendingApprovalSnapshot(
                summary = ApprovalSummary(
                    requestId = requestId,
                    approvalToken = "token-$requestId",
                    operation = ToolOperation.WRITE_FILE,
                    repo = "acme/widgets",
                    targetBranch = "feature/test",
                    targetPath = "docs/hello.md",
                    reason = "Confirmation required",
                    principalId = "local-agent",
                    transport = TransportKind.LOCALHOST,
                    acceptedAtMillis = 1_000L,
                    deadlineMillis = 60_000L,
                    expiresAtMillis = 120_000L,
                ),
                notificationState = NotificationDeliveryState.POSTED,
            )
        }

        fun clear() {
            state.value = emptyList()
        }

        override fun approve(requestId: String): Boolean {
            decided += requestId to true
            return true
        }

        override fun decline(requestId: String): Boolean {
            decided += requestId to false
            return false
        }
    }

    @Test
    fun `the ViewModel exposes the pending requests the decider publishes`() {
        val decider = FakeDecider()
        val viewModel = ApprovalsViewModel(decider)

        assertTrue(viewModel.pendingApprovals.value.isEmpty())

        decider.publish("req-1")

        assertEquals(1, viewModel.pendingApprovals.value.size)
        assertEquals("req-1", viewModel.pendingApprovals.value.single().summary.requestId)
    }

    @Test
    fun `the ViewModel follows the decider when the pending set changes`() {
        val decider = FakeDecider()
        val viewModel = ApprovalsViewModel(decider)

        decider.publish("req-1")
        decider.publish("req-2")
        assertEquals(2, viewModel.pendingApprovals.value.size)

        decider.clear()
        assertTrue(viewModel.pendingApprovals.value.isEmpty())
    }

    @Test
    fun `approving and declining are dispatched to the decider`() {
        val decider = FakeDecider()
        val viewModel = ApprovalsViewModel(decider)

        assertTrue(viewModel.approve("req-1"))
        assertFalse(viewModel.decline("req-2"))

        assertEquals(listOf("req-1" to true, "req-2" to false), decider.decided)
    }
}
