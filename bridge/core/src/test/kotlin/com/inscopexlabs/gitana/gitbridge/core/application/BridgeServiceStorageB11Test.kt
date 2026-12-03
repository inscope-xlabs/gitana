package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.InMemoryRequestStore
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorePort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import com.inscopexlabs.gitana.gitbridge.core.ports.atomicStorageStep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Standard 2 evidence for B11: `BridgeService` over a request store that suspends.
 *
 * [GatedStore] holds one chosen write open so a caller can be cancelled while it runs, which is
 * what a durable store on an IO dispatcher makes possible.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BridgeServiceStorageB11Test {

    private class GatedStore(
        private val delegate: InMemoryRequestStore = InMemoryRequestStore(),
    ) : RequestStorePort by delegate {
        var gateInsert = false
        var gateState: RequestState? = null
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reads = AtomicInteger()

        override suspend fun insert(record: RequestRecord): Boolean = atomicStorageStep {
            if (gateInsert) hold()
            delegate.insert(record)
        }

        override suspend fun find(requestId: String): RequestRecord? {
            reads.incrementAndGet()
            return delegate.find(requestId)
        }

        override suspend fun compareAndSetState(
            requestId: String,
            expectedState: RequestState,
            nextState: RequestState,
            atMillis: Long,
            completedAtMillis: Long?,
            terminalError: BridgeError?,
        ): Boolean = atomicStorageStep {
            if (nextState == gateState) hold()
            delegate.compareAndSetState(requestId, expectedState, nextState, atMillis, completedAtMillis, terminalError)
        }

        private suspend fun hold() {
            entered.complete(Unit)
            release.await()
        }
    }

    @Test
    fun `caller cancelled while the record is being claimed leaves it cancelled and never dispatches`() =
        runTest(UnconfinedTestDispatcher()) {
            val store = GatedStore().apply { gateInsert = true }
            val dispatches = AtomicInteger()
            val service = service(store, dispatches)

            val job = launch { service.submit(write("req-b11-claim"), PermitGuard) }
            store.entered.await()
            job.cancel()
            store.release.complete(Unit)
            job.join()

            assertEquals(0, dispatches.get())
            assertEquals(RequestState.CANCELLED, service.getStatus("req-b11-claim"))
        }

    @Test
    fun `caller cancelled while EXECUTING is being recorded stops before dispatch`() =
        runTest(UnconfinedTestDispatcher()) {
            val store = GatedStore().apply { gateState = RequestState.EXECUTING }
            val dispatches = AtomicInteger()
            val service = service(store, dispatches)

            val job = launch { service.submit(write("req-b11-executing"), PermitGuard) }
            store.entered.await()
            job.cancel()
            store.release.complete(Unit)
            job.join()

            assertEquals(0, dispatches.get())
            // EXECUTING was committed, so a mutation is conservatively unknown, never stranded.
            assertEquals(RequestState.OUTCOME_UNKNOWN, service.getStatus("req-b11-executing"))
        }

    @Test
    fun `caller cancelled after dispatch still has the outcome persisted`() =
        runTest(UnconfinedTestDispatcher()) {
            val store = GatedStore().apply { gateState = RequestState.SUCCEEDED }
            val dispatches = AtomicInteger()
            val service = service(store, dispatches)

            val job = launch { service.submit(write("req-b11-final"), PermitGuard) }
            store.entered.await()
            job.cancel()
            store.release.complete(Unit)
            job.join()

            assertEquals(1, dispatches.get())
            assertEquals(RequestState.SUCCEEDED, service.getStatus("req-b11-final"))
        }

    @Test
    fun `approval eligibility follows the lifecycle without reading storage`() =
        runTest(UnconfinedTestDispatcher()) {
            val store = GatedStore()
            val decision = CompletableDeferred<ApprovalResult>()
            val service = service(store, AtomicInteger(), approval = decision)

            assertFalse(service.isAwaitingApproval("req-b11-approval"))
            val job = launch { service.submit(write("req-b11-approval"), PermitGuard) }

            val readsBefore = store.reads.get()
            assertTrue(service.isAwaitingApproval("req-b11-approval"))
            assertEquals(readsBefore, store.reads.get())

            decision.complete(ApprovalResult.APPROVED)
            job.join()
            assertFalse(service.isAwaitingApproval("req-b11-approval"))
        }

    @Test
    fun `cancelling a waiting request ends its approval eligibility`() =
        runTest(UnconfinedTestDispatcher()) {
            val service = service(GatedStore(), AtomicInteger(), approval = CompletableDeferred())
            val job = launch { service.submit(write("req-b11-cancel"), PermitGuard) }
            assertTrue(service.isAwaitingApproval("req-b11-cancel"))

            service.cancel("req-b11-cancel")
            assertFalse(service.isAwaitingApproval("req-b11-cancel"))
            job.cancel()
            job.join()
        }

    @Test
    fun `accept answers when its processing scope is already cancelled`() =
        runTest(UnconfinedTestDispatcher()) {
            val dead = Job().apply { cancel() }
            val service = service(GatedStore(), AtomicInteger(), scope = CoroutineScope(coroutineContext + dead))

            val answer = service.accept(write("req-b11-dead"), PermitGuard)

            val response = (answer as BridgeService.Acceptance.Completed).response
            assertEquals(RequestState.REJECTED, response.state)
            assertEquals(ErrorCode.INTERNAL, response.error?.code)
        }

    private object PermitGuard : RequestGuard {
        override val owner: String = "owner-b11"
        override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision = GuardDecision.Permit()
        override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
        override fun filter(result: ToolResult): ToolResult = result
    }

    private fun service(
        store: RequestStorePort,
        dispatches: AtomicInteger,
        approval: CompletableDeferred<ApprovalResult>? = null,
        scope: CoroutineScope? = null,
    ): BridgeService {
        val clock = TestClock()
        val pipeline = RequestPipeline(
            policyEngine = object : PolicyEngine {
                override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                    PolicyDecision(allowed = true, requiresApproval = approval != null, reason = "test")
            },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                    approval?.await() ?: ApprovalResult.APPROVED
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    dispatches.incrementAndGet()
                    return ToolResult.FileWritten("docs/note.md", "deadbeef")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        )
        return BridgeService(pipeline = pipeline, clock = clock, scope = scope, requestStore = store)
    }

    private fun write(id: String) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = 1_000L,
        expiresAtMillis = Long.MAX_VALUE,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs(
            repo = "example-org/sandbox",
            path = "docs/note.md",
            content = "aGVsbG8=",
            branch = "feature/b11",
            message = "update",
        ),
    )
}
