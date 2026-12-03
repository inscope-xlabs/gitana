package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRules
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationRule
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationRules
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngineImpl
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPaths
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Pipeline-level B7 write serialization integration tests (RTB-48).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WriteSerializationB7Test {

    private fun allowListedPolicyConfig(): PolicyConfig = PolicyConfig(
        version = 1L,
        repositoryAllowList = RepositoryAllowList(
            listOf(RepositoryAllowListEntry("Example-Org/Sandbox", "approved sandbox")),
        ),
        protectedPaths = ProtectedPaths(),
        branchRules = BranchRules(),
        confirmationRules = ConfirmationRules(
            rules = listOf(
                ConfirmationRule("write_file", ConfirmationLevel.NONE),
                ConfirmationRule("delete_file", ConfirmationLevel.NONE),
                ConfirmationRule("create_branch", ConfirmationLevel.NONE),
                ConfirmationRule("read_file", ConfirmationLevel.NONE),
                ConfirmationRule("list_branches", ConfirmationLevel.NONE),
                ConfirmationRule("create_pull_request", ConfirmationLevel.REQUIRED),
            ),
            unknownOperationLevel = ConfirmationLevel.BLOCKED,
        ),
        resourceLimits = ResourceLimits.DEFAULT,
    )

    @Test
    fun `case-equivalent repository identifiers serialize on the same canonical repo-path key`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(1_000L)
            val firstEntered = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val events = CopyOnWriteArrayList<String>()
            val capturedKeys = CopyOnWriteArrayList<Pair<String, String>>()
            val delegate = InMemoryWriteCoordinator()
            val spyCoordinator = object : WriteCoordinator {
                override suspend fun <T> serialize(
                    repo: String,
                    path: String,
                    block: suspend () -> T,
                ): T {
                    capturedKeys += repo to path
                    return delegate.serialize(repo, path, block)
                }
            }

            val service = BridgeService(
                pipeline = RequestPipeline(
                    policyEngine = PolicyEngineImpl({ allowListedPolicyConfig() }),
                    approvalGate = object : ApprovalGate {
                        override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                            ApprovalResult.APPROVED
                    },
                    githubAdapter = object : GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            events += "start:${request.requestId}"
                            if (request.requestId == "req-upper") {
                                firstEntered.complete(Unit)
                                releaseFirst.await()
                            }
                            events += "end:${request.requestId}"
                            return ToolResult.FileWritten(canonicalPath ?: "docs/shared.md", "sha-${request.requestId}")
                        }
                    },
                    auditSink = object : AuditSink {
                        override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                    },
                    writeCoordinator = spyCoordinator,
                    clock = clock,
                ),
                clock = clock,
            )

            val firstRequest = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-upper",
                issuedAtMillis = 1_000L,
                expiresAtMillis = 60_000L,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.WRITE_FILE,
                arguments = WriteFileArgs(
                    repo = "Example-Org/Sandbox",
                    path = "./docs//shared.md",
                    content = "aGVsbG8=",
                    branch = "feature/one",
                    message = "first",
                ),
            )
            val secondRequest = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-lower",
                issuedAtMillis = 1_000L,
                expiresAtMillis = 60_000L,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.DELETE_FILE,
                arguments = DeleteFileArgs(
                    repo = "example-org/sandbox",
                    path = "docs/shared.md",
                    branch = "feature/one",
                    message = "second",
                ),
            )

            val first = async { service.submit(firstRequest) }
            firstEntered.await()

            val second = async { service.submit(secondRequest) }
            yield()

            assertEquals(listOf("start:req-upper"), events)
            releaseFirst.complete(Unit)

            assertEquals(RequestState.SUCCEEDED, first.await().state)
            assertEquals(RequestState.SUCCEEDED, second.await().state)
            assertEquals(
                listOf("start:req-upper", "end:req-upper", "start:req-lower", "end:req-lower"),
                events,
            )
            assertEquals(
                listOf("example-org/sandbox" to "docs/shared.md", "example-org/sandbox" to "docs/shared.md"),
                capturedKeys,
            )
        }

    @Test
    fun `create_branch canonicalizes repository key and strips refs-heads prefix consistently`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(1_000L)
            val firstEntered = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val events = CopyOnWriteArrayList<String>()
            val capturedKeys = CopyOnWriteArrayList<Pair<String, String>>()
            val delegate = InMemoryWriteCoordinator()
            val spyCoordinator = object : WriteCoordinator {
                override suspend fun <T> serialize(
                    repo: String,
                    path: String,
                    block: suspend () -> T,
                ): T {
                    capturedKeys += repo to path
                    return delegate.serialize(repo, path, block)
                }
            }

            val service = BridgeService(
                pipeline = RequestPipeline(
                    policyEngine = PolicyEngineImpl({ allowListedPolicyConfig() }),
                    approvalGate = object : ApprovalGate {
                        override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                            ApprovalResult.APPROVED
                    },
                    githubAdapter = object : GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            events += "start:${request.requestId}"
                            if (request.requestId == "req-br-1") {
                                firstEntered.complete(Unit)
                                releaseFirst.await()
                            }
                            events += "end:${request.requestId}"
                            return ToolResult.BranchCreated("feature/topic", "deadbeef")
                        }
                    },
                    auditSink = object : AuditSink {
                        override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                    },
                    writeCoordinator = spyCoordinator,
                    clock = clock,
                ),
                clock = clock,
            )

            val first = async {
                service.submit(
                    RequestEnvelope(
                        contractVersion = ContractVersion.CURRENT,
                        requestId = "req-br-1",
                        issuedAtMillis = 1_000L,
                        expiresAtMillis = 60_000L,
                        principal = Principal("local-agent", TransportKind.LOCALHOST),
                        operation = ToolOperation.CREATE_BRANCH,
                        arguments = CreateBranchArgs("Example-Org/Sandbox", "main", "feature/topic"),
                    ),
                )
            }
            firstEntered.await()

            val second = async {
                service.submit(
                    RequestEnvelope(
                        contractVersion = ContractVersion.CURRENT,
                        requestId = "req-br-2",
                        issuedAtMillis = 1_000L,
                        expiresAtMillis = 60_000L,
                        principal = Principal("local-agent", TransportKind.LOCALHOST),
                        operation = ToolOperation.CREATE_BRANCH,
                        arguments = CreateBranchArgs("example-org/sandbox", "main", "refs/heads/feature/topic"),
                    ),
                )
            }
            yield()

            assertEquals(listOf("start:req-br-1"), events)
            releaseFirst.complete(Unit)

            assertEquals(RequestState.SUCCEEDED, first.await().state)
            assertEquals(RequestState.SUCCEEDED, second.await().state)
            assertEquals(
                listOf("start:req-br-1", "end:req-br-1", "start:req-br-2", "end:req-br-2"),
                events,
            )
            assertEquals(
                listOf(
                    "example-org/sandbox" to "@refs/heads/feature/topic",
                    "example-org/sandbox" to "@refs/heads/feature/topic",
                ),
                capturedKeys,
            )
        }

    @Test
    fun `no write lock is held while waiting for user approval`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(1_000L)
            val gatedEnteredApproval = CompletableDeferred<Unit>()
            val releaseGatedApproval = CompletableDeferred<Unit>()
            val events = CopyOnWriteArrayList<String>()

            val service = BridgeService(
                pipeline = RequestPipeline(
                    policyEngine = PolicyEngineImpl({ allowListedPolicyConfig() }),
                    approvalGate = object : ApprovalGate {
                        override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult {
                            if (request.requestId == "req-gated") {
                                events += "approval-wait:${request.requestId}"
                                gatedEnteredApproval.complete(Unit)
                                releaseGatedApproval.await()
                            }
                            return ApprovalResult.APPROVED
                        }
                    },
                    githubAdapter = object : GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            events += "dispatch:${request.requestId}"
                            return ToolResult.FileWritten(canonicalPath ?: "docs/shared.md", "sha-${request.requestId}")
                        }
                    },
                    auditSink = object : AuditSink {
                        override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                    },
                    writeCoordinator = InMemoryWriteCoordinator(),
                    clock = clock,
                ),
                clock = clock,
            )

            // Protected branch 'main' requires approval; it will suspend in ApprovalGate.
            val gatedRequest = async {
                service.submit(
                    RequestEnvelope(
                        contractVersion = ContractVersion.CURRENT,
                        requestId = "req-gated",
                        issuedAtMillis = 1_000L,
                        expiresAtMillis = 60_000L,
                        principal = Principal("local-agent", TransportKind.LOCALHOST),
                        operation = ToolOperation.WRITE_FILE,
                        arguments = WriteFileArgs(
                            repo = "example-org/sandbox",
                            path = "docs/shared.md",
                            content = "aGVsbG8=",
                            branch = "main",
                            message = "requires approval",
                        ),
                    ),
                )
            }
            gatedEnteredApproval.await()

            // Unrelated approval-free write to the EXACT SAME repo and path must not block on req-gated's approval.
            val immediateResponse = service.submit(
                RequestEnvelope(
                    contractVersion = ContractVersion.CURRENT,
                    requestId = "req-immediate",
                    issuedAtMillis = 1_000L,
                    expiresAtMillis = 60_000L,
                    principal = Principal("local-agent", TransportKind.LOCALHOST),
                    operation = ToolOperation.WRITE_FILE,
                    arguments = WriteFileArgs(
                        repo = "example-org/sandbox",
                        path = "docs/shared.md",
                        content = "d29ybGQ=",
                        branch = "feature/open",
                        message = "no approval needed",
                    ),
                ),
            )
            assertEquals(RequestState.SUCCEEDED, immediateResponse.state)
            assertEquals(listOf("approval-wait:req-gated", "dispatch:req-immediate"), events)

            releaseGatedApproval.complete(Unit)
            assertEquals(RequestState.SUCCEEDED, gatedRequest.await().state)
            assertEquals(
                listOf("approval-wait:req-gated", "dispatch:req-immediate", "dispatch:req-gated"),
                events,
            )
        }

    @Test
    fun `read operations do not block behind an active write lock on the same repo and path`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(1_000L)
            val writeEnteredDispatch = CompletableDeferred<Unit>()
            val releaseWriteDispatch = CompletableDeferred<Unit>()

            val service = BridgeService(
                pipeline = RequestPipeline(
                    policyEngine = PolicyEngineImpl({ allowListedPolicyConfig() }),
                    approvalGate = object : ApprovalGate {
                        override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                            ApprovalResult.APPROVED
                    },
                    githubAdapter = object : GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            return when (request.operation) {
                                ToolOperation.WRITE_FILE -> {
                                    writeEnteredDispatch.complete(Unit)
                                    releaseWriteDispatch.await()
                                    ToolResult.FileWritten(canonicalPath!!, "sha-write")
                                }
                                ToolOperation.READ_FILE -> {
                                    ToolResult.FileContent(canonicalPath!!, "main", "sha-read", "aGVsbG8=")
                                }
                                else -> error("Unexpected operation ${request.operation}")
                            }
                        }
                    },
                    auditSink = object : AuditSink {
                        override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                    },
                    writeCoordinator = InMemoryWriteCoordinator(),
                    clock = clock,
                ),
                clock = clock,
            )

            val activeWrite = async {
                service.submit(
                    RequestEnvelope(
                        contractVersion = ContractVersion.CURRENT,
                        requestId = "req-write",
                        issuedAtMillis = 1_000L,
                        expiresAtMillis = 60_000L,
                        principal = Principal("local-agent", TransportKind.LOCALHOST),
                        operation = ToolOperation.WRITE_FILE,
                        arguments = WriteFileArgs(
                            repo = "example-org/sandbox",
                            path = "docs/shared.md",
                            content = "aGVsbG8=",
                            branch = "feature/open",
                            message = "write",
                        ),
                    ),
                )
            }
            writeEnteredDispatch.await()

            val readResponse = service.submit(
                RequestEnvelope(
                    contractVersion = ContractVersion.CURRENT,
                    requestId = "req-read",
                    issuedAtMillis = 1_000L,
                    expiresAtMillis = 60_000L,
                    principal = Principal("local-agent", TransportKind.LOCALHOST),
                    operation = ToolOperation.READ_FILE,
                    arguments = ReadFileArgs(
                        repo = "example-org/sandbox",
                        path = "docs/shared.md",
                        ref = "main",
                    ),
                ),
            )
            assertEquals(RequestState.SUCCEEDED, readResponse.state)
            assertTrue(readResponse.result is ToolResult.FileContent)

            releaseWriteDispatch.complete(Unit)
            assertEquals(RequestState.SUCCEEDED, activeWrite.await().state)
        }
}
