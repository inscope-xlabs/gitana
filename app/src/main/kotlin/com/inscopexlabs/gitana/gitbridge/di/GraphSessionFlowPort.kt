package com.inscopexlabs.gitana.gitbridge.di

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.session.BootstrapConflict
import com.inscopexlabs.gitana.gitbridge.core.session.BootstrapReceipt
import com.inscopexlabs.gitana.gitbridge.core.session.BootstrapResult
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel
import com.inscopexlabs.gitana.gitbridge.core.session.PlanLimits
import com.inscopexlabs.gitana.gitbridge.core.session.PlanOptions
import com.inscopexlabs.gitana.gitbridge.core.session.Session
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlan
import com.inscopexlabs.gitana.gitbridge.core.session.SessionPlanResult
import com.inscopexlabs.gitana.gitbridge.core.session.SessionResult
import com.inscopexlabs.gitana.gitbridge.core.session.TaskIntakeResult
import com.inscopexlabs.gitana.gitbridge.relay.RelayConnectionState
import com.inscopexlabs.gitana.gitbridge.ui.session.BootstrapView
import com.inscopexlabs.gitana.gitbridge.ui.session.FlowResult
import com.inscopexlabs.gitana.gitbridge.ui.session.HandoverView
import com.inscopexlabs.gitana.gitbridge.ui.session.PlanView
import com.inscopexlabs.gitana.gitbridge.ui.session.QualifiedChannelRef
import com.inscopexlabs.gitana.gitbridge.ui.session.SessionFlowPort
import com.inscopexlabs.gitana.gitbridge.ui.session.SessionStateView
import com.inscopexlabs.gitana.gitbridge.ui.session.TaskEntry
import com.inscopexlabs.gitana.task.contract.AcceptanceCriterion
import com.inscopexlabs.gitana.task.contract.GeneralTaskContract
import com.inscopexlabs.gitana.task.contract.TaskAuthority
import com.inscopexlabs.gitana.task.contract.TaskBoundary
import com.inscopexlabs.gitana.task.contract.TaskCore
import com.inscopexlabs.gitana.task.contract.TaskDeliverable
import com.inscopexlabs.gitana.task.contract.Verification
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/**
 * The session screens' port, over the graph's task intake, plan service, bootstrapper and session
 * service (plan task F5).
 *
 * Standard 1 – Stage 1: task entry, plan, approval, bootstrap, session start, pairing, pause,
 *                       resume and revoke each reach the real service, and an open session can
 *                       be found again.
 * Standard 1 – Stage 2: it keeps only the bootstrap receipt and per-task draft options between
 *                       task submission and session start.
 * Standard 1 – Stage 3: every refusal becomes a message with no task content, token or capability.
 */
class GraphSessionFlowPort(private val graph: BridgeGraph) : SessionFlowPort {

    private data class StagedTaskPlanConfig(
        val baseBranch: String?,
        val readablePaths: List<String>?,
        val operations: Set<ToolOperation>?,
        val lifetimeSeconds: Long,
    )

    private val receipts = ConcurrentHashMap<String, BootstrapReceipt>()
    private val selectedChannels = ConcurrentHashMap<String, QualifiedChannelRef>()
    private val stagedConfigs = ConcurrentHashMap<String, StagedTaskPlanConfig>()

