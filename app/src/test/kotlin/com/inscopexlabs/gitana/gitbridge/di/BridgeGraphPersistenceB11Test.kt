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
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.policy.AllowListDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.session.InMemorySessionPlanRepository
import com.inscopexlabs.gitana.gitbridge.core.session.InMemorySessionRepository
import com.inscopexlabs.gitana.gitbridge.core.session.InMemoryTaskRepository
import com.inscopexlabs.gitana.gitbridge.core.session.TaskIntakeResult
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import com.inscopexlabs.gitana.task.contract.AcceptanceCriterion
import com.inscopexlabs.gitana.task.contract.GeneralTaskContract
import com.inscopexlabs.gitana.task.contract.TaskAuthority
import com.inscopexlabs.gitana.task.contract.TaskBoundary
import com.inscopexlabs.gitana.task.contract.TaskCore
import com.inscopexlabs.gitana.task.contract.TaskDeliverable
import com.inscopexlabs.gitana.task.contract.Verification
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
// BridgeApplication builds the app's own BridgeGraph in onCreate and loads policy from the same
// DataStore file. These tests build their own graph, so they run on a plain Application: with two
// graphs the second DataStore on the file fails with "multiple DataStores active for the same file".
@Config(sdk = [34], application = Application::class)
class BridgeGraphPersistenceB11Test {

    private val testGuard = object : RequestGuard {
        override val owner: String = "session-owner-1"
        override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision =
            GuardDecision.Permit()
        override fun admit(request: RequestEnvelope): GuardDecision =
            GuardDecision.Permit()
        override fun filter(result: ToolResult): ToolResult = result
    }

    private fun policyFile(context: Context): File =
        AndroidPolicySnapshotStore.storageFile(context)

    private fun clearPersistedStorage(context: Context) {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        policyFile(context).delete()
    }

