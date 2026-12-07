// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionPlanService.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfo
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RepositoryInfoResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.CopyOnWriteArrayList

/** Result of a [SessionPlanService] call. Only [Approved] authorizes anything. */
sealed class SessionPlanResult {

    /** A plan awaiting the operator's review. */
    data class Drafted(val plan: SessionPlan) : SessionPlanResult()

    /** The plan is approved and still passed every check at the time of the call. */
    data class Approved(val plan: SessionPlan, val approval: PlanApproval) : SessionPlanResult()

    /** The plan breaks one or more rules. */
    data class Rejected(val issues: List<PlanIssue>) : SessionPlanResult()

    /** The task is unknown, no longer valid or cannot be read. */
    data class TaskUnavailable(val result: TaskIntakeResult) : SessionPlanResult()

    /** The repository could not be read. */
    data class RepositoryUnavailable(val reason: String, val retryable: Boolean) : SessionPlanResult()

    /** No plan is held for the task. */
    data class NotFound(val taskId: String) : SessionPlanResult()

    /** The plan is held but has not been approved. */
    data class NotApproved(val plan: SessionPlan) : SessionPlanResult()

    /** The plan or the task changed since it was shown. Draft and review it again. */
    data class Changed(val taskId: String) : SessionPlanResult()

    /** Another task already uses the same task branch and directory. */
    data class Collision(val otherTaskId: String) : SessionPlanResult()

    /** Plan storage or policy failed. Nothing was approved; the call may be retried. */
    data class Unavailable(val reason: String) : SessionPlanResult()
}

/**
 * Drafts Session Plans and records the operator's approval of them (plan task S2).
 *
 * Standard 1 – Stage 1: a plan is drafted from an accepted task and approved by digest.
 * Standard 1 – Stage 2: tasks, plans, policy, repository facts and time are injected, and every
 *                       outcome is a sealed [SessionPlanResult].
 * Standard 1 – Stage 3: refusals, changed plans or tasks, unreadable repositories and failing
 *                       stores all fail closed. Cancellation propagates.
 * Standard 2 – Stage 4: it starts no coroutine and holds no state. The only suspension is the
 *                       repository read; the task, policy and held plan are read again after
 *                       it, a cancelled call saves no draft and records no approval, and an
 *                       approval is recorded only against the digest still held.
 * Standard 2 – Stage 5: collaborators come through the constructor (SessionPlanApprovalS2Test).
 *
 * [approve] is an operator action on the device. No transport or agent route may call it.
 */
