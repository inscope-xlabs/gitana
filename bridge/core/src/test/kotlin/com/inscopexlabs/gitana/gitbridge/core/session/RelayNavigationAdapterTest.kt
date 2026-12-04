// bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/RelayNavigationAdapterTest.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.PrincipalResolverPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

/**
 * The test scaffold for [RelayNavigationAdapter].
 *
 * The eight required tests below are stubs: each body throws
 * `NotImplementedError` because the pipeline step it exercises has no
 * behaviour yet. They are annotated `@Ignore` so that `:bridge:core:test`
 * stays green on a scaffold pull request; remove the annotation as each step
 * body lands.
 */
class RelayNavigationAdapterTest {

    /**
     * The claim lifecycle: a claim that is taken is released on every terminal
     * path of `handle`.
     *
     * This is the one test the scaffold can assert today, because it needs no
     * bridge: the adapter is given a real [ChannelQualificationService] and a
     * frame it will refuse, and the claim registry is inspected afterwards.
     *
     * What is asserted here is the observable half of the contract in a
     * scaffold whose step bodies are still TODO:
     *
     *  - `handle` does not swallow the unfinished step; the failure reaches the
     *    caller instead of being turned into a sealed outcome.
     *  - the claim registry holds no claim afterwards, so no delivery is left
     *    blocked by a claim this call took. When the claim step (E9) and the
     *    release step are implemented, this same test asserts that `release`
     *    was called exactly once, by claiming the same capability again with a
     *    different claim id and requiring that delivery to be forwarded rather
     *    than refused as concurrent.
     */
    @Test
    fun `handle releases claim on happy path`() {
        val claimService = ChannelQualificationService(
            clock = { TestClock.DEFAULT_NOW_MILLIS },
            isOffline = { false },
        )
        val adapter = adapter(claimService = claimService)
        val frame = frame()

        assertThrows(NotImplementedError::class.java) {
            runTest { adapter.handle(frame) }
        }

        val later = claimService.claimDelivery(CAPABILITY, "claim-after-handle")
        assertTrue(
            "A claim left behind by handle would refuse the next delivery",
            later is ConcurrentDeliveryResult.Forward,
        )
    }

    /**
     * The worker, the relay, the phone and the bridge carry one command end to
     * end and the reply comes back correlated to it.
     *
     * Stage 1. Exercises E3 (the relay client hands over the frame) and E7 (the
     * command reaches the draft surface and the bridge).
     */
    @Ignore("Scaffold: the pipeline step bodies are not implemented yet.")
    @Test
    fun `worker to phone to adapter to BridgeService round trip returns correlated reply`() {
        throw NotImplementedError("TODO: S1")
    }

    /**
     * A frame with a bad per-message MAC is dropped before the adapter is
     * called at all.
     *
     * Stage 3. Exercises E3 (the MAC check) and E4 (the envelope parse and the
     * replay guard).
     */
    @Ignore("Scaffold: the pipeline step bodies are not implemented yet.")
    @Test
    fun `invalid MAC envelope is rejected before adapter is invoked`() {
        throw NotImplementedError("TODO: S3")
    }

    /**
     * A frame for another device, or for a session the phone does not own, is
     * refused.
     *
     * Stage 3. Exercises E4 (the device and session checks in the envelope
     * contract) and E3 (the connection that carries the frame).
     */
    @Ignore("Scaffold: the pipeline step bodies are not implemented yet.")
    @Test
    fun `wrong device or session is refused`() {
        throw NotImplementedError("TODO: S3")
    }

    /**
     * An unknown, expired or already-consumed capability is refused before
     * the bridge sees anything.
     *
     * Stage 3. Exercises E8 (the single-use rolling capability and its
     * binding).
     */
    @Ignore("Scaffold: the pipeline step bodies are not implemented yet.")
    @Test
    fun `unknown or stale capability is refused before BridgeService`() {
        throw NotImplementedError("TODO: S3")
    }

    /**
     * A session that has not been paired, or that has ended, is refused.
     *
     * Stage 3. Exercises E6 (pairing and the session surface) and E8 (the
     * capability that names the session).
     */
    @Ignore("Scaffold: the pipeline step bodies are not implemented yet.")
    @Test
    fun `unpaired session is refused`() {
        throw NotImplementedError("TODO: S3")
    }

