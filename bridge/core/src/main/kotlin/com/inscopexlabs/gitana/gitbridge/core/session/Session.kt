// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/Session.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import java.util.Collections

/**
 * Session states (v2 §8.5, `RTB-D20`). `WAITING_FOR_TURN` is unused because turn gates are
 * deferred. A session accepts agent requests only while [ACTIVE].
 */
enum class SessionState(val terminal: Boolean = false) {
    CREATED,

    /** A credential has been issued; the operator has not confirmed pairing. */
    AWAITING_PIN,
    ACTIVE,
    SUSPENDED,
    COMPLETED(terminal = true),
    EXPIRED(terminal = true),
    REVOKED(terminal = true),
}

/**
 * Standard 1 – Stage 1: what a session permits, copied from a bootstrapped plan.
 * Standard 1 – Stage 2: an immutable value; scope cannot widen, so a wider scope needs a new
 *                       plan and session.
 * Standard 1 – Stage 3: collections are unmodifiable and the only source is a
 *                       [BootstrapReceipt].
 */
class SessionGrant internal constructor(receipt: BootstrapReceipt) {
    private val plan = receipt.plan

    val taskId: String = plan.taskId
    val taskRevision: Int = plan.taskRevision
    val planDigest: String = plan.digest
    val repository: String = plan.repository
    val baseBranch: String = plan.baseBranch
    val taskBranch: String = plan.taskBranch

    /** The only write scope. */
    val taskDirectory: String = plan.taskDirectory
    val operations: Set<ToolOperation> = Collections.unmodifiableSet(LinkedHashSet(plan.operations))
    val readablePaths: List<String> = Collections.unmodifiableList(ArrayList(plan.readablePaths))
    val steps: List<PlanStep> = Collections.unmodifiableList(ArrayList(plan.steps))
    val limits: PlanLimits = plan.limits
    val channel: PlanChannel = plan.channel
    val baseSha: String = receipt.baseSha
    val taskCommitSha: String = receipt.taskCommitSha

    override fun toString(): String = "SessionGrant(taskId=$taskId, planDigest=$planDigest)"
}

/** A session as callers see it. It carries no credential. */
data class Session(
    val id: String,
    val grant: SessionGrant,
    val state: SessionState,
    val createdAtMillis: Long,
    val expiresAtMillis: Long,
    /** No extension may pass this: the 8 hour maximum, or the task's own expiry if earlier. */
    val latestExpiryMillis: Long,
)