class SessionPlanService(
    private val intake: TaskIntake,
    private val plans: SessionPlanRepository,
    private val repositories: RepositoryInfoPort,
    private val policy: () -> PolicyConfig,
    private val clock: ClockPort,
    private val builder: SessionPlanBuilder = SessionPlanBuilder(),
) {

    private val planChangeListeners = CopyOnWriteArrayList<(taskId: String, invalidatedDigest: String?) -> Unit>()

    /** Registers [listener] to be notified when a held plan changes, loses approval, or is discarded. */
    fun addPlanChangeListener(listener: (taskId: String, invalidatedDigest: String?) -> Unit) {
        planChangeListeners.add(listener)
    }

    private fun notifyPlanChanged(taskId: String, invalidatedDigest: String?) {
        planChangeListeners.forEach { listener ->
            try {
                listener(taskId, invalidatedDigest)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep listener isolation consistent with SessionService.
            }
        }
    }

    /**
     * Drafts the plan for [taskId]. A plan that differs from the held one replaces it and drops
     * its approval. A refused draft leaves the held plan as it was.
     */
    suspend fun draft(taskId: String, options: PlanOptions = PlanOptions()): SessionPlanResult = guarded {
        when (val built = buildCurrent(taskId, options)) {
            is Attempt.Stopped -> built.result
            is Attempt.Built -> {
                currentCoroutineContext().ensureActive()
                val previousDigest = plans.find(taskId)?.plan?.digest
                when (val saved = plans.saveDraft(built.plan)) {
                    is DraftSaveResult.Saved -> {
                        if (previousDigest != null && previousDigest != saved.record.plan.digest) {
                            notifyPlanChanged(taskId, previousDigest)
                        }
                        SessionPlanResult.Drafted(saved.record.plan)
                    }
                    is DraftSaveResult.Collision -> SessionPlanResult.Collision(saved.otherTaskId)
                    is DraftSaveResult.Stale -> SessionPlanResult.Changed(taskId)
                }
            }
        }
    }

    /**
     * Records the operator's approval of the plan whose digest is [planDigest], the one shown
     * for review. The task, policy and repository are checked again first.
     */
    suspend fun approve(taskId: String, planDigest: String): SessionPlanResult = guarded {
        val record = plans.find(taskId) ?: return@guarded SessionPlanResult.NotFound(taskId)
        if (record.plan.digest != planDigest) return@guarded SessionPlanResult.Changed(taskId)
        verify(record.plan) ?: run {
            currentCoroutineContext().ensureActive()
            val approval = record.approval ?: PlanApproval(planDigest, clock.nowMillis())
            // The plan may have been replaced while the repository was being read.
            val approved = plans.recordApproval(taskId, approval)
            if (approved == null) {
                SessionPlanResult.Changed(taskId)
            } else {
                SessionPlanResult.Approved(approved.plan, approval)
            }
        }
    }

    /**
     * Returns the approved plan of [taskId] for use, checking it again. Bootstrap (S3) starts
     * here. An approval is dropped once the task revision it covers is no longer current.
     */
    suspend fun approved(taskId: String): SessionPlanResult = guarded {
        val record = plans.find(taskId) ?: return@guarded SessionPlanResult.NotFound(taskId)
        if (record.approval == null) return@guarded SessionPlanResult.NotApproved(record.plan)
        verify(record.plan) ?: run {
            val latest = plans.find(taskId)
            val approval = latest?.approval
            when {
                latest == null || latest.plan != record.plan -> SessionPlanResult.Changed(taskId)
                approval == null || approval.planDigest != latest.plan.digest ->
                    SessionPlanResult.NotApproved(latest.plan)
                else -> SessionPlanResult.Approved(latest.plan, approval)
            }
        }
    }

    /** Drops the plan and any approval of [taskId]. */
    suspend fun discard(taskId: String): SessionPlanResult = guarded {
        val previousDigest = plans.find(taskId)?.plan?.digest
        plans.discard(taskId)
        if (previousDigest != null) {
            notifyPlanChanged(taskId, previousDigest)
        }
        SessionPlanResult.NotFound(taskId)
    }

    /** Null when [plan] still holds; otherwise the reason it cannot be approved or used. */
    private suspend fun verify(plan: SessionPlan): SessionPlanResult? {
        val result = when (val built = buildCurrent(plan.taskId, plan.toOptions())) {
            is Attempt.Stopped -> built.result
            is Attempt.Built ->
                if (built.plan == plan) null else SessionPlanResult.Changed(plan.taskId)
        }
        // A superseded task revision voids the approval for good (`RTB-D19`).
        val task = intake.current(plan.taskId)
        if (task is TaskIntakeResult.Accepted && task.task.revision != plan.taskRevision) {
            plans.revokeApproval(plan.taskId, plan.digest)
            notifyPlanChanged(plan.taskId, plan.digest)
            return SessionPlanResult.Changed(plan.taskId)
        }
        return result
    }

    private sealed class Attempt {
        data class Built(val plan: SessionPlan) : Attempt()
        data class Stopped(val result: SessionPlanResult) : Attempt()
    }

    private suspend fun buildCurrent(taskId: String, options: PlanOptions): Attempt {
        val first = intake.current(taskId)
        if (first !is TaskIntakeResult.Accepted) {
            return Attempt.Stopped(SessionPlanResult.TaskUnavailable(first))
        }
        val repository = when (val check = builder.approvedRepository(first.task, policy())) {
            is RepositoryCheck.Approved -> check.repository
            is RepositoryCheck.Rejected ->
                return Attempt.Stopped(SessionPlanResult.Rejected(listOf(check.issue)))
        }
        val info: RepositoryInfo = when (val read = repositories.read(repository)) {
            is RepositoryInfoResult.Found -> read.info
            is RepositoryInfoResult.Failed -> return Attempt.Stopped(
                SessionPlanResult.RepositoryUnavailable(read.reason, read.retryable),
            )
        }
        // The task and the policy are read again: either may have changed during the read.
        val latest = intake.current(taskId)
        if (latest !is TaskIntakeResult.Accepted) {
            return Attempt.Stopped(SessionPlanResult.TaskUnavailable(latest))
        }
        return when (val built = builder.build(latest.task, info, options, policy(), clock.nowMillis())) {
            is PlanBuildResult.Built -> Attempt.Built(built.plan)
            is PlanBuildResult.Rejected -> Attempt.Stopped(SessionPlanResult.Rejected(built.issues))
        }
    }

    private suspend fun guarded(block: suspend () -> SessionPlanResult): SessionPlanResult =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only the exception type is reported: messages may carry task content.
            SessionPlanResult.Unavailable("Session planning failed: ${e.javaClass.simpleName}.")
        }
}
