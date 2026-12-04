package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.InMemoryRequestStore
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorageException
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorePort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** D3: a storage failure on the status and cancel routes is not reported as an unknown request. */
class BridgeServiceStatusStorageD3Test {

    private val broken = object : RequestStorePort by InMemoryRequestStore() {
        override suspend fun find(requestId: String): RequestRecord? =
            throw RequestStorageException("Disk I/O error")
    }

    @Test
    fun `status and cancel for an owner surface a storage failure`() {
        val service = service()
        assertThrows(RequestStorageException::class.java) {
            runBlocking { service.status("req-d3-storage", "owner") }
        }
        assertThrows(RequestStorageException::class.java) {
            runBlocking { service.cancel("req-d3-storage", "owner") }
        }
    }

    @Test
    fun `cancel without an owner still answers NotFound`() = runTest {
        assertEquals(BridgeService.CancelResult.NotFound, service().cancel("req-d3-storage"))
    }

    private fun service(): BridgeService {
        val clock = TestClock()
        return BridgeService(
            pipeline = RequestPipeline(
                policyEngine = object : PolicyEngine {
                    override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                        PolicyDecision(allowed = true, requiresApproval = false, reason = "test")
                },
                approvalGate = object : ApprovalGate {
                    override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                        ApprovalResult.APPROVED
                },
                githubAdapter = object : GitHubAdapter {
                    override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult =
                        ToolResult.FileContent("README.md", "main", "abc", "aGVsbG8=")
                },
                auditSink = object : AuditSink {
                    override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                },
                writeCoordinator = InMemoryWriteCoordinator(),
                clock = clock,
            ),
            clock = clock,
            requestStore = broken,
        )
    }
}
