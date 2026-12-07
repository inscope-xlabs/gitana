package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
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
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertTrue
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

internal data class ParsedCapability(
    val prefix: String,
    val suffix: String,
    val decodedBytes: ByteArray,
)

internal class DispatchSpy {
    val count = AtomicInteger(0)
    val calls = CopyOnWriteArrayList<String>()

    fun record(label: String): Int {
        calls += label
        return count.incrementAndGet()
    }
}

internal class RecordingAlertPort : OperatorAlertPort {
    val alerts = CopyOnWriteArrayList<CapabilityReuseAlert>()
    val count: Int get() = alerts.size

    override fun notifyLinkReuse(alert: CapabilityReuseAlert) {
        alerts += alert
    }
}

internal class RecordingSecureRandomBytes : SecureRandom() {
    val nextBytesCalls = AtomicInteger(0)
    val requestedByteLengths = CopyOnWriteArrayList<Int>()

    override fun nextBytes(bytes: ByteArray) {
        nextBytesCalls.incrementAndGet()
        requestedByteLengths += bytes.size
        super.nextBytes(bytes)
    }
}

internal object E8Fixture {
    const val DEFAULT_NODE = "HUB"
    const val DEFAULT_GRANT_DIGEST = "grant_digest_e8_0001"
    const val BASE64URL_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    const val LINK_BASE = "https://relay.test/gitana/nav/v1/s?t="
    const val FIRST_LINK = "cap_E8FirstLinkToken000001"

    val DEFAULT_COMMANDS = setOf("new", "set", "append", "replace", "unset", "preview", "show", "commit", "cancel", "status")

    fun newRegistryUnderTest(
        clock: ClockPort = TestClock(1_000_000L),
        lifetimeMillis: Long = CapabilityRegistry.DEFAULT_LIFETIME_MILLIS,
        idempotencyWindowMillis: Long = CapabilityRegistry.DEFAULT_IDEMPOTENCY_WINDOW_MILLIS,
        random: SecureRandom = SecureRandom(),
        maxEntries: Int = CapabilityRegistry.DEFAULT_MAX_ENTRIES,
        maxCachedReplyBytes: Int = CapabilityRegistry.DEFAULT_MAX_CACHED_REPLY_BYTES,
        logger: (String) -> Unit = {},
    ): CapabilityRegistry = CapabilityRegistry(
        clock = clock,
        lifetimeMillis = lifetimeMillis,
        idempotencyWindowMillis = idempotencyWindowMillis,
        random = random,
        maxEntries = maxEntries,
        maxCachedReplyBytes = maxCachedReplyBytes,
        logger = logger,
    )

    fun capabilityBytes(value: String): ParsedCapability {
        require(value.startsWith("cap_") && value.length == 26) { "Invalid capability format: $value" }
        val suffix = value.substring(4)
        require(suffix.all { it in BASE64URL_ALPHABET }) { "Invalid base64url chars in capability suffix" }
        val decoded = Base64.getUrlDecoder().decode(suffix)
        return ParsedCapability(prefix = "cap_", suffix = suffix, decodedBytes = decoded)
    }

    fun retryFingerprint(
        method: String = "GET",
        path: String = "/gitana/nav/v1/s",
        rawQuery: String = "cmd=new&op=read_file&seq=1",
    ): String = CapabilityRegistry.canonicalFingerprint(method, path, rawQuery)

    fun fakeGrant(digestSuffix: String = "g1"): SessionGrant {
        val plan = SessionPlan(
            taskId = "task-e8-$digestSuffix",
            taskRevision = 1,
            repository = REPO,
            baseBranch = "main",
            slug = "task-e8-$digestSuffix",
            operations = setOf(
                ToolOperation.LIST_BRANCHES,
                ToolOperation.READ_FILE,
                ToolOperation.WRITE_FILE,
                ToolOperation.CREATE_PULL_REQUEST,
            ),
            readablePaths = listOf(DIRECTORY),
            steps = listOf(PlanStep(ToolOperation.READ_FILE)),
            limits = PlanLimits(),
            lifetimeSeconds = 3_600L,
            channel = PlanChannel.RELAY,
        )
        return SessionGrant(BootstrapReceipt(plan, "a".repeat(40), "b".repeat(40)))
    }

    fun fakeSession(
        sessionId: String = "ses_e8_1",
        grant: SessionGrant = fakeGrant(),
        state: SessionState = SessionState.ACTIVE,
        createdAtMillis: Long = 1_000_000L,
        expiresAtMillis: Long = 4_600_000L,
    ): Session = Session(
        id = sessionId,
        grant = grant,
        state = state,
        createdAtMillis = createdAtMillis,
        expiresAtMillis = expiresAtMillis,
        latestExpiryMillis = expiresAtMillis,
    )
}

/**
 * Full E8 core wiring harness connecting real [SessionService], [SessionPlanService],
 * [CapabilityRegistry], [DraftCommandService], [CapabilityRevokeListener], [DraftDropListener],
 * and [RelayNavigationAdapter] with recording alert/log/route spies.
 */