    override suspend fun submitTask(entry: TaskEntry): FlowResult<String> {
        val now = graph.clock.nowMillis()
        val trimmedId = entry.taskId.trim()
        val customizedOps = entry.allowedOperations != TaskEntry.DEFAULT_OPERATIONS
        val requestedPlanOps = if (customizedOps) {
            entry.allowedOperations.mapNotNull { ToolOperation.fromWireName(it) }.toSet()
        } else {
            null
        }
        val extraReadable = entry.readablePathsRaw
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val lifetimeSeconds = (entry.lifetimeMinutes.coerceIn(5, 120) * 60L)
            .coerceAtMost(PlanLimits.MAX_LIFETIME_SECONDS)

        // TaskAuthority authorizes bootstrap (create_branch + write_file) as well as agent ops;
        // any narrower operator selection is enforced via PlanOptions.operations on the plan.
        val taskAuthorityOps = if (customizedOps) {
            (entry.allowedOperations + BOOTSTRAP_REQUIRED_OPS).toSet()
        } else {
            TaskEntry.DEFAULT_OPERATIONS
        }
        val approvalRequiredOps = taskAuthorityOps.intersect(DEFAULT_APPROVAL_OPS)
        val deliverableTitle = entry.deliverableTitle.trim().ifEmpty { "Pull request" }

        val core = TaskCore(
            taskId = trimmedId,
            boundary = TaskBoundary.Repository(entry.repository.trim()),
            createdBy = "operator",
            createdAtMillis = now,
            title = entry.title.trim(),
            objective = entry.objective.trim(),
            deliverables = listOf(TaskDeliverable("pr", deliverableTitle, "pull_request")),
            acceptance = listOf(
                AcceptanceCriterion("review", "The operator accepts the change.", Verification.HumanReview("operator")),
            ),
            authority = TaskAuthority(
                allowedOperations = taskAuthorityOps,
                approvalRequired = approvalRequiredOps,
                expiresAtMillis = now + TASK_LIFETIME_MILLIS,
            ),
        )
        return when (val result = graph.taskIntake.submit(GeneralTaskContract(core))) {
            is TaskIntakeResult.Accepted -> {
                stagedConfigs[result.task.taskId] = StagedTaskPlanConfig(
                    baseBranch = entry.baseBranch.trim().takeIf { it.isNotEmpty() },
                    readablePaths = if (extraReadable.isEmpty()) null else extraReadable,
                    operations = requestedPlanOps,
                    lifetimeSeconds = lifetimeSeconds,
                )
                FlowResult.Ok(result.task.taskId)
            }
            is TaskIntakeResult.Invalid ->
                FlowResult.Failed(result.issues.joinToString("; ") { "${it.field}: ${it.message}" })
            is TaskIntakeResult.Stale, is TaskIntakeResult.RevisionConflict ->
                FlowResult.Failed("A task with this id already exists. Use a new task id.", isCollision = true)
            is TaskIntakeResult.NotFound -> FlowResult.Failed("The task was not found.")
            is TaskIntakeResult.Unavailable -> FlowResult.Failed("Task storage is unavailable: ${result.reason}")
        }
    }

    override suspend fun availableChannels(): List<QualifiedChannelRef> =
        graph.listChannelQualifications().map { rec ->
            QualifiedChannelRef(
                applicationId = rec.applicationId,
                plan = rec.plan,
                mode = rec.mode,
                tier = rec.applicationTier.name,
                agentContentEnabled = rec.agentContentEnabled,
            )
        }

    override suspend fun draftPlan(taskId: String, overRelay: Boolean): FlowResult<PlanView> =
        draftPlan(taskId, overRelay, channel = null)

    override suspend fun draftPlan(
        taskId: String,
        overRelay: Boolean,
        channel: QualifiedChannelRef?,
    ): FlowResult<PlanView> {
        // Checked before anything is planned: a relay session cannot be started without the
        // connection, and by then the task branch would already have been created.
        if (overRelay && graph.relayConnectionManager.state.value !is RelayConnectionState.Connected) {
            return FlowResult.Failed("The relay is not connected. Check Setup, start the bridge and try again.")
        }
        val effectiveChannel = if (overRelay) channel else null
        if (effectiveChannel != null) {
            selectedChannels[taskId] = effectiveChannel
        } else {
            selectedChannels.remove(taskId)
        }
        val staged = stagedConfigs[taskId]
        val options = if (staged != null) {
            val resolvedReadablePaths = staged.readablePaths?.let { extras ->
                val slug = slugPreview(taskId)
                (listOfNotNull(slug?.let { "tasks/$it" }) + extras).distinct()
            }
            PlanOptions(
                baseBranch = staged.baseBranch,
                operations = staged.operations,
                readablePaths = resolvedReadablePaths,
                lifetimeSeconds = staged.lifetimeSeconds,
                channel = if (overRelay) PlanChannel.RELAY else PlanChannel.LOCAL,
            )
        } else {
            PlanOptions(channel = if (overRelay) PlanChannel.RELAY else PlanChannel.LOCAL)
        }
        return planResult(graph.sessionPlanService.draft(taskId, options), effectiveChannel)
    }

    override suspend fun approvePlan(taskId: String, digest: String): FlowResult<PlanView> =
        planResult(graph.sessionPlanService.approve(taskId, digest), selectedChannels[taskId])

    override suspend fun discardPlan(taskId: String): FlowResult<Unit> {
        selectedChannels.remove(taskId)
        stagedConfigs.remove(taskId)
        return when (val result = graph.sessionPlanService.discard(taskId)) {
            is SessionPlanResult.Unavailable -> FlowResult.Failed(result.reason)
            else -> FlowResult.Ok(Unit)
        }
    }

