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
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.BootstrapReadPort
import com.inscopexlabs.gitana.gitbridge.core.ports.BranchHeadRead
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitChange
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitRead
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialIssue
import com.inscopexlabs.gitana.gitbridge.core.ports.PathRead
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfo
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredential
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredentialIssuer
import com.inscopexlabs.gitana.gitbridge.core.session.BootstrapResult
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelTier
import com.inscopexlabs.gitana.gitbridge.core.session.CommandRejection
import com.inscopexlabs.gitana.gitbridge.core.session.CommandResult
import com.inscopexlabs.gitana.gitbridge.core.session.DraftCommandService
import com.inscopexlabs.gitana.gitbridge.core.session.DraftDropListener
import com.inscopexlabs.gitana.gitbridge.core.session.DraftState
import com.inscopexlabs.gitana.gitbridge.core.session.InMemorySessionPlanRepository
import com.inscopexlabs.gitana.gitbridge.core.session.InMemorySessionRepository
import com.inscopexlabs.gitana.gitbridge.core.session.InMemoryTaskRepository
import com.inscopexlabs.gitana.gitbridge.core.session.LocalBearerIssuer
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel
import com.inscopexlabs.gitana.gitbridge.core.session.PlanOptions
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeObservation
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeResult
import com.inscopexlabs.gitana.gitbridge.core.session.Session
import com.inscopexlabs.gitana.gitbridge.core.session.SessionBootstrapper
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanRepository
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanResult
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanService
import com.inscopexlabs.gitana.gitbridge.core.session.SessionResult
import com.inscopexlabs.gitana.gitbridge.core.session.SessionService
import com.inscopexlabs.gitana.gitbridge.core.session.TaskIntake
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * E7 — Fail-closed composition: E9 qualification gate wired in BridgeGraph,
 * session termination drops uncommitted drafts, committed requests survive
 * session termination (B lifecycle), and no command cancels a committed request.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class DraftCommandServiceCompositionTest {

    private fun clearPersistedStorage(context: Context) {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        AndroidPolicySnapshotStore.storageFile(context).delete()
    }

    private fun newGraph(context: Context): BridgeGraph = BridgeGraph(
        context = context,
        repositoryInfoPort = object : RepositoryInfoPort {
            override suspend fun read(repository: String): RepositoryInfoResult =
                RepositoryInfoResult.Found(RepositoryInfo("example-org/sandbox", isPrivate = true, defaultBranch = "main"))
        },
    )

    private fun tierAProbes() = listOf(
        ProbeObservation("PRB-01", ProbeResult.PASS),
        ProbeObservation("PRB-03", ProbeResult.PASS),
        ProbeObservation("PRB-11", ProbeResult.FAIL),
    )

    private fun tierBProbes() = listOf(
        ProbeObservation("PRB-01", ProbeResult.PASS),
        ProbeObservation("PRB-03", ProbeResult.PASS),
        ProbeObservation("PRB-11", ProbeResult.PASS),
        ProbeObservation("PRB-04", ProbeResult.FAIL),
    )

    private fun tierCProbes(implementationQualified: Boolean = true): List<ProbeObservation> {
        val appProbes = listOf("PRB-01", "PRB-03", "PRB-04", "PRB-05", "PRB-07", "PRB-09", "PRB-11")
            .map { ProbeObservation(it, ProbeResult.PASS) } +
            listOf(ProbeObservation("PRB-06", ProbeResult.PASS, measured = mapOf("max_url_chars" to "900")))
        val implIds = listOf(
            "PRB-13", "PRB-14", "PRB-15", "PRB-16", "PRB-17", "PRB-18", "PRB-19", "PRB-20",
            "PRB-21", "PRB-22", "PRB-23", "PRB-24", "PRB-25", "PRB-26", "PRB-27", "PRB-28",
        )
        val implProbes = if (implementationQualified) {
            implIds.map { ProbeObservation(it, ProbeResult.PASS) }
        } else {
            implIds.dropLast(1).map { ProbeObservation(it, ProbeResult.PASS) } +
                ProbeObservation(implIds.last(), ProbeResult.FAIL)
        }
        return appProbes + implProbes
    }

    private suspend fun createActiveSession(
        intake: TaskIntake,
        planRepo: SessionPlanRepository,
        sessionService: SessionService,
        policy: () -> PolicyConfig,
        clock: ClockPort,
        taskId: String,
        lifetimeSeconds: Long = 3_600L,
        operations: Set<ToolOperation> = setOf(
            ToolOperation.READ_FILE,
            ToolOperation.WRITE_FILE,
            ToolOperation.CREATE_PULL_REQUEST,
        ),
    ): Session {
        val core = TaskCore(
            taskId = taskId,
            boundary = TaskBoundary.Repository("example-org/sandbox"),
            createdBy = "operator",
            createdAtMillis = 1L,
            title = "E7 real session",
            objective = "Exercise BridgeGraph session and draft lifecycle",
            deliverables = listOf(TaskDeliverable("d1", "Deliverable", "markdown")),
            acceptance = listOf(AcceptanceCriterion("a1", "Reviewed", Verification.HumanReview("owner"))),
            authority = TaskAuthority(allowedOperations = operations.map { it.wireName }.toSet()),
        )
        val taskResult = intake.submit(GeneralTaskContract(core))
        assertTrue(taskResult is TaskIntakeResult.Accepted)

        val planService = SessionPlanService(
            intake = intake,
            plans = planRepo,
            repositories = object : RepositoryInfoPort {
                override suspend fun read(repository: String): RepositoryInfoResult =
                    RepositoryInfoResult.Found(RepositoryInfo("example-org/sandbox", isPrivate = true, defaultBranch = "main"))
            },
            policy = policy,
            clock = clock,
        )
        val drafted = planService.draft(
            taskId,
            PlanOptions(
                readablePaths = listOf("tasks/$taskId"),
                operations = operations,
                lifetimeSeconds = lifetimeSeconds,
                channel = PlanChannel.LOCAL,
            ),
        ) as SessionPlanResult.Drafted
        val approved = planService.approve(taskId, drafted.plan.digest) as SessionPlanResult.Approved

        val baseSha = "a".repeat(40)
        val headSha = "b".repeat(40)
        var branchCreated = false
        var writtenTaskFile: String? = null
        val bootstrapper = SessionBootstrapper(
            plans = planService,
            intake = intake,
            reads = object : BootstrapReadPort {
                override suspend fun branchHead(repository: String, branch: String): BranchHeadRead =
                    when (branch) {
                        "main" -> BranchHeadRead.Found(baseSha)
                        approved.plan.taskBranch -> when {
                            writtenTaskFile != null -> BranchHeadRead.Found(headSha)
                            branchCreated -> BranchHeadRead.Found(baseSha)
                            else -> BranchHeadRead.Missing
                        }
                        else -> BranchHeadRead.Missing
                    }

                override suspend fun commit(repository: String, sha: String): CommitRead =
                    CommitRead.Found(
                        parents = listOf(baseSha),
                        changes = listOf(CommitChange("tasks/$taskId/TASK.md", "added")),
                    )

                override suspend fun path(repository: String, path: String, sha: String): PathRead =
                    when {
                        sha == baseSha -> PathRead.Missing
                        sha == headSha && path == "tasks/$taskId/TASK.md" && writtenTaskFile != null ->
                            PathRead.File(writtenTaskFile!!)
                        else -> PathRead.Missing
                    }
            },
            github = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult =
                    when (request.operation) {
                        ToolOperation.CREATE_BRANCH -> {
                            branchCreated = true
                            ToolResult.BranchCreated(approved.plan.taskBranch, baseSha)
                        }
                        ToolOperation.WRITE_FILE -> {
                            val args = request.arguments as WriteFileArgs
                            writtenTaskFile = args.content
                            ToolResult.FileWritten(args.path, headSha)
                        }
                        else -> error("Unexpected bootstrap op ${request.operation}")
                    }
            },
            audit = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writes = InMemoryWriteCoordinator(),
            policy = policy,
            clock = clock,
        )
        val receipt = (bootstrapper.bootstrap(taskId) as BootstrapResult.Completed).receipt
        val created = sessionService.create(receipt) as SessionResult.Created
        return (sessionService.confirmPairing(created.session.id) as SessionResult.Updated).session
    }

    private suspend fun allowSandboxPolicy(graph: BridgeGraph) {
        graph.loadPolicyConfig()
        val allowed = graph.currentPolicyConfig().withChanges(
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
        )
        assertTrue(graph.savePolicyConfig(allowed) is PolicyConfigLoadResult.Ok)
    }

    // ---------------------------------------------------------------
    // E9 gate injection at production composition
    // ---------------------------------------------------------------

    @Test
    fun `production BridgeGraph injects real E9 qualification, not permissive default`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = newGraph(context)
        try {
            allowSandboxPolicy(graph)
            val session = createActiveSession(
                intake = graph.taskIntake,
                planRepo = graph.sessionPlanRepository,
                sessionService = graph.sessionService,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
                taskId = "task-e7-gate",
            )

            // Without E9 qualification, BridgeGraph's DraftCommandService must refuse agent-written content.
            val refused = graph.draftCommandService.handle(
                session,
                command = "new",
                seq = 1,
                op = ToolOperation.WRITE_FILE.wireName,
            )
            assertTrue(refused is CommandResult.Refused)
            assertEquals(ErrorCode.FORBIDDEN, (refused as CommandResult.Refused).errorCode)

            // Reflect the injected gate function and verify it responds dynamically to ChannelQualificationService.
            val gateField = DraftCommandService::class.java.getDeclaredField("agentContentEnabled")
            gateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val injectedGate = gateField.get(graph.draftCommandService) as (String) -> Boolean
            assertFalse(injectedGate(session.id))

            // Bind session to a Tier-C qualified app on BridgeGraph -> gate flips to true.
            val record = graph.channelQualificationService.record("chat-c", "pro", "link", tierCProbes(true))
            assertEquals(ChannelTier.C, record.applicationTier)
            assertTrue(record.agentContentEnabled)
            graph.bindSessionChannel(session.id, "chat-c", "pro", "link")
            assertTrue(injectedGate(session.id))

            val accepted = graph.draftCommandService.handle(
                session,
                command = "new",
                seq = 1,
                op = ToolOperation.WRITE_FILE.wireName,
            )
            assertTrue(accepted is CommandResult.Accepted)
        } finally {
            graph.close()
        }
    }

    @Test
    fun `no production call site constructs DraftCommandService with permissive default`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = newGraph(context)
        try {
            allowSandboxPolicy(graph)
            val session = createActiveSession(
                intake = graph.taskIntake,
                planRepo = graph.sessionPlanRepository,
                sessionService = graph.sessionService,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
                taskId = "task-e7-default",
            )

            // 1. Default constructor on DraftCommandService is itself fail-closed ({ false }).
            val defaultConstructed = DraftCommandService(clock = graph.clock)
            val defaultOutcome = defaultConstructed.handle(
                session,
                command = "new",
                seq = 1,
                op = ToolOperation.WRITE_FILE.wireName,
            )
            assertTrue(defaultOutcome is CommandResult.Refused)
            assertEquals(ErrorCode.FORBIDDEN, (defaultOutcome as CommandResult.Refused).errorCode)

            // 2. Production BridgeGraph provides its own explicit E9 qualification lambda, distinct from the default.
            val gateField = DraftCommandService::class.java.getDeclaredField("agentContentEnabled")
            gateField.isAccessible = true
            val prodGate = gateField.get(graph.draftCommandService)
            val defaultGate = gateField.get(defaultConstructed)
            assertFalse(prodGate::class.java == defaultGate::class.java)
            assertTrue(prodGate::class.java.name.startsWith("com.inscopexlabs.gitana.gitbridge.di.BridgeGraph"))
        } finally {
            graph.close()
        }
    }

    // ---------------------------------------------------------------
    // Agent-content gate fail-closed
    // ---------------------------------------------------------------

    @Test
    fun `agent-written content is refused when E9 qualification is absent`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = newGraph(context)
        try {
            allowSandboxPolicy(graph)
            val session = createActiveSession(
                intake = graph.taskIntake,
                planRepo = graph.sessionPlanRepository,
                sessionService = graph.sessionService,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
                taskId = "task-e7-absent",
            )
            graph.bindSessionChannel(session.id, "unrecorded-app")

            val writeRefused = graph.draftCommandService.handle(
                session,
                command = "new",
                seq = 1,
                op = ToolOperation.WRITE_FILE.wireName,
            )
            assertTrue(writeRefused is CommandResult.Refused)
            assertEquals(ErrorCode.FORBIDDEN, (writeRefused as CommandResult.Refused).errorCode)

            val prRefused = graph.draftCommandService.handle(
                session,
                command = "new",
                seq = 1,
                op = ToolOperation.CREATE_PULL_REQUEST.wireName,
            )
            assertTrue(prRefused is CommandResult.Refused)
            assertEquals(ErrorCode.FORBIDDEN, (prRefused as CommandResult.Refused).errorCode)
        } finally {
            graph.close()
        }
    }

    @Test
    fun `agent-written content is refused when tier C is not reached`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = newGraph(context)
        try {
            allowSandboxPolicy(graph)
            val session = createActiveSession(
                intake = graph.taskIntake,
                planRepo = graph.sessionPlanRepository,
                sessionService = graph.sessionService,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
                taskId = "task-e7-tier-low",
            )
            graph.channelQualificationService.record("app-tier-a", "free", "nav", tierAProbes())
            graph.channelQualificationService.record("app-tier-b", "free", "nav", tierBProbes())
            graph.channelQualificationService.record("app-tier-c-unqual", "free", "nav", tierCProbes(implementationQualified = false))

            listOf("app-tier-a", "app-tier-b", "app-tier-c-unqual").forEach { appId ->
                graph.bindSessionChannel(session.id, appId, "free", "nav")
                val res = graph.draftCommandService.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
                assertTrue("Expected refusal for $appId", res is CommandResult.Refused)
                assertEquals(ErrorCode.FORBIDDEN, (res as CommandResult.Refused).errorCode)
            }
        } finally {
            graph.close()
        }
    }

    @Test
    fun `agent-written content is accepted only when E9 tier C is present`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = newGraph(context)
        try {
            allowSandboxPolicy(graph)
            val session = createActiveSession(
                intake = graph.taskIntake,
                planRepo = graph.sessionPlanRepository,
                sessionService = graph.sessionService,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
                taskId = "task-e7-tier-c",
            )
            val qual = graph.channelQualificationService.record("app-tier-c", "pro", "nav", tierCProbes(implementationQualified = true))
            assertEquals(ChannelTier.C, qual.applicationTier)
            assertTrue(qual.implementationQualified)
            assertTrue(qual.agentContentEnabled)

            graph.bindSessionChannel(session.id, "app-tier-c", "pro", "nav")

            val res = graph.draftCommandService.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
            assertTrue(res is CommandResult.Accepted)
        } finally {
            graph.close()
        }
    }

    // ---------------------------------------------------------------
    // Session termination
    // ---------------------------------------------------------------

    @Test
    fun `session revocation drops uncommitted draft`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = newGraph(context)
        try {
            allowSandboxPolicy(graph)
            val session = createActiveSession(
                intake = graph.taskIntake,
                planRepo = graph.sessionPlanRepository,
                sessionService = graph.sessionService,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
                taskId = "task-e7-revoke",
            )
            graph.channelQualificationService.record("app-c", "pro", "nav", tierCProbes(true))
            graph.bindSessionChannel(session.id, "app-c", "pro", "nav")

            assertTrue(graph.draftCommandService.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName) is CommandResult.Accepted)
            assertTrue(graph.draftCommandService.handle(session, command = "set", seq = 2, field = "path", value = "tasks/task-e7-revoke/note.md") is CommandResult.Accepted)
            assertNotNull(graph.draftCommandService.currentDraft(session.id))

            val revoked = graph.sessionService.revoke(session.id)
            assertTrue(revoked is SessionResult.Updated)
            assertNull(graph.draftCommandService.currentDraft(session.id))
            assertFalse(graph.isAgentContentQualifiedForSession(session.id))
        } finally {
            graph.close()
        }
    }

    @Test
    fun `session expiry drops uncommitted draft`() = runBlocking<Unit> {
        var now = 1_000_000L
        val clock = object : ClockPort {
            override fun nowMillis(): Long = now
        }
        val policyConfig = PolicyConfig.default().withChanges(
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
        )
        val intake = TaskIntake(InMemoryTaskRepository())
        val planRepo = InMemorySessionPlanRepository()
        val planService = SessionPlanService(
            intake = intake,
            plans = planRepo,
            repositories = object : RepositoryInfoPort {
                override suspend fun read(repository: String): RepositoryInfoResult =
                    RepositoryInfoResult.Found(RepositoryInfo("example-org/sandbox", true, "main"))
            },
            policy = { policyConfig },
            clock = clock,
        )
        val draftService = DraftCommandService(clock = clock, agentContentEnabled = { true })
        val sessionService = SessionService(
            plans = planService,
            intake = intake,
            sessions = InMemorySessionRepository(),
            issuers = mapOf(
                PlanChannel.LOCAL to LocalBearerIssuer(),
                PlanChannel.RELAY to object : SessionCredentialIssuer {
                    override fun issue(sessionExpiresAtMillis: Long): CredentialIssue =
                        CredentialIssue.Issued(
                            SessionCredential("cap_E7RelayTestToken0001", "https://relay.invalid/s", sessionExpiresAtMillis),
                        )
                },
            ),
            clock = clock,
        ).apply {
            addEndListener(DraftDropListener(draftService))
        }

        val active = createActiveSession(
            intake = intake,
            planRepo = planRepo,
            sessionService = sessionService,
            policy = { policyConfig },
            clock = clock,
            taskId = "task-e7-expiry",
            lifetimeSeconds = 60L,
            operations = setOf(ToolOperation.WRITE_FILE),
        )

        assertTrue(draftService.handle(active, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName) is CommandResult.Accepted)
        assertNotNull(draftService.currentDraft(active.id))

        now += 61_000L
        assertEquals(1, sessionService.expireDue())
        assertNull(draftService.currentDraft(active.id))
    }

    @Test
    fun `committed request survives session termination B lifecycle`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = newGraph(context)
        try {
            allowSandboxPolicy(graph)
            val session = createActiveSession(
                intake = graph.taskIntake,
                planRepo = graph.sessionPlanRepository,
                sessionService = graph.sessionService,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
                taskId = "task-e7-survive",
            )
            val permitGuard = object : RequestGuard {
                override val owner: String = session.id
                override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision = GuardDecision.Permit()
                override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
                override fun filter(result: ToolResult): ToolResult = result
            }
            var trackedRequestId: String? = null
            val service = DraftCommandService(
                clock = graph.clock,
                agentContentEnabled = { graph.isAgentContentQualifiedForSession(it) },
                commitDispatcher = { sess, op, digest, normalizedPath, _ ->
                    val reqId = "req-e7-$digest"
                    trackedRequestId = reqId
                    val req = RequestEnvelope(
                        contractVersion = ContractVersion.CURRENT,
                        requestId = reqId,
                        issuedAtMillis = graph.clock.nowMillis(),
                        expiresAtMillis = graph.clock.nowMillis() + 60_000L,
                        principal = Principal("local-agent", TransportKind.LOCALHOST),
                        operation = op,
                        arguments = ReadFileArgs(sess.grant.repository, normalizedPath!!, sess.grant.baseBranch),
                    )
                    runBlocking { graph.bridgeService.submit(req, permitGuard) }
                    true
                },
            )
            graph.sessionService.addEndListener(DraftDropListener(service))

            assertTrue(service.handle(session, command = "new", seq = 1, op = ToolOperation.READ_FILE.wireName) is CommandResult.Accepted)
            assertTrue(service.handle(session, command = "set", seq = 2, field = "path", value = "tasks/task-e7-survive/README.md") is CommandResult.Accepted)
            val preview = service.handle(session, command = "preview", seq = 3) as CommandResult.Accepted
            val commit = service.handle(session, command = "commit", seq = 3, hash = preview.previewDigest)
            assertTrue(commit is CommandResult.Accepted)

            // End session: draft entry is dropped, but committed request record persists in RoomRequestStore (B lifecycle).
            graph.sessionService.revoke(session.id)
            assertNull(service.currentDraft(session.id))
            val reqId = trackedRequestId!!
            assertNotNull(graph.requestStore.find(reqId))
            val persistedState = graph.bridgeService.getStatus(reqId)
            assertNotNull(persistedState)
            assertNotEquals(RequestState.CANCELLED, persistedState)
            assertNotEquals(RequestState.SUCCEEDED, persistedState)
        } finally {
            graph.close()
        }
    }

    @Test
    fun `no command cancels a committed request`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = newGraph(context)
        try {
            allowSandboxPolicy(graph)
            val session = createActiveSession(
                intake = graph.taskIntake,
                planRepo = graph.sessionPlanRepository,
                sessionService = graph.sessionService,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
                taskId = "task-e7-nocancel",
            )
            graph.channelQualificationService.record("app-c", "pro", "nav", tierCProbes(true))
            graph.bindSessionChannel(session.id, "app-c", "pro", "nav")

            assertTrue(graph.draftCommandService.handle(session, command = "new", seq = 1, op = ToolOperation.READ_FILE.wireName) is CommandResult.Accepted)
            assertTrue(graph.draftCommandService.handle(session, command = "set", seq = 2, field = "path", value = "tasks/task-e7-nocancel/README.md") is CommandResult.Accepted)
            val preview = graph.draftCommandService.handle(session, command = "preview", seq = 3) as CommandResult.Accepted
            val commit = graph.draftCommandService.handle(session, command = "commit", seq = 3, hash = preview.previewDigest)
            assertTrue(commit is CommandResult.Accepted)
            assertEquals(DraftState.COMMITTED, graph.draftCommandService.currentDraft(session.id)?.state)

            val cancelResult = graph.draftCommandService.handle(
                session,
                command = "cancel",
                seq = graph.draftCommandService.nextSeq(session.id),
            )
            assertTrue(cancelResult is CommandResult.Refused)
            assertEquals(CommandRejection.STATE_INVALID, (cancelResult as CommandResult.Refused).kind)
            assertEquals(DraftState.COMMITTED, graph.draftCommandService.currentDraft(session.id)?.state)
        } finally {
            graph.close()
        }
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `E9 gate refusal does not leak draft content or qualification details`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        clearPersistedStorage(context)
        val graph = newGraph(context)
        try {
            allowSandboxPolicy(graph)
            val session = createActiveSession(
                intake = graph.taskIntake,
                planRepo = graph.sessionPlanRepository,
                sessionService = graph.sessionService,
                policy = { graph.currentPolicyConfig() },
                clock = graph.clock,
                taskId = "task-e7-privacy",
            )
            val appId = "secret-chat-app-tierA"
            graph.channelQualificationService.record(appId, "starter", "link", tierAProbes())
            graph.bindSessionChannel(session.id, appId, "starter", "link")

            val refused = graph.draftCommandService.handle(
                session,
                command = "new",
                seq = 1,
                op = ToolOperation.WRITE_FILE.wireName,
            ) as CommandResult.Refused

            assertEquals(ErrorCode.FORBIDDEN, refused.errorCode)
            assertFalse(refused.reason.contains(appId))
            assertFalse(refused.reason.contains("PRB-"))
            assertFalse(refused.reason.contains("Tier", ignoreCase = true))
        } finally {
            graph.close()
        }
    }
}
