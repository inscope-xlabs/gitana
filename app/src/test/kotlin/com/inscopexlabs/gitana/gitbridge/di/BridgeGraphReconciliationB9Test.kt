package com.inscopexlabs.gitana.gitbridge.di

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.ReconciliationResult
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Standard 1 / B9 DI integration verification over [BridgeGraph.outcomeReconciler] and [BridgeGraph.bridgeService]. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class BridgeGraphReconciliationB9Test {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val testGuard = object : RequestGuard {
        override val owner: String = "owner-b9"
        override fun check(request: RequestEnvelope, canonicalPath: String?) = GuardDecision.Permit()
        override fun admit(request: RequestEnvelope) = GuardDecision.Permit()
        override fun filter(result: com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult) = result
    }

    @Before
    fun clearPersistedStorage() {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        AndroidPolicySnapshotStore.storageFile(context).delete()
    }

    @Test
    fun `BridgeGraph wires outcomeReconciler cleanly over RoomRequestStore and GitHubReadBackAdapter`() = runBlocking<Unit> {
        val now = System.currentTimeMillis()
        val req = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "req-graph-b9-unknown",
            issuedAtMillis = now,
            expiresAtMillis = now + 60_000L,
            principal = Principal("local-agent", TransportKind.LOCALHOST),
            operation = ToolOperation.WRITE_FILE,
            arguments = WriteFileArgs("example-org/sandbox", "docs/b9.md", "body", "feature/b9", "msg"),
        )
        val graph1 = BridgeGraph(context)
        try {
            val fingerprint = graph1.duplicateDetector.fingerprint(req, "docs/b9.md")
            graph1.requestStore.insert(
                RequestRecord(
                    requestId = req.requestId,
                    fingerprint = fingerprint,
                    state = RequestState.OUTCOME_UNKNOWN,
                    operation = ToolOperation.WRITE_FILE.wireName,
                    repo = "example-org/sandbox",
                    targetPath = "docs/b9.md",
                    branch = "feature/b9",
                    owner = testGuard.owner,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
            graph1.requestStore.insert(
                RequestRecord(
                    requestId = "req-graph-b9-terminal",
                    fingerprint = "fp-graph-b9-terminal",
                    state = RequestState.SUCCEEDED,
                    operation = ToolOperation.WRITE_FILE.wireName,
                    repo = "example-org/sandbox",
                    targetPath = "docs/done.md",
                    branch = "feature/b9",
                    owner = testGuard.owner,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                    completedAtMillis = now,
                ),
            )
        } finally {
            graph1.close()
        }

        val graph2 = BridgeGraph(context)
        try {
            // Without a provisioned GitHub credential, read-back fails closed to MANUAL_REVIEW without throwing or replaying.
            val reconciled = graph2.bridgeService.reconcile("req-graph-b9-unknown")
            assertTrue(reconciled is ReconciliationResult.NeedsManualReview)
            assertEquals(ErrorCode.AUTH_FAILED, (reconciled as ReconciliationResult.NeedsManualReview).error.code)
            assertEquals(RequestState.MANUAL_REVIEW, graph2.requestStore.find("req-graph-b9-unknown")?.state)

            // Submitting the same requestId never bypasses reconciliation or replays.
            val submitted = graph2.bridgeService.submit(req, testGuard)
            assertEquals(RequestState.OUTCOME_UNKNOWN, submitted.state)
            assertEquals(ErrorCode.OUTCOME_UNKNOWN, submitted.error?.code)

            // Terminal record short-circuits idempotently without touching read-back.
            assertEquals(
                ReconciliationResult.AlreadyTerminal(RequestState.SUCCEEDED),
                graph2.bridgeService.reconcile("req-graph-b9-terminal"),
            )
            assertEquals(ReconciliationResult.NotFound, graph2.bridgeService.reconcile("req-does-not-exist"))
        } finally {
            graph2.close()
        }
    }
}