    override suspend fun bootstrap(taskId: String): FlowResult<BootstrapView> =
        when (val result = graph.sessionBootstrapper.bootstrap(taskId)) {
            is BootstrapResult.Completed -> {
                receipts[taskId] = result.receipt
                FlowResult.Ok(BootstrapView(result.receipt.plan.taskBranch, result.receipt.taskCommitSha))
            }
            is BootstrapResult.Stopped -> FlowResult.Failed(
                stopped(result.conflict),
                isCollision = result.conflict == BootstrapConflict.TASK_DIRECTORY_EXISTS ||
                    result.conflict == BootstrapConflict.FOREIGN_BRANCH,
            )
            is BootstrapResult.Failed -> FlowResult.Failed(
                "Bootstrap failed at ${result.step}: ${result.reason}" +
                    if (result.mayHaveApplied) " A change may have been made; check the repository." else "",
            )
            is BootstrapResult.PlanNotUsable -> FlowResult.Failed("The approved plan is no longer usable. Draft it again.")
            is BootstrapResult.AlreadyRunning -> FlowResult.Failed("Bootstrap is already running for this task.")
        }

    override suspend fun startSession(taskId: String): FlowResult<HandoverView> {
        val receipt = receipts[taskId] ?: return FlowResult.Failed("Bootstrap has not completed for this task.")
        val boundChannel = selectedChannels.remove(taskId)
        return when (val result = graph.sessionService.create(receipt)) {
            is SessionResult.Created -> {
                receipts.remove(taskId)
                stagedConfigs.remove(taskId)
                if (receipt.plan.channel == PlanChannel.RELAY && boundChannel != null) {
                    graph.bindSessionChannel(
                        sessionId = result.session.id,
                        applicationId = boundChannel.applicationId,
                        plan = boundChannel.plan,
                        mode = boundChannel.mode,
                    )
                }
                val handover = if (receipt.plan.channel == PlanChannel.LOCAL) {
                    localHandoverInstructions(result.credential.handover)
                } else {
                    result.credential.handover
                }
                FlowResult.Ok(
                    HandoverView(result.session.id, handover, result.credential.expiresAtMillis),
                )
            }
            is SessionResult.Refused -> FlowResult.Failed(result.reason)
            is SessionResult.PlanNotUsable -> FlowResult.Failed("The approved plan is no longer usable.")
            is SessionResult.Updated -> FlowResult.Failed("Unexpected session result.")
        }
    }

