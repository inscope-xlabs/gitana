// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionBootstrapper.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolArguments
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.audit.AuditEmitter
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline.PipelineResult
import com.inscopexlabs.gitana.gitbridge.core.application.WriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.ports.BootstrapReadPort
import com.inscopexlabs.gitana.gitbridge.core.ports.BranchHeadRead
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitChange
import com.inscopexlabs.gitana.gitbridge.core.ports.CommitRead
import com.inscopexlabs.gitana.gitbridge.core.ports.PathRead
import com.inscopexlabs.gitana.gitbridge.core.ports.ReadFailure
import kotlinx.coroutines.CancellationException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Creates the task branch and commits `TASK.md` for an approved plan (plan task S3).
 *
 * Standard 1 – Stage 1: creates the branch from the base head, commits the file and reads both
 *                       back.
 * Standard 1 – Stage 2: the plan service, intake, reads, GitHub dispatch, audit, write
 *                       serialization, policy and clock are injected; both writes go through
 *                       [RequestPipeline] and every outcome is a sealed [BootstrapResult].
 * Standard 1 – Stage 3: each write is judged by what is read back, so a lost acknowledgement is
 *                       reconciled and never replayed blindly (RTB-43, RTB-44). A re-run resumes
 *                       only a branch that matches the plan. Nothing is deleted or
 *                       force-updated. Every failure yields no [BootstrapReceipt], and
 *                       cancellation propagates.
 *
 * [bootstrap] is an operator action on the device. No transport or agent route may call it.
 */
