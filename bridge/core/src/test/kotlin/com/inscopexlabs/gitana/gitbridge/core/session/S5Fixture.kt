package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolArguments
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngineImpl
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
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertTrue

internal const val REPO = "example-org/sandbox"
internal const val BRANCH = "agent/task-s5"
internal const val DIRECTORY = "tasks/task-s5"
private const val TASK_ID = "task-s5"

/** The transport kind a request on [this] path carries. */
internal val PlanChannel.transport: TransportKind
    get() = if (this == PlanChannel.LOCAL) TransportKind.LOCALHOST else TransportKind.RELAY

/**
 * The real S1, S2, S4 and S5 objects over fakes for the repository, the relay issuer, GitHub and
 * the operator's approval.
 */
internal class S5Fixture(
    private val channel: PlanChannel,
    private val relaySecret: String = "relay-capability",
    scope: CoroutineScope? = null,
) {
    val clock = TestClock(1_000_000L)

    var policy: PolicyConfig = PolicyConfig.default().withChanges(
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
                relaySecret,
                "https://relay.invalid/session",
                // A relay link lapses long before its session does (XGN-29).
                minOf(sessionExpiresAtMillis, clock.nowMillis() + CapabilityRegistry.DEFAULT_LIFETIME_MILLIS),
            ),
        )
    }

    val repository = InMemorySessionRepository()

    val sessions = SessionService(
        plans = plans,
        intake = intake,
        sessions = repository,
        issuers = mapOf(PlanChannel.LOCAL to LocalBearerIssuer(), PlanChannel.RELAY to relayIssuer),
        clock = clock,
    )

    val gate = SessionAccessGate(sessions) { policy }

    /** What GitHub was asked to do. */
    val dispatched = mutableListOf<RequestEnvelope>()

    /** The reasons shown to the operator, one for each approval asked for. */
    val approvals = mutableListOf<String>()

    var onApproval: suspend () -> ApprovalResult = { ApprovalResult.APPROVED }
    var onDispatch: suspend (RequestEnvelope) -> ToolResult = { resultFor(it) }

    val service = BridgeService(
        pipeline = RequestPipeline(
            policyEngine = PolicyEngineImpl({ policy }),
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult {
                    approvals += reason
                    return onApproval()
                }
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    dispatched += request
                    return onDispatch(request)
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        ),
        clock = clock,
        scope = scope,
    )

    /** A session the operator has approved, bootstrapped (stood in for by its receipt) and paired. */
    suspend fun open(maxMutations: Int = PlanLimits.MAX_MUTATIONS, pair: Boolean = true): OpenSession {
        val task = intake.submit(GeneralTaskContract(taskCore()))
        assertTrue("$task", task is TaskIntakeResult.Accepted)
        val drafted = plans.draft(
            TASK_ID,
            PlanOptions(
                readablePaths = listOf(DIRECTORY, "docs/guide"),
                limits = PlanLimits(maxMutations = maxMutations),
                channel = channel,
            ),
        )
        assertTrue("$drafted", drafted is SessionPlanResult.Drafted)
        val approved = plans.approve(TASK_ID, (drafted as SessionPlanResult.Drafted).plan.digest)
        assertTrue("$approved", approved is SessionPlanResult.Approved)
        val receipt = BootstrapReceipt((approved as SessionPlanResult.Approved).plan, "a".repeat(40), "b".repeat(40))
        val created = sessions.create(receipt)
        assertTrue("$created", created is SessionResult.Created)
        created as SessionResult.Created
        if (pair) {
            val paired = sessions.confirmPairing(created.session.id)
            assertTrue("$paired", paired is SessionResult.Updated)
        }
        return OpenSession(created.session.id, created.credential.secret)
    }

    fun guard(secret: String): RequestGuard {
        val access = gate.authenticate(secret, channel)
        assertTrue("$access", access is AgentAccess.Granted)
        return (access as AgentAccess.Granted).guard
    }

    fun request(
        id: String,
        arguments: ToolArguments,
        transport: TransportKind = channel.transport,
    ) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = clock.nowMillis(),
        expiresAtMillis = clock.nowMillis() + 60_000,
        principal = Principal("agent", transport),
        operation = when (arguments) {
            is ListBranchesArgs -> ToolOperation.LIST_BRANCHES
            is CreateBranchArgs -> ToolOperation.CREATE_BRANCH
            is ReadFileArgs -> ToolOperation.READ_FILE
            is WriteFileArgs -> ToolOperation.WRITE_FILE
            is DeleteFileArgs -> ToolOperation.DELETE_FILE
            is CreatePullRequestArgs -> ToolOperation.CREATE_PULL_REQUEST
        },
        arguments = arguments,
    )

    private fun resultFor(request: RequestEnvelope): ToolResult = when (val args = request.arguments) {
        is ListBranchesArgs -> ToolResult.BranchList(listOf("main", BRANCH, "agent/other"), hasMore = true)
        is ReadFileArgs -> ToolResult.FileContent(args.path, args.ref, "c".repeat(40), "text")
        is WriteFileArgs -> ToolResult.FileWritten(args.path, "d".repeat(40))
        is CreatePullRequestArgs -> ToolResult.PullRequestCreated(1, "https://github.invalid/pr/1")
        is CreateBranchArgs, is DeleteFileArgs -> error("An agent never dispatches ${request.operation}")
    }

    private fun taskCore() = TaskCore(
        taskId = TASK_ID,
        boundary = TaskBoundary.Repository(REPO),
        createdBy = "operator",
        createdAtMillis = 1L,
        title = "Gate test",
        objective = "Exercise the access gate",
        deliverables = listOf(TaskDeliverable("d1", "A note", "markdown")),
        acceptance = listOf(AcceptanceCriterion("a1", "Reviewed", Verification.HumanReview("owner"))),
        authority = TaskAuthority(allowedOperations = ToolOperation.entries.map { it.wireName }.toSet()),
    )
}

internal class OpenSession(val id: String, val secret: String)

internal fun read(path: String = "$DIRECTORY/TASK.md", ref: String = BRANCH, repo: String = REPO) =
    ReadFileArgs(repo, path, ref)

internal fun write(path: String = "$DIRECTORY/note.md", branch: String = BRANCH) =
    WriteFileArgs(REPO, path, "text", branch, "Add note")

internal fun pullRequest(head: String = BRANCH, base: String = "main") =
    CreatePullRequestArgs(REPO, head, base, "Task result")
