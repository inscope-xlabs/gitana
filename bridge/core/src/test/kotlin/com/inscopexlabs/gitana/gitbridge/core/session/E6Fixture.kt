package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialIssue
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfo
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredential
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredentialIssuer
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import com.inscopexlabs.gitana.task.contract.AcceptanceCriterion
import com.inscopexlabs.gitana.task.contract.GeneralTaskContract
import com.inscopexlabs.gitana.task.contract.TaskAuthority
import com.inscopexlabs.gitana.task.contract.TaskBoundary
import com.inscopexlabs.gitana.task.contract.TaskCore
import com.inscopexlabs.gitana.task.contract.TaskDeliverable
import com.inscopexlabs.gitana.task.contract.Verification
import org.junit.Assert.assertTrue
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal class CapturingLogger {
    val lines = CopyOnWriteArrayList<String>()
    val sink: (String) -> Unit = { line -> lines += line }
}

internal class RecordingSecureRandom(
    private val scriptedInts: List<Int> = emptyList(),
) : SecureRandom() {
    val nextIntCalls = AtomicInteger(0)
    val lastBound = AtomicInteger(0)

    override fun nextInt(bound: Int): Int {
        lastBound.set(bound)
        val idx = nextIntCalls.getAndIncrement()
        return if (idx < scriptedInts.size) {
            scriptedInts[idx]
        } else {
            super.nextInt(bound)
        }
    }
}

internal data class EmittedCommandTemplate(
    val node: SurfaceNode,
    val command: String,
    val rawQuery: String,
    val paramKeys: Set<String>,
    val params: Map<String, String>,
)

