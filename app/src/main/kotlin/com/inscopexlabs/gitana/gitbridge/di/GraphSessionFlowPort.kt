package com.inscopexlabs.gitana.gitbridge.di

import com.inscopexlabs.gitana.gitbridge.core.session.BootstrapConflict
import com.inscopexlabs.gitana.gitbridge.core.session.BootstrapReceipt
import com.inscopexlabs.gitana.gitbridge.core.session.BootstrapResult
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel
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
import java.util.concurrent.ConcurrentHashMap

/**
 * The session screens' port, over the graph's task intake, plan service, bootstrapper and session
 * service (plan task F5).
 *
 * Standard 1 – Stage 1: task entry, plan, approval, bootstrap, session start, pairing, pause,
 *                       resume and revoke each reach the real service, and an open session can
 *                       be found again.
 * Standard 1 – Stage 2: it keeps only the bootstrap receipt between bootstrap and session start,
 *                       because the session service needs it and it is not stored elsewhere.
 * Standard 1 – Stage 3: every refusal becomes a message with no task content, token or capability.
 */
class GraphSessionFlowPort(private val graph: BridgeGraph) : SessionFlowPort {

    private val receipts = ConcurrentHashMap<String, BootstrapReceipt>()
    private val selectedChannels = ConcurrentHashMap<String, QualifiedChannelRef>()

    override suspend fun submitTask(entry: TaskEntry): FlowResult<String> {
        val now = graph.clock.nowMillis()
        val operations = setOf("read_file", "create_branch", "write_file", "create_pull_request")
        val core = TaskCore(
            taskId = entry.taskId.trim(),
            boundary = TaskBoundary.Repository(entry.repository.trim()),
            createdBy = "operator",
            createdAtMillis = now,
            title = entry.title.trim(),
            objective = entry.objective.trim(),
            deliverables = listOf(TaskDeliverable("pr", "Pull request", "pull_request")),
            acceptance = listOf(
                AcceptanceCriterion("review", "The operator accepts the change.", Verification.HumanReview("operator")),
            ),
            authority = TaskAuthority(
                allowedOperations = operations,
                approvalRequired = setOf("write_file", "create_pull_request"),
                expiresAtMillis = now + TASK_LIFETIME_MILLIS,
            ),
        )
        return when (val result = graph.taskIntake.submit(GeneralTaskContract(core))) {
            is TaskIntakeResult.Accepted -> FlowResult.Ok(result.task.taskId)
            is TaskIntakeResult.Invalid ->
                FlowResult.Failed(result.issues.joinToString("; ") { "${it.field}: ${it.message}" })
            is TaskIntakeResult.Stale, is TaskIntakeResult.RevisionConflict ->
                FlowResult.Failed("A task with this id already exists. Use a new task id.")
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
        val options = PlanOptions(channel = if (overRelay) PlanChannel.RELAY else PlanChannel.LOCAL)
        return planResult(graph.sessionPlanService.draft(taskId, options), effectiveChannel)
    }

    override suspend fun approvePlan(taskId: String, digest: String): FlowResult<PlanView> =
        planResult(graph.sessionPlanService.approve(taskId, digest), selectedChannels[taskId])

    override suspend fun discardPlan(taskId: String): FlowResult<Unit> {
        selectedChannels.remove(taskId)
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
            is BootstrapResult.Stopped -> FlowResult.Failed(stopped(result.conflict))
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
                if (receipt.plan.channel == PlanChannel.RELAY && boundChannel != null) {
                    graph.bindSessionChannel(
                        sessionId = result.session.id,
                        applicationId = boundChannel.applicationId,
                        plan = boundChannel.plan,
                        mode = boundChannel.mode,
                    )
                }
                FlowResult.Ok(
                    HandoverView(result.session.id, result.credential.handover, result.credential.expiresAtMillis),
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
        } catch (e: Exception) {
            FlowResult.Failed("The open session could not be read: ${e.javaClass.simpleName}.")
        }

    override suspend fun sessionState(sessionId: String): FlowResult<SessionStateView> =
        sessionResult(graph.sessionService.current(sessionId))

    override suspend fun confirmPairing(sessionId: String): FlowResult<SessionStateView> =
        sessionResult(graph.sessionService.confirmPairing(sessionId))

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

    private companion object {
        const val TASK_LIFETIME_MILLIS = 8L * 60 * 60 * 1000
    }
}
