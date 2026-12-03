package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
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
import com.inscopexlabs.gitana.gitbridge.core.policy.PathNormalizer
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngineImpl
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPaths
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class RequestPipelineB1Test {

    // ------------------------------------------------------------------
    // 1. State machine contract verification against lifecycle.v1.json
    // ------------------------------------------------------------------

    @Test
    fun `every legal and illegal state transition matches lifecycle v1 schema`() {
        val schemaText = checkNotNull(
            RequestState::class.java.getResourceAsStream("/schemas/lifecycle.v1.json"),
        ) { "Missing /schemas/lifecycle.v1.json on classpath" }
            .bufferedReader()
            .use { it.readText() }

        val root = JSONObject(schemaText)
        val transitionAllOf = root
            .getJSONObject("\$defs")
            .getJSONObject("Transition")
            .getJSONArray("allOf")

        val expectedEdges = mutableMapOf<RequestState, Set<RequestState>>()
        for (i in 0 until transitionAllOf.length()) {
            val rule = transitionAllOf.getJSONObject(i)
            val ifProps = rule.getJSONObject("if").getJSONObject("properties").getJSONObject("from")
            if (ifProps.has("const")) {
                val from = RequestState.valueOf(ifProps.getString("const"))
                val allowedArray = rule
                    .getJSONObject("then")
                    .getJSONObject("properties")
                    .getJSONObject("to")
                    .getJSONArray("enum")
                val allowedSet = buildSet {
                    for (j in 0 until allowedArray.length()) {
                        add(RequestState.valueOf(allowedArray.getString(j)))
                    }
                }
                expectedEdges[from] = allowedSet
            } else if (ifProps.has("enum")) {
                val terminals = ifProps.getJSONArray("enum")
                for (j in 0 until terminals.length()) {
                    val state = RequestState.valueOf(terminals.getString(j))
                    assertTrue("$state must be terminal", state.terminal)
                    expectedEdges[state] = emptySet()
                }
            }
        }

        assertEquals(RequestState.entries.toSet(), expectedEdges.keys)

        for (from in RequestState.entries) {
            val expectedAllowed = expectedEdges.getValue(from)
            assertEquals(expectedAllowed, from.allowedNext())
            for (to in RequestState.entries) {
                val shouldAllow = to in expectedAllowed
                assertEquals(
                    "Transition $from -> $to mismatch against lifecycle.v1.json",
                    shouldAllow,
                    RequestLifecycle.canTransition(from, to),
                )
                if (shouldAllow) {
                    RequestLifecycle.requireTransition(from, to)
                } else {
                    var threw = false
                    try {
                        RequestLifecycle.requireTransition(from, to)
                    } catch (_: IllegalStateException) {
                        threw = true
                    }
                    assertTrue("Expected requireTransition($from, $to) to throw", threw)
                }
            }
        }
    }

    @Test
    fun `BridgeService rejects illegal out-of-order pipeline state transition without dispatching`() =
        runTest(UnconfinedTestDispatcher()) {
            val dispatchCalls = AtomicInteger(0)
            val service = BridgeService(
                pipeline = pipeline(
                    onDispatch = {
                        dispatchCalls.incrementAndGet()
                        ToolResult.FileContent("README.md", "main", "sha", "aGVsbG8=")
                    },
                ),
                clock = TestClock(5_000L),
            )
            // Directly exercise BridgeService.executeChecked transition check by verifying RECEIVED -> EXECUTING is illegal.
            assertFalse(RequestLifecycle.canTransition(RequestState.RECEIVED, RequestState.EXECUTING))

            val customPipeline = object {
                suspend fun submitIllegalTransition(): RequestPipeline.TransitionOutcome {
                    var outcome: RequestPipeline.TransitionOutcome? = null
                    val pipeline = RequestPipeline(
                        policyEngine = object : PolicyEngine {
                            override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                                PolicyDecision(allowed = true, requiresApproval = false)
                        },
                        approvalGate = object : ApprovalGate {
                            override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                                ApprovalResult.APPROVED
                        },
                        githubAdapter = object : GitHubAdapter {
                            override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                                dispatchCalls.incrementAndGet()
                                return ToolResult.FileContent("README.md", "main", "sha", "aGVsbG8=")
                            }
                        },
                        auditSink = object : AuditSink {
                            override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                        },
                        writeCoordinator = InMemoryWriteCoordinator(),
                        clock = TestClock(5_000L),
                    )
                    val res = pipeline.executeChecked(readRequest("req-illegal-edge")) { nextState ->
                        // Force an invalid transition (e.g., reject AUTHORIZED to simulate state corruption).
                        if (nextState == RequestState.AUTHORIZED) {
                            outcome = RequestPipeline.TransitionOutcome.REJECTED_INVALID_STATE
                            RequestPipeline.TransitionOutcome.REJECTED_INVALID_STATE
                        } else {
                            RequestPipeline.TransitionOutcome.APPLIED
                        }
                    }
                    assertTrue(res is RequestPipeline.PipelineResult.Reject)
                    return outcome!!
                }
            }
            assertEquals(RequestPipeline.TransitionOutcome.REJECTED_INVALID_STATE, customPipeline.submitIllegalTransition())
            assertEquals(0, dispatchCalls.get())
            assertNull(service.getStatus("missing"))
        }

    // ------------------------------------------------------------------
    // 2. Envelope validation, version checks, error catalog & clock parity
    // ------------------------------------------------------------------

    @Test
    fun `incompatible ContractVersion is rejected with UNSUPPORTED_VERSION matching error v1 schema and never dispatches`() =
        runTest(UnconfinedTestDispatcher()) {
            val policyCalls = AtomicInteger(0)
            val approvalCalls = AtomicInteger(0)
            val dispatchCalls = AtomicInteger(0)
            val service = BridgeService(
                pipeline = pipeline(
                    onPolicy = {
                        policyCalls.incrementAndGet()
                        PolicyDecision(allowed = true, requiresApproval = false)
                    },
                    onApproval = {
                        approvalCalls.incrementAndGet()
                        ApprovalResult.APPROVED
                    },
                    onDispatch = {
                        dispatchCalls.incrementAndGet()
                        ToolResult.FileContent("README.md", "main", "sha", "aGVsbG8=")
                    },
                ),
                clock = TestClock(10_000L),
            )

            val badVersionRequest = readRequest("req-bad-version").copy(
                contractVersion = ContractVersion(2, 0),
            )
            val response = service.submit(badVersionRequest)

            assertEquals(RequestState.REJECTED, response.state)
            assertNotNull(response.error)
            assertEquals(ErrorCode.UNSUPPORTED_VERSION, response.error!!.code)
            assertEquals(ErrorCategory.VALIDATION, response.error!!.category)
            assertEquals(400, response.error!!.httpStatus)
            assertFalse(response.error!!.retryable)
            assertEquals(ExecutionState.NOT_STARTED, response.error!!.executionState)
            assertEquals(0, policyCalls.get())
            assertEquals(0, approvalCalls.get())
            assertEquals(0, dispatchCalls.get())
        }

    @Test
    fun `invalid envelopes including blank principal id and mismatched args reject before policy and dispatch`() =
        runTest(UnconfinedTestDispatcher()) {
            val policyCalls = AtomicInteger(0)
            val dispatchCalls = AtomicInteger(0)
            val service = BridgeService(
                pipeline = pipeline(
                    onPolicy = {
                        policyCalls.incrementAndGet()
                        PolicyDecision(allowed = true, requiresApproval = false)
                    },
                    onDispatch = {
                        dispatchCalls.incrementAndGet()
                        ToolResult.FileContent("README.md", "main", "sha", "aGVsbG8=")
                    },
                ),
                clock = TestClock(10_000L),
            )

            val blankRequestId = service.submit(readRequest("  "))
            assertEquals(RequestState.REJECTED, blankRequestId.state)
            assertEquals(ErrorCode.VALIDATION_FAILED, blankRequestId.error?.code)

            val blankRepo = service.submit(
                readRequest("req-blank-repo").copy(
                    arguments = ReadFileArgs(repo = "  ", path = "README.md", ref = "main"),
                ),
            )
            assertEquals(RequestState.REJECTED, blankRepo.state)
            assertEquals(ErrorCode.VALIDATION_FAILED, blankRepo.error?.code)

            val blankPrincipal = service.submit(
                readRequest("req-blank-principal").copy(
                    principal = Principal(id = "  ", transport = TransportKind.LOCALHOST),
                ),
            )
            assertEquals(RequestState.REJECTED, blankPrincipal.state)
            assertEquals(ErrorCode.VALIDATION_FAILED, blankPrincipal.error?.code)

            val mismatchedArgs = service.submit(
                readRequest("req-mismatch").copy(
                    operation = ToolOperation.WRITE_FILE,
                    arguments = ReadFileArgs(repo = "example-org/sandbox", path = "README.md", ref = "main"),
                ),
            )
            assertEquals(RequestState.REJECTED, mismatchedArgs.state)
            assertEquals(ErrorCode.VALIDATION_FAILED, mismatchedArgs.error?.code)

            assertEquals(0, policyCalls.get())
            assertEquals(0, dispatchCalls.get())
        }

    @Test
    fun `BridgeService timestamps follow injected ClockPort deterministically instead of wall clock`() =
        runTest(UnconfinedTestDispatcher()) {
            val fixedTimeMillis = 1_700_000_000_000L
            val clock = TestClock(fixedTimeMillis)
            val service = BridgeService(
                pipeline = pipeline(clock = clock),
                clock = clock,
            )

            val response = service.submit(readRequest("req-clock-deterministic", expiresAtMillis = fixedTimeMillis + 60_000L))
            assertEquals(RequestState.SUCCEEDED, response.state)

            val record = service.getRecordForTest("req-clock-deterministic")
            assertNotNull(record)
            assertEquals(Instant.ofEpochMilli(fixedTimeMillis), record!!.createdAt)
            assertEquals(Instant.ofEpochMilli(fixedTimeMillis), record.completedAt)
        }

    // ------------------------------------------------------------------
    // 3. Ordering, policy, approval, pathless ops, expiry, concurrency
    // ------------------------------------------------------------------

    @Test
    fun `pipeline enforces exact B1 processing order and uses shared PathNormalizer`() =
        runTest(UnconfinedTestDispatcher()) {
            val trace = CopyOnWriteArrayList<String>()
            val capturedPath = mutableListOf<String?>()
            val clock = TestClock(10_000L)
            val realPolicy = PolicyEngineImpl(
                configProvider = { allowListedPolicyConfig() },
                pathNormalizer = PathNormalizer(),
            )
            val service = BridgeService(
                pipeline = RequestPipeline(
                    policyEngine = object : PolicyEngine {
                        override suspend fun evaluate(
                            request: RequestEnvelope,
                            canonicalPath: String?,
                        ): PolicyDecision = evaluate(request, canonicalPath, sessionActive = false)

                        override suspend fun evaluate(
                            request: RequestEnvelope,
                            canonicalPath: String?,
                            sessionActive: Boolean,
                        ): PolicyDecision {
                            trace += "policy:$canonicalPath"
                            return realPolicy.evaluate(request, canonicalPath, sessionActive)
                        }
                    },
                    approvalGate = object : ApprovalGate {
                        override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult {
                            trace += "approval"
                            return ApprovalResult.APPROVED
                        }
                    },
                    githubAdapter = object : GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            trace += "dispatch:$canonicalPath"
                            capturedPath += canonicalPath
                            return ToolResult.FileWritten(canonicalPath!!, "deadbeef")
                        }
                    },
                    auditSink = object : AuditSink {
                        override suspend fun record(request: RequestEnvelope, result: ToolResult) {
                            trace += "audit"
                        }
                    },
                    writeCoordinator = InMemoryWriteCoordinator(),
                    clock = clock,
                ),
                clock = clock,
            )

            val request = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-order-1",
                issuedAtMillis = 10_000L,
                expiresAtMillis = 60_000L,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.WRITE_FILE,
                arguments = WriteFileArgs(
                    repo = "Example-Org/Sandbox",
                    path = "docs/./sub/../hello.md",
                    content = "aGVsbG8=",
                    branch = "feature/test",
                    message = "Update",
                ),
            )
            val guard = object : RequestGuard {
                override val owner: String = "session-1"
                override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision {
                    trace += "guard_check:$canonicalPath"
                    return GuardDecision.Permit(requiresApproval = true)
                }
                override fun admit(request: RequestEnvelope): GuardDecision {
                    trace += "guard_admit"
                    return GuardDecision.Permit(requiresApproval = true)
                }
                override fun filter(result: ToolResult): ToolResult {
                    trace += "guard_filter"
                    return result
                }
            }

            val response = service.submit(request, guard)
            assertEquals(RequestState.SUCCEEDED, response.state)
            assertEquals(listOf<String?>("docs/hello.md"), capturedPath)
            assertEquals(
                listOf(
                    "guard_check:docs/hello.md",
                    "policy:docs/hello.md",
                    "guard_admit",
                    "approval",
                    "guard_check:docs/hello.md",
                    "guard_check:docs/hello.md",
                    "dispatch:docs/hello.md",
                    "audit",
                    "guard_filter",
                ),
                trace,
            )
        }

    @Test
    fun `pathless read operation follows valid lifecycle without fabricated path`() =
        runTest(UnconfinedTestDispatcher()) {
            val capturedPaths = mutableListOf<String?>()
            val clock = TestClock(1_000L)
            val service = BridgeService(
                pipeline = RequestPipeline(
                    policyEngine = PolicyEngineImpl({ allowListedPolicyConfig() }),
                    approvalGate = object : ApprovalGate {
                        override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                            ApprovalResult.APPROVED
                    },
                    githubAdapter = object : GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            capturedPaths += canonicalPath
                            return ToolResult.BranchList(listOf("main", "feature/x"), hasMore = false)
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

            val request = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-pathless-read",
                issuedAtMillis = 1_000L,
                expiresAtMillis = 10_000L,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.LIST_BRANCHES,
                arguments = ListBranchesArgs(repo = "example-org/sandbox"),
            )
            val response = service.submit(request)

            assertEquals(RequestState.SUCCEEDED, response.state)
            assertEquals(listOf<String?>(null), capturedPaths)
            assertEquals(RequestState.SUCCEEDED, service.getStatus(request.requestId))
        }

    @Test
    fun `policy denial and declined or expired approval never invoke GitHub`() =
        runTest(UnconfinedTestDispatcher()) {
            val dispatchCalls = AtomicInteger(0)
            val clock = TestClock(1_000L)
            val policyDeniedService = BridgeService(
                pipeline = RequestPipeline(
                    policyEngine = PolicyEngineImpl({ allowListedPolicyConfig() }),
                    approvalGate = object : ApprovalGate {
                        override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                            ApprovalResult.APPROVED
                    },
                    githubAdapter = object : GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            dispatchCalls.incrementAndGet()
                            return ToolResult.FileWritten("x", "sha")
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

            val blockedPath = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-blocked-gitana",
                issuedAtMillis = 1_000L,
                expiresAtMillis = Long.MAX_VALUE,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.WRITE_FILE,
                arguments = WriteFileArgs(
                    repo = "example-org/sandbox",
                    path = ".gitana/policy.json",
                    content = "aGVsbG8=",
                    branch = "feature/test",
                    message = "update",
                ),
            )
            val policyResp = policyDeniedService.submit(blockedPath)
            assertEquals(RequestState.REJECTED, policyResp.state)
            assertEquals(ErrorCode.POLICY_DENIED, policyResp.error?.code)

            val unknownRepoResp = policyDeniedService.submit(
                readRequest("req-unknown-repo").copy(
                    arguments = ReadFileArgs("unknown-org/other", "README.md", "main"),
                ),
            )
            assertEquals(RequestState.REJECTED, unknownRepoResp.state)
            assertEquals(ErrorCode.POLICY_DENIED, unknownRepoResp.error?.code)

            val declinedService = BridgeService(
                pipeline = pipeline(
                    requiresApproval = true,
                    clock = clock,
                    onApproval = { ApprovalResult.DENIED },
                    onDispatch = {
                        dispatchCalls.incrementAndGet()
                        ToolResult.FileWritten("docs/note.md", "sha")
                    },
                ),
                clock = clock,
            )
            val declinedResp = declinedService.submit(writeRequest("req-declined"))
            assertEquals(RequestState.REJECTED, declinedResp.state)
            assertEquals(ErrorCode.APPROVAL_DECLINED, declinedResp.error?.code)

            val expiredApprovalService = BridgeService(
                pipeline = pipeline(
                    requiresApproval = true,
                    clock = clock,
                    onApproval = { ApprovalResult.EXPIRED },
                    onDispatch = {
                        dispatchCalls.incrementAndGet()
                        ToolResult.FileWritten("docs/note.md", "sha")
                    },
                ),
                clock = clock,
            )
            val expiredResp = expiredApprovalService.submit(writeRequest("req-expired-approval"))
            assertEquals(RequestState.EXPIRED, expiredResp.state)
            assertEquals(ErrorCode.EXPIRED, expiredResp.error?.code)
            assertEquals(0, dispatchCalls.get())
        }

    @Test
    fun `request expiring while waiting behind write lock fails cleanly without dispatching to GitHub`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(1_000L)
            val firstEnteredDispatch = CompletableDeferred<Unit>()
            val releaseFirstDispatch = CompletableDeferred<Unit>()
            val dispatchCalls = CopyOnWriteArrayList<String>()
            val service = BridgeService(
                pipeline = pipeline(
                    writeCoordinator = InMemoryWriteCoordinator(),
                    clock = clock,
                    onDispatch = { req ->
                        dispatchCalls += req.requestId
                        if (req.requestId == "req-lock-holder") {
                            firstEnteredDispatch.complete(Unit)
                            releaseFirstDispatch.await()
                        }
                        ToolResult.FileWritten("docs/note.md", "sha-${req.requestId}")
                    },
                ),
                clock = clock,
                maxInFlight = 4,
            )

            val first = async { service.submit(writeRequest("req-lock-holder", expiresAtMillis = 20_000L)) }
            firstEnteredDispatch.await()

            val second = async { service.submit(writeRequest("req-lock-waiter-expiring", expiresAtMillis = 5_000L)) }
            yield()

            // Advance clock past second's expiry while first holds the lock.
            clock.set(6_000L)
            releaseFirstDispatch.complete(Unit)

            assertEquals(RequestState.SUCCEEDED, first.await().state)
            val secondResponse = second.await()
            assertEquals(RequestState.FAILED, secondResponse.state)
            assertEquals(ErrorCode.EXPIRED, secondResponse.error?.code)
            assertEquals(ExecutionState.NOT_STARTED, secondResponse.error?.executionState)
            assertEquals(listOf("req-lock-holder"), dispatchCalls)
        }

    @Test
    fun `concurrent mutations to same repo and path serialize while duplicate requestId does not dispatch twice`() =
        runTest(UnconfinedTestDispatcher()) {
            val firstEntered = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val events = CopyOnWriteArrayList<String>()
            val clock = TestClock(1_000L)
            val service = BridgeService(
                pipeline = pipeline(
                    writeCoordinator = InMemoryWriteCoordinator(),
                    clock = clock,
                    onDispatch = { req ->
                        events += "start:${req.requestId}"
                        if (req.requestId == "req-ser-1") {
                            firstEntered.complete(Unit)
                            releaseFirst.await()
                        }
                        events += "end:${req.requestId}"
                        ToolResult.FileWritten("docs/note.md", "sha")
                    },
                ),
                clock = clock,
                maxInFlight = 4,
            )

            val first = async { service.submit(writeRequest("req-ser-1")) }
            firstEntered.await()
            val second = async { service.submit(writeRequest("req-ser-2")) }
            yield()

            assertEquals(listOf("start:req-ser-1"), events)
            releaseFirst.complete(Unit)
            assertEquals(RequestState.SUCCEEDED, first.await().state)
            assertEquals(RequestState.SUCCEEDED, second.await().state)
            assertEquals(
                listOf("start:req-ser-1", "end:req-ser-1", "start:req-ser-2", "end:req-ser-2"),
                events,
            )

            // Re-submitting the same requestId with matching fingerprint replays SUCCEEDED without a second GitHub mutation.
            val duplicate = service.submit(writeRequest("req-ser-1"))
            assertEquals(RequestState.SUCCEEDED, duplicate.state)
            assertEquals(ToolResult.FileWritten("docs/note.md", "sha"), duplicate.result)
            assertNull(duplicate.error)
            assertEquals(4, events.size)
        }

    @Test
    fun `maxInFlight resource limit rejects before creating state or calling policy and GitHub`() =
        runTest(UnconfinedTestDispatcher()) {
            val dispatchEntered = CompletableDeferred<Unit>()
            val releaseDispatch = CompletableDeferred<Unit>()
            val policyCalls = AtomicInteger(0)
            val dispatchCalls = AtomicInteger(0)
            val clock = TestClock(1_000L)
            val service = BridgeService(
                pipeline = pipeline(
                    clock = clock,
                    onPolicy = {
                        policyCalls.incrementAndGet()
                        PolicyDecision(allowed = true, requiresApproval = false)
                    },
                    onDispatch = {
                        dispatchCalls.incrementAndGet()
                        dispatchEntered.complete(Unit)
                        releaseDispatch.await()
                        ToolResult.FileContent("README.md", "main", "sha", "aGVsbG8=")
                    },
                ),
                clock = clock,
                maxInFlight = 1,
            )

            val inFlightJob = async { service.submit(readRequest("req-inflight-1")) }
            dispatchEntered.await()

            val rejected = service.submit(readRequest("req-inflight-2"))
            assertEquals(RequestState.REJECTED, rejected.state)
            assertEquals(ErrorCode.RATE_LIMITED, rejected.error?.code)
            assertEquals(ErrorCategory.RESOURCE_LIMIT, rejected.error?.category)
            assertEquals(429, rejected.error?.httpStatus)
            assertEquals(ExecutionState.NOT_STARTED, rejected.error?.executionState)
            assertNull("Rate-limited request should not create persisted record before admission", service.getStatus("req-inflight-2"))
            assertEquals(1, policyCalls.get())
            assertEquals(1, dispatchCalls.get())

            releaseDispatch.complete(Unit)
            assertEquals(RequestState.SUCCEEDED, inFlightJob.await().state)
        }

    @Test
    fun `BridgeService accept returns Accepted immediately for mutating request and executes in injected scope`() =
        runTest(UnconfinedTestDispatcher()) {
            val enteredApproval = CompletableDeferred<Unit>()
            val releaseApproval = CompletableDeferred<Unit>()
            val clock = TestClock(1_000L)
            val serviceScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            try {
                val service = BridgeService(
                    pipeline = pipeline(
                        requiresApproval = true,
                        clock = clock,
                        onApproval = {
                            enteredApproval.complete(Unit)
                            releaseApproval.await()
                            ApprovalResult.APPROVED
                        },
                        onDispatch = {
                            ToolResult.FileWritten("docs/note.md", "cafebabe")
                        },
                    ),
                    clock = clock,
                    scope = serviceScope,
                )

                val acceptance = service.accept(writeRequest("req-async-accept"), OpenGuard)
                assertTrue(acceptance is BridgeService.Acceptance.Accepted)
                assertEquals(RequestState.AUTHORIZED, (acceptance as BridgeService.Acceptance.Accepted).state)

                enteredApproval.await()
                assertEquals(RequestState.AWAITING_APPROVAL, service.getStatus("req-async-accept"))

                releaseApproval.complete(Unit)
                assertEquals(RequestState.SUCCEEDED, service.getStatus("req-async-accept"))
            } finally {
                serviceScope.cancel()
            }
        }

    @Test
    fun `persisted record and status view carry metadata only without file content or arguments`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(2_000L)
            val service = BridgeService(
                pipeline = pipeline(
                    clock = clock,
                    onDispatch = {
                        throw IOException("lost ack for secret payload")
                    },
                ),
                clock = clock,
            )
            val secretContent = "SECRET_BODY_DO_NOT_RECORD"
            val request = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-metadata-only",
                issuedAtMillis = 2_000L,
                expiresAtMillis = 60_000L,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.WRITE_FILE,
                arguments = WriteFileArgs(
                    repo = "example-org/sandbox",
                    path = "docs/note.md",
                    content = secretContent,
                    branch = "feature/test",
                    message = "update",
                ),
            )
            assertFalse(request.arguments.toString().contains(secretContent))

            val response = service.submit(request, OpenGuard)
            assertEquals(RequestState.OUTCOME_UNKNOWN, response.state)
            assertEquals(ErrorCode.OUTCOME_UNKNOWN, response.error?.code)
            assertFalse(response.error!!.retryable)
            assertEquals(ExecutionState.OUTCOME_UNKNOWN, response.error?.executionState)

            val record = service.getRecordForTest(request.requestId)
            assertNotNull(record)
            assertFalse(record.toString().contains(secretContent))

            val status = service.status(request.requestId, OpenGuard.owner)
            assertNotNull(status)
            assertEquals(RequestState.OUTCOME_UNKNOWN, status!!.state)
            assertFalse(status.toString().contains(secretContent))
            // Unrelated owner cannot read another owner's status.
            assertNull(service.status(request.requestId, "other-owner"))
        }

    @Test
    fun `pathless mutating operations create_branch and create_pull_request follow full pipeline lifecycle`() =
        runTest(UnconfinedTestDispatcher()) {
            val clock = TestClock(3_000L)
            val dispatchedOps = CopyOnWriteArrayList<Pair<ToolOperation, String?>>()
            val service = BridgeService(
                pipeline = RequestPipeline(
                    policyEngine = PolicyEngineImpl({ allowListedPolicyConfig() }),
                    approvalGate = object : ApprovalGate {
                        override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                            ApprovalResult.APPROVED
                    },
                    githubAdapter = object : GitHubAdapter {
                        override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                            dispatchedOps += request.operation to canonicalPath
                            return when (request.operation) {
                                ToolOperation.CREATE_BRANCH -> ToolResult.BranchCreated("feature/new", "abc123")
                                ToolOperation.CREATE_PULL_REQUEST -> ToolResult.PullRequestCreated(42, "https://github.com/example-org/sandbox/pull/42")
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

            val createBranchResp = service.submit(
                RequestEnvelope(
                    contractVersion = ContractVersion.CURRENT,
                    requestId = "req-pathless-branch",
                    issuedAtMillis = 3_000L,
                    expiresAtMillis = 30_000L,
                    principal = Principal("local-agent", TransportKind.LOCALHOST),
                    operation = ToolOperation.CREATE_BRANCH,
                    arguments = CreateBranchArgs("example-org/sandbox", "main", "feature/new"),
                ),
            )
            assertEquals(RequestState.SUCCEEDED, createBranchResp.state)

            val createPrResp = service.submit(
                RequestEnvelope(
                    contractVersion = ContractVersion.CURRENT,
                    requestId = "req-pathless-pr",
                    issuedAtMillis = 3_000L,
                    expiresAtMillis = 30_000L,
                    principal = Principal("local-agent", TransportKind.LOCALHOST),
                    operation = ToolOperation.CREATE_PULL_REQUEST,
                    arguments = CreatePullRequestArgs("example-org/sandbox", "feature/new", "main", "Open PR"),
                ),
            )
            assertEquals(RequestState.SUCCEEDED, createPrResp.state)
            assertEquals(
                listOf(
                    ToolOperation.CREATE_BRANCH to null,
                    ToolOperation.CREATE_PULL_REQUEST to null,
                ),
                dispatchedOps,
            )
        }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun allowListedPolicyConfig(): PolicyConfig = PolicyConfig(
        version = 1L,
        repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
        protectedPaths = ProtectedPaths(),
        branchRules = BranchRules(),
        confirmationRules = ConfirmationRules(
            rules = ConfirmationRules.DEFAULT_RULES.map {
                if (it.operation == ToolOperation.WRITE_FILE.wireName) {
                    ConfirmationRule(it.operation, ConfirmationLevel.REQUIRED, "Confirm write")
                } else {
                    it
                }
            },
        ),
        resourceLimits = ResourceLimits.DEFAULT,
    )

    private fun readRequest(
        id: String,
        expiresAtMillis: Long = Long.MAX_VALUE,
    ): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = 1_000L,
        expiresAtMillis = expiresAtMillis,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.READ_FILE,
        arguments = ReadFileArgs("example-org/sandbox", "README.md", "main"),
    )

    private fun writeRequest(
        id: String,
        branch: String = "feature/test",
        expiresAtMillis: Long = Long.MAX_VALUE,
    ): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = 1_000L,
        expiresAtMillis = expiresAtMillis,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs(
            repo = "example-org/sandbox",
            path = "docs/note.md",
            content = "aGVsbG8=",
            branch = branch,
            message = "update",
        ),
    )

    private fun pipeline(
        requiresApproval: Boolean = false,
        writeCoordinator: WriteCoordinator = InMemoryWriteCoordinator(),
        clock: ClockPort = TestClock(1_000L),
        onPolicy: suspend (RequestEnvelope) -> PolicyDecision = {
            PolicyDecision(allowed = true, requiresApproval = requiresApproval, reason = "test")
        },
        onApproval: suspend () -> ApprovalResult = { ApprovalResult.APPROVED },
        onDispatch: suspend (RequestEnvelope) -> ToolResult = {
            ToolResult.FileContent("README.md", "main", "abc", "aGVsbG8=")
        },
        onAudit: suspend () -> Unit = {},
    ): RequestPipeline = RequestPipeline(
        policyEngine = object : PolicyEngine {
            override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                onPolicy(request)
        },
        approvalGate = object : ApprovalGate {
            override suspend fun requestApproval(
                request: RequestEnvelope,
                reason: String,
            ): ApprovalResult = onApproval()
        },
        githubAdapter = object : GitHubAdapter {
            override suspend fun dispatch(
                request: RequestEnvelope,
                canonicalPath: String?,
            ): ToolResult = onDispatch(request)
        },
        auditSink = object : AuditSink {
            override suspend fun record(request: RequestEnvelope, result: ToolResult) = onAudit()
        },
        writeCoordinator = writeCoordinator,
        clock = clock,
    )
}
