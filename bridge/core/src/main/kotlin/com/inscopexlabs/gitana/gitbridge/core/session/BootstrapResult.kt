// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/BootstrapResult.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode

/**
 * Proof that the task branch and `TASK.md` were read back for an approved plan. Only
 * [SessionBootstrapper] creates one, and a session may be created only from it (S4).
 */
class BootstrapReceipt internal constructor(
    val plan: SessionPlan,
    /** The commit the task branch was started from. */
    val baseSha: String,
    /** The head of the task branch, whose one change adds `TASK.md`. */
    val taskCommitSha: String,
) {
    override fun toString(): String =
        "BootstrapReceipt(taskId=${plan.taskId}, planDigest=${plan.digest}, taskCommitSha=$taskCommitSha)"
}

/** Where a bootstrap failed. */
enum class BootstrapStep { PREPARE, INSPECT, CREATE_BRANCH, WRITE_TASK_FILE }

/** A state of the repository that bootstrap will not change; the operator has to act. */
enum class BootstrapConflict {
    BASE_BRANCH_MISSING,

    /** The task directory already exists where the task branch starts. */
    TASK_DIRECTORY_EXISTS,

    /** The task branch exists and does not match this plan. */
    FOREIGN_BRANCH,
}

/** Result of [SessionBootstrapper.bootstrap]. Only [Completed] may lead to a session. */
sealed class BootstrapResult {

    data class Completed(val receipt: BootstrapReceipt) : BootstrapResult()

    /** The plan is not, or is no longer, approved and valid. */
    data class PlanNotUsable(val result: SessionPlanResult) : BootstrapResult()

    /** Nothing was deleted or force-updated; the operator has to resolve [conflict]. */
    data class Stopped(val conflict: BootstrapConflict) : BootstrapResult()

    /**
     * Bootstrap did not finish. Running it again is safe: it reads what exists first.
     *
     * @property mayHaveApplied a write was sent and its effect has not been ruled out.
     */
    data class Failed(
        val step: BootstrapStep,
        val errorCode: ErrorCode,
        val reason: String,
        val retryable: Boolean,
        val mayHaveApplied: Boolean = false,
    ) : BootstrapResult()

    /** A bootstrap of this task is already running. */
    data class AlreadyRunning(val taskId: String) : BootstrapResult()
}
