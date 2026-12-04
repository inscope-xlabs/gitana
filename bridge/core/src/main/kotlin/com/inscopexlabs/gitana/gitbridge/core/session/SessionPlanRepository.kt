// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionPlanRepository.kt
package com.inscopexlabs.gitana.gitbridge.core.session

/** The operator's approval of exactly one plan, identified by its digest. */
data class PlanApproval(val planDigest: String, val approvedAtMillis: Long)

/** The current plan of a task, with its approval if it has one. */
data class PlanRecord(val plan: SessionPlan, val approval: PlanApproval? = null)

/** Outcome of [SessionPlanRepository.saveDraft]. */
sealed class DraftSaveResult {
    data class Saved(val record: PlanRecord) : DraftSaveResult()

    /** Another task already holds this task branch and directory in the same repository. */
    data class Collision(val otherTaskId: String) : DraftSaveResult()

    /** A plan for a later task revision is already held. */
    data class Stale(val heldRevision: Int) : DraftSaveResult()
}

/**
 * Standard 1 – Stage 2: holds one plan per task. It applies no plan rules; callers go through
 * [SessionPlanService]. Each function is atomic. Implementations may throw if the store fails.
 */
interface SessionPlanRepository {

    fun find(taskId: String): PlanRecord?

    /**
     * Makes [plan] the current plan of its task. An identical plan keeps its approval; any
     * other change drops it.
     */
    fun saveDraft(plan: SessionPlan): DraftSaveResult

    /** Records [approval] only if the current plan still has that digest, else returns null. */
    fun recordApproval(taskId: String, approval: PlanApproval): PlanRecord?

    /** Removes the approval of the plan with [planDigest], if it is still current. */
    fun revokeApproval(taskId: String, planDigest: String)

    /** Removes the task's plan and approval, releasing its branch and directory names. */
    fun discard(taskId: String)
}

/**
 * Process-local [SessionPlanRepository]. A restart drops every plan and approval.
 *
 * Standard 2 – Stage 4: every function is synchronized and non-suspending, so each is atomic
 *                       and cannot be cancelled half way.
 */
class InMemorySessionPlanRepository : SessionPlanRepository {

    private val records = HashMap<String, PlanRecord>()

    @Synchronized
    override fun find(taskId: String): PlanRecord? = records[taskId]

    @Synchronized
    override fun saveDraft(plan: SessionPlan): DraftSaveResult {
        val other = records.values.firstOrNull {
            it.plan.taskId != plan.taskId &&
                it.plan.repository == plan.repository &&
                it.plan.slug == plan.slug
        }
        if (other != null) return DraftSaveResult.Collision(other.plan.taskId)

        val held = records[plan.taskId]
        if (held != null && held.plan.taskRevision > plan.taskRevision) {
            return DraftSaveResult.Stale(held.plan.taskRevision)
        }
        val record = if (held != null && held.plan == plan) held else PlanRecord(plan)
        records[plan.taskId] = record
        return DraftSaveResult.Saved(record)
    }

    @Synchronized
    override fun recordApproval(taskId: String, approval: PlanApproval): PlanRecord? {
        val held = records[taskId] ?: return null
        if (held.plan.digest != approval.planDigest) return null
        return held.copy(approval = approval).also { records[taskId] = it }
    }

    @Synchronized
    override fun revokeApproval(taskId: String, planDigest: String) {
        val held = records[taskId] ?: return
        if (held.plan.digest == planDigest) records[taskId] = held.copy(approval = null)
    }

    @Synchronized
    override fun discard(taskId: String) {
        records.remove(taskId)
    }
}