    override suspend fun openSession(): FlowResult<SessionStateView?> =
        try {
            FlowResult.Ok(graph.sessionService.openSession()?.let { view(it) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FlowResult.Failed("The open session could not be read: ${e.javaClass.simpleName}.")
        }

    override suspend fun sessionState(sessionId: String): FlowResult<SessionStateView> =
        sessionResult(graph.sessionService.current(sessionId))

    override suspend fun confirmPairing(sessionId: String): FlowResult<SessionStateView> =
        sessionResult(graph.sessionService.confirmPairing(sessionId))

    override suspend fun confirmPairing(sessionId: String, candidateCode: String?): FlowResult<SessionStateView> {
        val trimmed = candidateCode?.trim()?.takeIf { it.isNotEmpty() }
        val result = if (trimmed != null) {
            graph.sessionService.confirmPairing(sessionId, trimmed)
        } else {
            graph.sessionService.confirmPairing(sessionId)
        }
        return sessionResult(result)
    }

    override suspend fun pause(sessionId: String): FlowResult<SessionStateView> =
        sessionResult(graph.sessionService.pause(sessionId))

    override suspend fun resume(sessionId: String): FlowResult<SessionStateView> =
        sessionResult(graph.sessionService.resume(sessionId))

    override suspend fun revoke(sessionId: String): FlowResult<SessionStateView> =
        sessionResult(graph.sessionService.revoke(sessionId))

    private fun planResult(
        result: SessionPlanResult,
        channel: QualifiedChannelRef? = null,
    ): FlowResult<PlanView> = when (result) {
        is SessionPlanResult.Drafted -> FlowResult.Ok(view(result.plan, channel))
        is SessionPlanResult.Approved -> FlowResult.Ok(view(result.plan, channel))
        is SessionPlanResult.Rejected -> FlowResult.Failed(result.issues.joinToString("; ") { it.message })
        is SessionPlanResult.TaskUnavailable -> FlowResult.Failed("The task is not available.")
        is SessionPlanResult.RepositoryUnavailable -> FlowResult.Failed(
            "The repository could not be read: ${result.reason}" + if (result.retryable) " Try again." else "",
        )
        is SessionPlanResult.NotFound -> FlowResult.Failed("No plan exists for this task.")
        is SessionPlanResult.NotApproved -> FlowResult.Failed("The plan is not approved.")
        is SessionPlanResult.Changed -> FlowResult.Failed("The task changed. Draft the plan again.")
        is SessionPlanResult.Collision -> FlowResult.Failed(
            "tasks/<slug> already exists on the base branch. Edit the task with a new id or abandon it.",
            isCollision = true,
        )
        is SessionPlanResult.Unavailable -> FlowResult.Failed(result.reason)
    }

    private fun sessionResult(result: SessionResult): FlowResult<SessionStateView> = when (result) {
        is SessionResult.Updated -> FlowResult.Ok(view(result.session))
        is SessionResult.Created -> FlowResult.Ok(view(result.session))
        is SessionResult.Refused -> FlowResult.Failed(result.reason)
        is SessionResult.PlanNotUsable -> FlowResult.Failed("The approved plan is no longer usable.")
    }

    private fun view(plan: SessionPlan, channel: QualifiedChannelRef? = null) = PlanView(
        taskId = plan.taskId,
        repository = plan.repository,
        baseBranch = plan.baseBranch,
        taskBranch = plan.taskBranch,
        taskDirectory = plan.taskDirectory,
        operations = plan.operations.map { it.wireName },
        readablePaths = plan.readablePaths,
        lifetimeSeconds = plan.lifetimeSeconds,
        digest = plan.digest,
        overRelay = plan.channel == PlanChannel.RELAY,
        channel = if (plan.channel == PlanChannel.RELAY) channel else null,
        taskRevision = plan.taskRevision,
        steps = plan.steps.map { it.operation.wireName },
        maxMutations = plan.limits.maxMutations,
        maxCommands = plan.limits.maxCommands,
        maxDraftBytes = plan.limits.maxDraftBytes,
    )

    private fun view(session: Session) = SessionStateView(
        sessionId = session.id,
        state = session.state.name,
        expiresAtMillis = session.expiresAtMillis,
        pairingChallenge = graph.sessionService.pairingChallengeForOperator(session.id),
        terminal = session.state.terminal,
        taskId = session.grant.taskId,
        repository = session.grant.repository,
    )

    private fun stopped(conflict: BootstrapConflict): String =
        "Bootstrap stopped with nothing overwritten: $conflict. Edit the task with a new id or abandon it."

    private fun slugPreview(taskId: String): String? =
        taskId.lowercase()
            .replace(NON_SLUG, "-")
            .trim('-')
            .takeIf { it.isNotEmpty() && it.length <= 64 }


    /**
     * Local-session agent instructions: bearer plus messaging API calls (Milestone 1).
     * The bearer remains the only secret; messaging endpoints use the same Authorization header.
     */
    private fun localHandoverInstructions(bearer: String): String = buildString {
        appendLine("Gitana local Tool Bridge")
        appendLine("Base URL: http://127.0.0.1:18765")
        appendLine("Authorization: Bearer <token>")
        appendLine(bearer)
        appendLine()
        appendLine("Messaging (shared format v1):")
        appendLine("POST /api/v1/messages")
        appendLine("""  {"v":1,"messages":[{"ref":"n1","code":"NOTE","severity":"info","text":"…"}]}""")
        appendLine("""  {"v":1,"messages":[{"ref":"q1","code":"ASK","text":"…"}]}""")
        appendLine("""  {"v":1,"messages":[{"ref":"d1","code":"DECIDE","choices":["Yes","No"],"text":"…"}]}""")
        appendLine("GET  /api/v1/messages/{ref}  — poll until status is not pending")
        appendLine("See docs/agent-messaging-api.md")
    }

    private companion object {
        const val TASK_LIFETIME_MILLIS = 8L * 60 * 60 * 1000
        val NON_SLUG = Regex("[^a-z0-9]+")
        val BOOTSTRAP_REQUIRED_OPS = setOf("create_branch", "write_file")
        val DEFAULT_APPROVAL_OPS = setOf("write_file", "create_pull_request")
    }
}
