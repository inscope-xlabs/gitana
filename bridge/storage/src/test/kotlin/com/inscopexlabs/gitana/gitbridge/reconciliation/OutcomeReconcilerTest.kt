package com.inscopexlabs.gitana.gitbridge.reconciliation

import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.core.ports.InMemoryRequestStore
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Standard 1 - Stage 3 evidence for the reconciliation read-back.
 *
 * The reconciler reads the persisted request record through the single authoritative core
 * port (`core.ports.RequestStorePort`), so these tests pin the three outcomes and the
 * refusal of a blank identifier.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OutcomeReconcilerTest {

    private class FakeReader(
        private val branchHash: String? = null,
        private val fileHash: String? = null,
        private val pullRequestHash: String? = null,
    ) : GitHubReadBackPort {
        override fun readBranchTipHash(branchName: String): String? = branchHash
        override fun readFileBlobHash(filePath: String, ref: String): String? = fileHash
        override fun readPullRequestState(pullRequestNumber: Int): String? = pullRequestHash
    }

    private suspend fun storeWith(operation: String?): InMemoryRequestStore {
        val store = InMemoryRequestStore()
        store.insert(
            RequestRecord(
                requestId = "req-1",
                fingerprint = "fp-1",
                state = RequestState.OUTCOME_UNKNOWN,
                operation = operation,
                repo = "example-org/sandbox",
                targetPath = "tasks/task-1/hello.md",
                branch = "agent/task-1",
                createdAtMillis = 1_000L,
            ),
        )
        return store
    }

    @Test
    fun `matching hash reconciles to succeeded`() = runTest(UnconfinedTestDispatcher()) {
        val reconciler = OutcomeReconciler(
            requestStore = storeWith("write_file"),
            reader = FakeReader(fileHash = "abc123"),
        )

        val outcome = reconciler.reconcile(
            requestId = "req-1",
            target = ReconciliationTarget.File(path = "tasks/task-1/hello.md", ref = "agent/task-1"),
            expectedHash = "abc123",
        )

        assertTrue(outcome is ReconciliationOutcome.Succeeded)
        assertEquals("abc123", (outcome as ReconciliationOutcome.Succeeded).actualHash)
    }

    @Test
    fun `mismatched hash reconciles to manual review instead of a decided failure`() = runTest(UnconfinedTestDispatcher()) {
        val reconciler = OutcomeReconciler(
            requestStore = storeWith("write_file"),
            reader = FakeReader(fileHash = "different"),
        )

        val outcome = reconciler.reconcile(
            requestId = "req-1",
            target = ReconciliationTarget.File(path = "tasks/task-1/hello.md", ref = "agent/task-1"),
            expectedHash = "abc123",
        )

        // A differing hash is not proof that the mutation failed: the file may have been changed
        // after the write. The request therefore stays in manual review and is never replayed
        // blindly (B9, RTB-44), which is what the core reconciler and the room-backed test say.
        assertTrue(outcome is ReconciliationOutcome.ManualReview)
        assertTrue((outcome as ReconciliationOutcome.ManualReview).reason.contains("Hash mismatch"))
    }

    @Test
    fun `missing target reconciles to failed and names the recorded operation`() = runTest(UnconfinedTestDispatcher()) {
        val reconciler = OutcomeReconciler(
            requestStore = storeWith("write_file"),
            reader = FakeReader(branchHash = null),
        )

        val outcome = reconciler.reconcile(
            requestId = "req-1",
            target = ReconciliationTarget.Branch(name = "agent/task-1"),
            expectedHash = "abc123",
        )

        assertTrue(outcome is ReconciliationOutcome.Failed)
        val failed = outcome as ReconciliationOutcome.Failed
        assertTrue(failed.reason.contains("write_file"))
        assertTrue(failed.reason.contains("agent/task-1"))
    }

    @Test
    fun `record without a recorded operation still reconciles to failed`() = runTest(UnconfinedTestDispatcher()) {
        val reconciler = OutcomeReconciler(
            requestStore = storeWith(null),
            reader = FakeReader(pullRequestHash = null),
        )

        val outcome = reconciler.reconcile(
            requestId = "req-1",
            target = ReconciliationTarget.PullRequest(number = 7),
            expectedHash = "abc123",
        )

        assertTrue(outcome is ReconciliationOutcome.Failed)
        assertTrue((outcome as ReconciliationOutcome.Failed).reason.contains("unknown"))
    }

    @Test
    fun `unknown request reconciles to manual review`() = runTest(UnconfinedTestDispatcher()) {
        val reconciler = OutcomeReconciler(
            requestStore = InMemoryRequestStore(),
            reader = FakeReader(fileHash = "abc123"),
        )

        val outcome = reconciler.reconcile(
            requestId = "req-unknown",
            target = ReconciliationTarget.File(path = "tasks/task-1/hello.md", ref = "agent/task-1"),
            expectedHash = "abc123",
        )

        assertTrue(outcome is ReconciliationOutcome.ManualReview)
        assertTrue((outcome as ReconciliationOutcome.ManualReview).reason.contains("req-unknown"))
    }

    @Test
    fun `blank request identifier is refused`() = runTest(UnconfinedTestDispatcher()) {
        val reconciler = OutcomeReconciler(
            requestStore = storeWith("write_file"),
            reader = FakeReader(fileHash = "abc123"),
        )

        try {
            reconciler.reconcile(
                requestId = " ",
                target = ReconciliationTarget.File(path = "tasks/task-1/hello.md", ref = "agent/task-1"),
                expectedHash = "abc123",
            )
            fail("Expected a blank request id to be refused")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("requestId"))
        }
    }
}