class SessionBootstrapper(
    private val plans: SessionPlanService,
    private val intake: TaskIntake,
    private val reads: BootstrapReadPort,
    private val github: GitHubAdapter,
    private val audit: AuditSink,
    private val writes: WriteCoordinator,
    private val policy: () -> PolicyConfig,
    private val clock: ClockPort,
    private val requestIds: () -> String = { UUID.randomUUID().toString() },
    private val auditEvents: AuditEmitter? = null,
) {

    private val running: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Runs or resumes the bootstrap of the approved plan of [taskId]. */
    suspend fun bootstrap(taskId: String): BootstrapResult {
        if (!running.add(taskId)) return BootstrapResult.AlreadyRunning(taskId)
        val progress = Progress()
        return try {
            run(taskId, progress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            BootstrapResult.Failed(
                step = progress.step,
                errorCode = ErrorCode.INTERNAL,
                // Only the exception type is reported: messages may carry task content.
                reason = "Bootstrap failed: ${e.javaClass.simpleName}.",
                retryable = true,
                mayHaveApplied = progress.writeSent,
            )
        } finally {
            running.remove(taskId)
        }
    }

    private class Progress {
        var step = BootstrapStep.PREPARE
        var writeSent = false

        /** Commits this run may accept as the start of the task branch. */
        val startPoints = mutableSetOf<String>()
    }

    /** What the repository holds, judged against the plan. */
    private sealed class State {
        data class NoBranch(val baseSha: String) : State()

        /** The branch is at its start point; `TASK.md` is still to be written. */
        data class Empty(val headSha: String) : State()
        data class Complete(val baseSha: String, val headSha: String) : State()
        data class Conflict(val conflict: BootstrapConflict) : State()
        data class Unreadable(val failure: ReadFailure) : State()
    }

    private suspend fun run(taskId: String, progress: Progress): BootstrapResult {
        // Checks the approval, the task revision, the allow-list and that the repository is private.
        val approved = plans.approved(taskId)
        if (approved !is SessionPlanResult.Approved) return BootstrapResult.PlanNotUsable(approved)
        val plan = approved.plan

        val task = intake.current(taskId)
        if (task !is TaskIntakeResult.Accepted || task.task.revision != plan.taskRevision) {
            return BootstrapResult.PlanNotUsable(SessionPlanResult.Changed(taskId))
        }
        val content = TaskFile.render(task.task) ?: return BootstrapResult.Failed(
            step = BootstrapStep.PREPARE,
            errorCode = ErrorCode.VALIDATION_FAILED,
            reason = "The task title or objective cannot be committed. Remove any credential.",
            retryable = false,
        )

        progress.step = BootstrapStep.INSPECT
        var state = inspect(plan, content, progress)

        if (state is State.NoBranch) {
            progress.step = BootstrapStep.CREATE_BRANCH
            progress.startPoints += state.baseSha
            stillApproved(plan)?.let { return it }
            val outcome = write(
                plan,
                ToolOperation.CREATE_BRANCH,
                CreateBranchArgs(plan.repository, plan.baseBranch, plan.taskBranch),
                progress,
            )
            val result = (outcome as? PipelineResult.Success)?.result
            if (result is ToolResult.BranchCreated) progress.startPoints += result.sha
            state = inspect(plan, content, progress)
            if (state is State.NoBranch) return writeFailure(progress, outcome)
        }

        if (state is State.Empty) {
            progress.step = BootstrapStep.WRITE_TASK_FILE
            progress.startPoints += state.headSha
            stillApproved(plan)?.let { return it }
            val outcome = write(
                plan,
                ToolOperation.WRITE_FILE,
                WriteFileArgs(
                    repo = plan.repository,
                    path = taskFilePath(plan),
                    content = content,
                    branch = plan.taskBranch,
                    message = "Add ${TaskFile.NAME} for task ${plan.taskId} revision ${plan.taskRevision}",
                ),
                progress,
            )
            state = inspect(plan, content, progress)
            if (state is State.Empty) return writeFailure(progress, outcome)
        }

        return when (state) {
            is State.Complete -> stillApproved(plan)
                ?: BootstrapResult.Completed(BootstrapReceipt(plan, state.baseSha, state.headSha))
            is State.Conflict -> BootstrapResult.Stopped(state.conflict)
            is State.Unreadable -> BootstrapResult.Failed(
                step = progress.step,
                errorCode = ErrorCode.UPSTREAM_UNAVAILABLE,
                reason = state.failure.reason,
                retryable = state.failure.retryable,
                mayHaveApplied = progress.writeSent,
            )
            // The branch disappeared while bootstrap was running.
            is State.NoBranch, is State.Empty -> BootstrapResult.Failed(
                step = progress.step,
                errorCode = ErrorCode.CONFLICT,
                reason = "The task branch changed during bootstrap.",
                retryable = true,
                mayHaveApplied = progress.writeSent,
            )
        }
    }

    /** Null while [plan] is still the approved plan; otherwise the result to return. */
    private suspend fun stillApproved(plan: SessionPlan): BootstrapResult? {
        val current = plans.approved(plan.taskId)
        return when {
            current !is SessionPlanResult.Approved -> BootstrapResult.PlanNotUsable(current)
            current.plan != plan -> BootstrapResult.PlanNotUsable(SessionPlanResult.Changed(plan.taskId))
            else -> null
        }
    }

    /**
     * A branch matches the plan only if it is at its start point with no task directory, or one
     * commit ahead of it where that commit adds exactly the expected `TASK.md`.
     */
    private suspend fun inspect(plan: SessionPlan, content: String, progress: Progress): State {
        val baseSha = when (val base = reads.branchHead(plan.repository, plan.baseBranch)) {
            is BranchHeadRead.Found -> base.sha
            BranchHeadRead.Missing -> return State.Conflict(BootstrapConflict.BASE_BRANCH_MISSING)
            is BranchHeadRead.Failed -> return State.Unreadable(base.failure)
        }
        requireNoTaskDirectory(plan, baseSha)?.let { return it }

        val headSha = when (val head = reads.branchHead(plan.repository, plan.taskBranch)) {
            is BranchHeadRead.Found -> head.sha
            BranchHeadRead.Missing -> return State.NoBranch(baseSha)
            is BranchHeadRead.Failed -> return State.Unreadable(head.failure)
        }
        val startPoints = progress.startPoints + baseSha
        if (headSha in startPoints) {
            return requireNoTaskDirectory(plan, headSha) ?: State.Empty(headSha)
        }

        val foreign = State.Conflict(BootstrapConflict.FOREIGN_BRANCH)
        val commit = when (val read = reads.commit(plan.repository, headSha)) {
            is CommitRead.Found -> read
            is CommitRead.Failed -> return State.Unreadable(read.failure)
        }
        val parent = commit.parents.singleOrNull()
        if (parent == null || parent !in startPoints ||
            commit.changes != listOf(CommitChange(taskFilePath(plan), "added"))
        ) {
            return foreign
        }
        return when (val file = reads.path(plan.repository, taskFilePath(plan), headSha)) {
            is PathRead.File -> if (file.content == content) State.Complete(parent, headSha) else foreign
            PathRead.Missing, PathRead.Other -> foreign
            is PathRead.Failed -> State.Unreadable(file.failure)
        }
    }

    private suspend fun requireNoTaskDirectory(plan: SessionPlan, sha: String): State? =
        when (val read = reads.path(plan.repository, plan.taskDirectory, sha)) {
            PathRead.Missing -> null
            is PathRead.File, PathRead.Other -> State.Conflict(BootstrapConflict.TASK_DIRECTORY_EXISTS)
            is PathRead.Failed -> State.Unreadable(read.failure)
        }

    /** Sends one bootstrap write through the pipeline, with the operator as principal. */
    private suspend fun write(
        plan: SessionPlan,
        operation: ToolOperation,
        arguments: ToolArguments,
        progress: Progress,
    ): PipelineResult {
        val now = clock.nowMillis()
        val request = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = requestIds(),
            issuedAtMillis = now,
            expiresAtMillis = now + REQUEST_LIFETIME_MILLIS,
            principal = OPERATOR,
            operation = operation,
            arguments = arguments,
        )
        val pipeline = RequestPipeline(
            policyEngine = BootstrapPolicy(request, plan.taskBranch, policy),
            approvalGate = NoFurtherApproval,
            githubAdapter = github,
            auditSink = audit,
            writeCoordinator = writes,
            clock = clock,
        )
        val outcome = pipeline.execute(request) { state ->
            if (state == RequestState.EXECUTING) {
                progress.writeSent = true
            }
        }
        // F2: a bootstrap write is an accepted operation, so it has an audit event like any other. The
        // pipeline wrote the event of a success through [audit]; the rest are written here.
        if (outcome !is PipelineResult.Success) auditEvents?.record(request, outcome, null)
        return outcome
    }

    /** Describes a write whose effect was not found when read back. */
    private fun writeFailure(progress: Progress, outcome: PipelineResult): BootstrapResult.Failed {
        fun failed(code: ErrorCode, reason: String, retryable: Boolean, mayHaveApplied: Boolean = false) =
            BootstrapResult.Failed(progress.step, code, reason, retryable, mayHaveApplied)
        // Upstream messages are not repeated; the error code says what happened.
        return when (outcome) {
            is PipelineResult.Reject ->
                failed(outcome.errorCode, "The write was refused before it was sent.", false)
            is PipelineResult.Fail -> failed(
                outcome.errorCode,
                "GitHub did not apply the write.",
                outcome.error?.retryable ?: false,
            )
            is PipelineResult.Expire -> failed(ErrorCode.EXPIRED, "The write expired.", true)
            is PipelineResult.Cancelled -> failed(ErrorCode.CONFLICT, "The write was cancelled.", true)
            is PipelineResult.OutcomeUnknown, is PipelineResult.Success, is PipelineResult.Continue ->
                failed(
                    ErrorCode.OUTCOME_UNKNOWN,
                    "The write could not be confirmed. Run bootstrap again to check.",
                    true,
                    mayHaveApplied = true,
                )
        }
    }

    private fun taskFilePath(plan: SessionPlan) = "${plan.taskDirectory}/${TaskFile.NAME}"

    /** Never reached: [BootstrapPolicy] asks for no approval. Denies if it ever is. */
    private object NoFurtherApproval : ApprovalGate {
        override suspend fun requestApproval(request: RequestEnvelope, reason: String) =
            ApprovalResult.DENIED
    }

    private companion object {
        /** The operator acts on the device; the contract has no separate transport for that. */
        val OPERATOR = Principal("operator", TransportKind.LOCALHOST)

        const val REQUEST_LIFETIME_MILLIS = 300_000L
    }
}