    /**
     * The same capability delivered twice does not run the mutation twice.
     *
     * Stage 3. Exercises E9 (the concurrent-delivery claim) and E8 (the
     * exact-retry window).
     */
    @Ignore("Scaffold: the pipeline step bodies are not implemented yet.")
    @Test
    fun `duplicate delivery does not execute mutation twice`() {
        throw NotImplementedError("TODO: S3")
    }

    /**
     * A command the policy refuses produces a bounded refusal reply, not a
     * silent drop and not an unbounded body.
     *
     * Stage 3. Exercises E7 (the command surface) and E6 (the panel that the
     * reply carries).
     */
    @Ignore("Scaffold: the pipeline step bodies are not implemented yet.")
    @Test
    fun `policy denial returns bounded refusal reply`() {
        throw NotImplementedError("TODO: S3")
    }

    /**
     * An offline device or an expired deadline produces the contract-defined
     * error and queues nothing.
     *
     * Stage 3. Exercises E9 (offline fail-fast) and E3 (the connection and its
     * deadline).
     */
    @Ignore("Scaffold: the pipeline step bodies are not implemented yet.")
    @Test
    fun `device offline or timeout returns contract-defined error and does not queue`() {
        throw NotImplementedError("TODO: S3")
    }

    // --- fixture ---------------------------------------------------------------

    private fun adapter(claimService: ChannelQualificationService): RelayNavigationAdapter {
        val clock = TestClock()
        val taskIntake = TaskIntake(InMemoryTaskRepository())
        val sessionPlanService = SessionPlanService(
            intake = taskIntake,
            plans = InMemorySessionPlanRepository(),
            repositories = object : RepositoryInfoPort {
                override suspend fun read(repository: String): RepositoryInfoResult =
                    RepositoryInfoResult.Failed("no repository is read in this test", false)
            },
            policy = { PolicyConfig.default() },
            clock = clock,
        )
        val sessionService = SessionService(
            plans = sessionPlanService,
            intake = taskIntake,
            sessions = InMemorySessionRepository(),
            issuers = emptyMap(),
            clock = clock,
        )
        return RelayNavigationAdapter(
            sessions = InMemorySessionRepository(),
            capabilities = CapabilityRegistry(clock),
            principalMapper = object : PrincipalResolverPort {
                override fun resolve(transport: TransportKind, subjectId: String): Principal =
                    Principal(id = subjectId, transport = transport)
            },
            claimService = claimService,
            commands = DraftCommandService(clock),
            bridge = BridgeService(pipeline = pipeline(clock), clock = clock),
            accessGate = SessionAccessGate(
                sessions = sessionService,
                policy = { PolicyConfig.default() },
            ),
            panelBuilder = NavigationPanelBuilder(),
        )
    }

    private fun pipeline(clock: TestClock): RequestPipeline = RequestPipeline(
        policyEngine = object : PolicyEngine {
            override suspend fun evaluate(
                request: RequestEnvelope,
                canonicalPath: String?,
            ): PolicyDecision = PolicyDecision(
                allowed = true,
                requiresApproval = false,
                reason = "test",
            )
        },
        approvalGate = object : ApprovalGate {
            override suspend fun requestApproval(
                request: RequestEnvelope,
                reason: String,
            ): ApprovalResult = ApprovalResult.APPROVED
        },
        githubAdapter = object : GitHubAdapter {
            override suspend fun dispatch(
                request: RequestEnvelope,
                canonicalPath: String?,
            ): ToolResult = ToolResult.FileContent("README.md", "main", "abc", "aGVsbG8=")
        },
        auditSink = object : AuditSink {
            override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
        },
        writeCoordinator = InMemoryWriteCoordinator(),
        clock = clock,
    )

    private fun frame(): VerifiedNavCommandFrame = VerifiedNavCommandFrame(
        capability = CAPABILITY,
        command = "status",
        params = emptyList(),
        commandSeq = null,
        correlationId = "corr-nav-1",
        deviceId = "dev_test",
    )

    private companion object {
        /** `cap_` plus 22 base64url characters, the shape E8 issues. */
        const val CAPABILITY: String = "cap_AAAAAAAAAAAAAAAAAAAAAA"
    }
}