internal class E6SessionHarness(
    initialNowMillis: Long = 1_000_000L,
    scriptedRandomInts: List<Int> = emptyList(),
    val challengeTtlMillis: Long = SessionService.DEFAULT_PAIRING_CHALLENGE_TTL_MILLIS,
    val maxPairingAttempts: Int = SessionService.DEFAULT_MAX_PAIRING_ATTEMPTS,
) {
    val clock = TestClock(initialNowMillis)
    val logger = CapturingLogger()
    val secureRandom = RecordingSecureRandom(scriptedRandomInts)
    val repository = InMemorySessionRepository()
    val alerts = CopyOnWriteArrayList<PairingAlert>()
    val endedSessions = CopyOnWriteArrayList<Session>()

    private var policy: PolicyConfig = PolicyConfig.default().withChanges(
        repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry(REPO))),
    )

    private val intake = TaskIntake(InMemoryTaskRepository())
    private val plans = SessionPlanService(
        intake = intake,
        plans = InMemorySessionPlanRepository(),
        repositories = object : RepositoryInfoPort {
            override suspend fun read(repository: String): RepositoryInfoResult =
                RepositoryInfoResult.Found(RepositoryInfo(REPO, isPrivate = true, defaultBranch = "main"))
        },
        policy = { policy },
        clock = clock,
    )

    private val relayIssuer = object : SessionCredentialIssuer {
        override fun issue(sessionExpiresAtMillis: Long): CredentialIssue = CredentialIssue.Issued(
            SessionCredential(
                secret = "cap_E6RelayCapabilityToken12",
                handover = "https://relay.invalid/session",
                expiresAtMillis = sessionExpiresAtMillis,
            ),
        )
    }

    val sessions = SessionService(
        plans = plans,
        intake = intake,
        sessions = repository,
        issuers = mapOf(PlanChannel.LOCAL to LocalBearerIssuer(), PlanChannel.RELAY to relayIssuer),
        clock = clock,
        challengeRandom = secureRandom,
        challengeTtlMillis = challengeTtlMillis,
        maxPairingAttempts = maxPairingAttempts,
        logger = logger.sink,
    ).apply {
        addPairingAlertListener { alerts += it }
        addEndListener(object : SessionEndListener {
            override fun sessionEnded(session: Session) {
                endedSessions += session
            }
        })
    }

    val panelBuilder = NavigationPanelBuilder(
        clock = clock,
        logger = logger.sink,
    )

    val draftCommands = DraftCommandService(
        clock = clock,
        agentContentEnabled = { true },
    )

    suspend fun createAwaitingSession(
        taskId: String = "task-e6-${clock.nowMillis()}",
        channel: PlanChannel = PlanChannel.RELAY,
        lifetimeSeconds: Long = 3_600L,
        operations: Set<ToolOperation> = setOf(
            ToolOperation.LIST_BRANCHES,
            ToolOperation.READ_FILE,
            ToolOperation.WRITE_FILE,
            ToolOperation.CREATE_PULL_REQUEST,
        ),
    ): SessionResult.Created {
        val core = TaskCore(
            taskId = taskId,
            boundary = TaskBoundary.Repository(REPO),
            createdBy = "operator",
            createdAtMillis = 1L,
            title = "E6 pairing task",
            objective = "Exercise surface map and pairing",
            deliverables = listOf(TaskDeliverable("d1", "A note", "markdown")),
            acceptance = listOf(AcceptanceCriterion("a1", "Reviewed", Verification.HumanReview("owner"))),
            authority = TaskAuthority(allowedOperations = operations.map { it.wireName }.toSet()),
        )
        val submitted = intake.submit(GeneralTaskContract(core))
        assertTrue("Expected Accepted task, got $submitted", submitted is TaskIntakeResult.Accepted)
        val drafted = plans.draft(
            taskId,
            PlanOptions(
                readablePaths = listOf(DIRECTORY, "docs/guide"),
                operations = operations,
                lifetimeSeconds = lifetimeSeconds,
                channel = channel,
            ),
        )
        assertTrue("Expected Drafted plan, got $drafted", drafted is SessionPlanResult.Drafted)
        val approved = plans.approve(taskId, (drafted as SessionPlanResult.Drafted).plan.digest)
        assertTrue("Expected Approved plan, got $approved", approved is SessionPlanResult.Approved)
        val receipt = BootstrapReceipt(
            plan = (approved as SessionPlanResult.Approved).plan,
            baseSha = "a".repeat(40),
            taskCommitSha = "b".repeat(40),
        )
        val created = sessions.create(receipt)
        assertTrue("Expected Created session, got $created", created is SessionResult.Created)
        return created as SessionResult.Created
    }

    fun fakeSessionRecord(
        sessionId: String = "ses_e6_fake",
        state: SessionState = SessionState.AWAITING_PIN,
        challenge: String? = "042719",
        createdAtMillis: Long = clock.nowMillis(),
        expiresAtMillis: Long = clock.nowMillis() + 3_600_000L,
        challengeExpiresAtMillis: Long = clock.nowMillis() + challengeTtlMillis,
        attemptsUsed: Int = 0,
        invalidated: Boolean = false,
        operations: Set<ToolOperation> = setOf(ToolOperation.READ_FILE, ToolOperation.WRITE_FILE),
    ): SessionRecord {
        val plan = SessionPlan(
            taskId = "task-e6-fake",
            taskRevision = 1,
            repository = REPO,
            baseBranch = "main",
            slug = "task-e6-fake",
            operations = operations,
            readablePaths = listOf(DIRECTORY),
            steps = operations.map { PlanStep(it) },
            limits = PlanLimits(),
            lifetimeSeconds = 3_600L,
            channel = PlanChannel.RELAY,
        )
        val grant = SessionGrant(BootstrapReceipt(plan, "a".repeat(40), "b".repeat(40)))
        val session = Session(
            id = sessionId,
            grant = grant,
            state = state,
            createdAtMillis = createdAtMillis,
            expiresAtMillis = expiresAtMillis,
            latestExpiryMillis = expiresAtMillis,
        )
        return SessionRecord(
            session = session,
            credentialHash = null,
            credentialExpiresAtMillis = expiresAtMillis,
            mutationsUsed = 0,
            pairingChallenge = challenge,
            challengeIssuedAtMillis = createdAtMillis,
            challengeExpiresAtMillis = challengeExpiresAtMillis,
            challengeAttemptsUsed = attemptsUsed,
            challengeInvalidated = invalidated,
        )
    }

    fun fakeCommandTemplateRegistry(nextSeq: Int = 1): List<EmittedCommandTemplate> {
        val out = mutableListOf<EmittedCommandTemplate>()
        val lockedSession = fakeSessionRecord(state = SessionState.AWAITING_PIN).session
        val activeSession = fakeSessionRecord(state = SessionState.ACTIVE, challenge = null).session
        val nodeRequests = listOf(
            lockedSession to SurfaceNode.LOCKED,
            activeSession to SurfaceNode.HUB,
            activeSession to SurfaceNode.DRAFT,
            activeSession to SurfaceNode.PREVIEW,
            activeSession to SurfaceNode.APPROVAL,
            activeSession to SurfaceNode.RESULT,
            activeSession to SurfaceNode.WAIT,
        )
        for ((session, node) in nodeRequests) {
            val res = panelBuilder.build(session = session, node = node, nextSeq = nextSeq)
            assertTrue("Expected panel build for $node, got $res", res is PanelBuildResult.Built)
            val panel = (res as PanelBuildResult.Built).panel
            panel.lines().forEach { line ->
                val idx = line.indexOf("&cmd=")
                if (idx >= 0) {
                    val rawQuery = line.substring(idx).trim()
                    val params = rawQuery.split('&')
                        .filter { it.isNotEmpty() }
                        .associate { pair ->
                            val eq = pair.indexOf('=')
                            if (eq > 0) pair.substring(0, eq) to pair.substring(eq + 1) else pair to ""
                        }
                    val cmd = params["cmd"] ?: error("Missing cmd in $rawQuery")
                    out += EmittedCommandTemplate(
                        node = node,
                        command = cmd,
                        rawQuery = rawQuery,
                        paramKeys = params.keys,
                        params = params,
                    )
                }
            }
        }
        return out
    }

    companion object {
        val MUTATION_COMMANDS = setOf("new", "set", "append", "replace", "unset", "commit", "cancel")
    }
}