    @Test
    fun `request metadata survives BridgeGraph reconstruction and duplicate requestId is rejected without storing bodies`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)

            val now = System.currentTimeMillis()
            val secretBodyMarker = "SUPER_SECRET_FILE_BODY_MARKER_B11"
            val writeRequest = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-restart-persist-1",
                issuedAtMillis = now,
                expiresAtMillis = now + 60_000L,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.WRITE_FILE,
                arguments = WriteFileArgs(
                    repo = "example-org/sandbox",
                    path = "notes/entry.md",
                    content = secretBodyMarker,
                    branch = "feature/b11",
                    message = "Add entry",
                ),
            )

            val graph1 = BridgeGraph(context)
            try {
                val response = graph1.bridgeService.submit(writeRequest, testGuard)
                assertEquals(RequestState.REJECTED, response.state)
                assertEquals(ErrorCode.POLICY_DENIED, response.error?.code)
            } finally {
                graph1.close()
            }

            // Simulate process/service reconstruction on the same Android Context.
            val graph2 = BridgeGraph(context)
            try {
                val persistedState = graph2.bridgeService.getStatus(writeRequest.requestId)
                assertEquals(RequestState.REJECTED, persistedState)
                val statusView = graph2.bridgeService.status(writeRequest.requestId, testGuard.owner)
                assertNotNull(statusView)
                assertEquals(RequestState.REJECTED, statusView!!.state)

                // Duplicate requestId after restart must be rejected with CONFLICT without overwriting.
                val duplicate = graph2.bridgeService.submit(writeRequest, testGuard)
                assertEquals(RequestState.REJECTED, duplicate.state)
                assertEquals(ErrorCode.CONFLICT, duplicate.error?.code)
            } finally {
                graph2.close()
            }

            // Prohibited file content must never exist in the serialized Room SQLite file (`RTB-07`).
            val dbBytes = context.getDatabasePath(BridgeDatabase.DEFAULT_DB_NAME).readBytes()
                .toString(Charsets.ISO_8859_1)
            assertFalse(dbBytes.contains(secretBodyMarker))
        }

    @Test
    fun `policy config survives BridgeGraph reconstruction and corrupt policy storage fails closed`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)

            val graph1 = BridgeGraph(context)
            try {
                val initial = (graph1.loadPolicyConfig() as PolicyConfigLoadResult.Ok).config
                val updated = initial.withChanges(
                    repositoryAllowList = RepositoryAllowList(
                        listOf(RepositoryAllowListEntry("Example-Org/Sandbox", note = "Allowed repo")),
                    ),
                )
                assertTrue(graph1.savePolicyConfig(updated) is PolicyConfigLoadResult.Ok)
            } finally {
                graph1.close()
            }

            val graph2 = BridgeGraph(context)
            try {
                // Before explicit load(), BridgeGraph fails closed with default empty allow-list.
                assertTrue(
                    graph2.currentPolicyConfig().repositoryAllowList.evaluate("Example-Org/Sandbox") is AllowListDecision.Denied,
                )
                val loaded = graph2.loadPolicyConfig()
                assertTrue(loaded is PolicyConfigLoadResult.Ok)
                assertEquals(
                    AllowListDecision.Allowed,
                    graph2.currentPolicyConfig().repositoryAllowList.evaluate("Example-Org/Sandbox"),
                )
            } finally {
                graph2.close()
            }

            // Corrupt the DataStore file on disk and verify restart fails closed.
            val file = policyFile(context)
            file.parentFile?.mkdirs()
            file.writeBytes(byteArrayOf(0x7F, 0x05, 0x09, 0x11, 0x22))

            val graph3 = BridgeGraph(context)
            try {
                val loadResult = graph3.loadPolicyConfig()
                assertTrue(loadResult is PolicyConfigLoadResult.Failed)
                assertTrue(
                    graph3.currentPolicyConfig().repositoryAllowList.evaluate("Example-Org/Sandbox") is AllowListDecision.Denied,
                )

                val now = System.currentTimeMillis()
                val readRequest = RequestEnvelope(
                    contractVersion = ContractVersion.CURRENT,
                    requestId = "req-fail-closed-policy",
                    issuedAtMillis = now,
                    expiresAtMillis = now + 60_000L,
                    principal = Principal("local-agent", TransportKind.LOCALHOST),
                    operation = ToolOperation.READ_FILE,
                    arguments = ReadFileArgs("Example-Org/Sandbox", "README.md", "main"),
                )
                val response = graph3.bridgeService.submit(readRequest, testGuard)
                assertEquals(RequestState.REJECTED, response.state)
                assertEquals(ErrorCode.POLICY_DENIED, response.error?.code)
            } finally {
                graph3.close()
            }
        }

    @Test
    fun `restart ends in-memory task, plan, and session state per Q10`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)

            val taskId = "task-b11-ephemeral"
            val now = System.currentTimeMillis()
            val contract = GeneralTaskContract(
                TaskCore(
                    taskId = taskId,
                    boundary = TaskBoundary.Repository("Example-Org/Sandbox"),
                    createdBy = "operator",
                    createdAtMillis = now,
                    title = "In-memory task",
                    objective = "Verify restart ends ephemeral session state",
                    deliverables = listOf(
                        TaskDeliverable(
                            id = "deliv-1",
                            description = "Patch",
                            artifactType = "markdown",
                        ),
                    ),
                    acceptance = listOf(
                        AcceptanceCriterion(
                            id = "crit-1",
                            description = "Tests pass",
                            verification = Verification.Automated("unit"),
                        ),
                    ),
                    authority = TaskAuthority(
                        allowedOperations = setOf(ToolOperation.READ_FILE.wireName),
                    ),
                ),
            )

            val graph1 = BridgeGraph(context)
            try {
                assertTrue(graph1.taskRepository is InMemoryTaskRepository)
                assertTrue(graph1.sessionPlanRepository is InMemorySessionPlanRepository)
                assertTrue(graph1.sessionRepository is InMemorySessionRepository)

                val submitted = graph1.taskIntake.submit(contract)
                assertTrue(submitted is TaskIntakeResult.Accepted)
                assertNotNull(graph1.taskRepository.find(taskId))
            } finally {
                graph1.close()
            }

            val graph2 = BridgeGraph(context)
            try {
                assertNull(graph2.taskRepository.find(taskId))
                assertTrue(graph2.taskIntake.current(taskId) is TaskIntakeResult.NotFound)
                assertTrue(graph2.sessionRepository.all().isEmpty())
            } finally {
                graph2.close()
            }
        }

    @Test
    fun `succeeded replay works in memory and survives restart without persisting ToolResult or enabling conflicting reuse`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            clearPersistedStorage(context)

            val now = System.currentTimeMillis()
            val secretBodyMarker = "SECRET_WRITE_FOR_B8_RESTART"
            val writeRequest = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-b8-restart-succeeded",
                issuedAtMillis = now,
                expiresAtMillis = now + 120_000L,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.WRITE_FILE,
                arguments = WriteFileArgs(
                    repo = "Example-Org/Sandbox",
                    path = "notes/entry.md",
                    content = secretBodyMarker,
                    branch = "feature/b8",
                    message = "Add entry",
                ),
            )
            var dispatchCount = 0

            val graph1 = BridgeGraph(context)
            try {
                val allowedPolicy = PolicyConfig.default().withChanges(
                    repositoryAllowList = RepositoryAllowList(
                        listOf(RepositoryAllowListEntry("example-org/sandbox")),
                    ),
                )
                assertTrue(graph1.savePolicyConfig(allowedPolicy) is PolicyConfigLoadResult.Ok)

                val pipeline1 = com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline(
                    policyEngine = graph1.policyEngine,
                    approvalGate = object : com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate {
                        override suspend fun requestApproval(
                            request: RequestEnvelope,
                            reason: String,
                        ): com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult =
                            com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult.APPROVED
                    },
                    githubAdapter = object : com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            dispatchCount++
                            if (request.requestId == "req-b8-restart-unknown") {
                                throw java.io.IOException("Lost ack across network")
                            }
                            return ToolResult.FileWritten(canonicalPath ?: "notes/entry.md", "sha-b8-1")
                        }
                    },
                    auditSink = object : AuditSink {
                        override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                    },
                    writeCoordinator = graph1.writeCoordinator,
                    clock = graph1.clock,
                )
                val service1 = com.inscopexlabs.gitana.gitbridge.core.application.BridgeService(
                    pipeline = pipeline1,
                    clock = graph1.clock,
                    requestStore = graph1.requestStore,
                )

                val first = service1.submit(writeRequest, testGuard)
                assertEquals(RequestState.SUCCEEDED, first.state)
                assertEquals(ToolResult.FileWritten("notes/entry.md", "sha-b8-1"), first.result)
                assertEquals(1, dispatchCount)

                // In-memory replay returns the original result without a second dispatch.
                val inMemoryReplay = service1.submit(writeRequest, testGuard)
                assertEquals(RequestState.SUCCEEDED, inMemoryReplay.state)
                assertEquals(first.result, inMemoryReplay.result)
                assertEquals(1, dispatchCount)

                val unknownReq = writeRequest.copy(requestId = "req-b8-restart-unknown")
                val unknownResp = service1.submit(unknownReq, testGuard)
                assertEquals(RequestState.OUTCOME_UNKNOWN, unknownResp.state)
                assertEquals(2, dispatchCount)
            } finally {
                graph1.close()
            }

            // Simulate process restart with fresh BridgeGraph & empty in-memory replay result cache (`Q33`).
            val graph2 = BridgeGraph(context)
            try {
                val persisted = graph2.requestStore.find(writeRequest.requestId)
                assertNotNull(persisted)
                assertEquals(RequestState.SUCCEEDED, persisted!!.state)
                assertTrue(persisted.fingerprint.isNotBlank())

                // Conflicting payload with the same requestId is rejected with REPLAY_DETECTED (409).
                val conflicting = writeRequest.copy(
                    arguments = (writeRequest.arguments as WriteFileArgs).copy(content = "CHANGED_BODY"),
                )
                val conflictResp = graph2.bridgeService.submit(conflicting, testGuard)
                assertEquals(RequestState.REJECTED, conflictResp.state)
                assertEquals(ErrorCode.REPLAY_DETECTED, conflictResp.error?.code)

                // Before policy config is loaded, idempotency key never bypasses fail-closed policy denial (`RTB-45`).
                val deniedBeforePolicyLoad = graph2.bridgeService.submit(writeRequest, testGuard)
                assertEquals(RequestState.REJECTED, deniedBeforePolicyLoad.state)
                assertEquals(ErrorCode.POLICY_DENIED, deniedBeforePolicyLoad.error?.code)

                // Once persisted policy is loaded, same fingerprint after restart still blocks re-dispatch (result not persisted per Q33).
                assertTrue(graph2.loadPolicyConfig() is PolicyConfigLoadResult.Ok)
                val postRestartSame = graph2.bridgeService.submit(writeRequest, testGuard)
                assertEquals(RequestState.REJECTED, postRestartSame.state)
                assertEquals(ErrorCode.CONFLICT, postRestartSame.error?.code)
                assertEquals(2, dispatchCount)

                // OUTCOME_UNKNOWN survives restart & past-24h retention pruning (which prunes only the SUCCEEDED record), and still blocks blind replay.
                assertEquals(
                    1,
                    graph2.requestStore.pruneExpiredTerminalRecords(now + 200_000_000L),
                )
                assertNull(graph2.requestStore.find(writeRequest.requestId))
                assertNotNull(graph2.requestStore.find("req-b8-restart-unknown"))
                val unknownAfterRestart = graph2.bridgeService.submit(
                    writeRequest.copy(requestId = "req-b8-restart-unknown"),
                    testGuard,
                )
                assertEquals(RequestState.OUTCOME_UNKNOWN, unknownAfterRestart.state)
                assertEquals(ErrorCode.OUTCOME_UNKNOWN, unknownAfterRestart.error?.code)
                assertEquals(2, dispatchCount)
            } finally {
                graph2.close()
            }

            // Verify Room SQLite persisted only metadata & fingerprint, never bodies or stored ToolResult (`Q33`).
            val dbBytes = context.getDatabasePath(BridgeDatabase.DEFAULT_DB_NAME).readBytes()
                .toString(Charsets.ISO_8859_1)
            assertFalse(dbBytes.contains(secretBodyMarker))
            assertFalse(dbBytes.contains("sha-b8-1"))
        }
}