internal class E8LifecycleHarness(
    scope: CoroutineScope,
    initialNowMillis: Long = 1_000_000L,
    initialRelaySecret: String = E8Fixture.FIRST_LINK,
) {
    val clock = TestClock(initialNowMillis)
    val logger = CapturingLogger()
    val alerts = RecordingAlertPort()
    val policy: PolicyConfig = PolicyConfig.default().withChanges(
        repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry(REPO))),
    )
    val taskRepo = InMemoryTaskRepository()
    val intake = TaskIntake(taskRepo)
    val planRepo = InMemorySessionPlanRepository()
    val plans = SessionPlanService(
        intake = intake,
        plans = planRepo,
        repositories = object : RepositoryInfoPort {
            override suspend fun read(repository: String): RepositoryInfoResult =
                RepositoryInfoResult.Found(RepositoryInfo(REPO, isPrivate = true, defaultBranch = "main"))
        },
        policy = { policy },
        clock = clock,
    )
    val sessionRepo = InMemorySessionRepository()
    var nextRelaySecret = initialRelaySecret
    private val relayIssuer = object : SessionCredentialIssuer {
        override fun issue(sessionExpiresAtMillis: Long): CredentialIssue = CredentialIssue.Issued(
            SessionCredential(
                secret = nextRelaySecret,
                handover = "https://relay.invalid/session",
                expiresAtMillis = minOf(sessionExpiresAtMillis, clock.nowMillis() + CapabilityRegistry.DEFAULT_LIFETIME_MILLIS),
            ),
        )
    }
    val sessions = SessionService(
        plans = plans,
        intake = intake,
        sessions = sessionRepo,
        issuers = mapOf(PlanChannel.LOCAL to LocalBearerIssuer(), PlanChannel.RELAY to relayIssuer),
        clock = clock,
        logger = logger.sink,
    )
    val capabilities = CapabilityRegistry(clock = clock, logger = logger.sink)
    val commands = DraftCommandService(clock = clock, agentContentEnabled = { true })
    val gate = SessionAccessGate(sessions) { policy }
    val s5 = S5Fixture(PlanChannel.RELAY, relaySecret = initialRelaySecret, scope = scope)
    val registeredRoutes = CopyOnWriteArrayList<String>()

    val adapter = RelayNavigationAdapter(
        sessions = sessions,
        gate = gate,
        capabilities = capabilities,
        commands = commands,
        bridge = s5.service,
        routes = CapabilityRoutePort { capability, _ ->
            registeredRoutes += capability
            true
        },
        linkBase = { E8Fixture.LINK_BASE },
        clock = clock,
        alerts = alerts,
        logger = logger.sink,
    )

    init {
        sessions.addEndListener(DraftDropListener(commands))
        sessions.addEndListener(CapabilityRevokeListener(capabilities))
        sessions.addEndListener(adapter)
        plans.addPlanChangeListener { _, invalidatedDigest ->
            if (invalidatedDigest != null) {
                capabilities.invalidateGrant(invalidatedDigest)
            }
        }
    }

    suspend fun openActiveSession(taskId: String = "task-e8"): Pair<Session, String> {
        val core = TaskCore(
            taskId = taskId,
            boundary = TaskBoundary.Repository(REPO),
            createdBy = "operator",
            createdAtMillis = 1L,
            title = "E8 test task",
            objective = "Exercise E8 lifecycle and reuse suspension",
            deliverables = listOf(TaskDeliverable("d1", "Artifact", "markdown")),
            acceptance = listOf(AcceptanceCriterion("a1", "Verified", Verification.HumanReview("owner"))),
            authority = TaskAuthority(
                allowedOperations = setOf(
                    ToolOperation.LIST_BRANCHES.wireName,
                    ToolOperation.READ_FILE.wireName,
                    ToolOperation.WRITE_FILE.wireName,
                ),
            ),
        )
        assertTrue(intake.submit(GeneralTaskContract(core)) is TaskIntakeResult.Accepted)
        val drafted = plans.draft(
            taskId,
            PlanOptions(
                readablePaths = listOf(DIRECTORY),
                operations = setOf(ToolOperation.LIST_BRANCHES, ToolOperation.READ_FILE, ToolOperation.WRITE_FILE),
                lifetimeSeconds = 3_600L,
                channel = PlanChannel.RELAY,
            ),
        ) as SessionPlanResult.Drafted
        assertTrue(plans.approve(taskId, drafted.plan.digest) is SessionPlanResult.Approved)
        val receipt = BootstrapReceipt(drafted.plan, "a".repeat(40), "b".repeat(40))
        val created = sessions.create(receipt) as SessionResult.Created
        val confirmed = sessions.confirmPairing(created.session.id) as SessionResult.Updated
        return confirmed.session to created.credential.secret
    }

    suspend fun send(
        capability: String,
        command: String?,
        vararg params: Pair<String, String>,
        seq: Int? = if (command == null || command == "status") null else 1,
    ): NavAnswer = adapter.handle(
        NavDelivery(
            capability = capability,
            command = command,
            params = params.map { NavDeliveryParam(it.first, it.second) },
            commandSeq = seq?.toLong(),
        ),
    )

    fun extractNextLink(answer: NavAnswer): String? =
        Regex("base = \\Q${E8Fixture.LINK_BASE}\\E(cap_[A-Za-z0-9_-]{22})").find(answer.body)?.groupValues?.get(1)
}
