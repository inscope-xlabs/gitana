package com.inscopexlabs.gitana.gitbridge.approval

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalCoordinatorB6Test {

    private fun writeRequest(
        id: String = "req-b6-1",
        transport: TransportKind = TransportKind.LOCALHOST,
        expiresAtMillis: Long = 10_000_000L,
    ) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = 0L,
        expiresAtMillis = expiresAtMillis,
        principal = Principal("client-1", transport),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs(
            repo = "acme/widgets",
            path = "docs/hello.md",
            content = "aGVsbG8=",
            branch = "feature/test",
            message = "Update docs",
        ),
    )

    @Test
    fun `requestApproval wait is bounded by deadline and does not hang indefinitely`() = runTest {
        val coordinator = ApprovalCoordinator()
        val deferred = async {
            coordinator.requestApproval(
                writeRequest(transport = TransportKind.RELAY, expiresAtMillis = 300_000L),
                "Write requires confirmation",
            )
        }
        runCurrent()
        assertTrue(coordinator.isPending("req-b6-1"))

        // Advance well past 300s relay and 600s local windows: must complete with TIMED_OUT/EXPIRED, not hang.
        advanceTimeBy(700_000L)
        runCurrent()

        val result = withTimeoutOrNull(100L) { deferred.await() }
        assertNotNull("Expected bounded approval wait to terminate", result)
        assertTrue(result == ApprovalResult.TIMED_OUT || result == ApprovalResult.EXPIRED)
        assertFalse(coordinator.isPending("req-b6-1"))
    }

    @Test
    fun `duplicate pending requestId does not overwrite live waiter`() = runTest {
        val coordinator = ApprovalCoordinator()
        val first = async {
            coordinator.requestApproval(writeRequest(id = "dup-1"), "First request")
        }
        runCurrent()
        assertTrue(coordinator.isPending("dup-1"))

        val second = async {
            coordinator.requestApproval(writeRequest(id = "dup-1"), "Duplicate request")
        }
        runCurrent()

        // Second registration must fail/reject without replacing or cancelling the first live waiter.
        val secondResult = withTimeoutOrNull(100L) { second.await() }
        assertNotNull("Duplicate registration must return immediately without replacing live waiter", secondResult)
        assertFalse("Duplicate registration must not approve", secondResult == ApprovalResult.APPROVED)

        // Approving the live request ID must still complete the FIRST waiter cleanly.
        assertTrue(coordinator.approve("dup-1"))
        assertEquals(ApprovalResult.APPROVED, first.await())
    }
}
