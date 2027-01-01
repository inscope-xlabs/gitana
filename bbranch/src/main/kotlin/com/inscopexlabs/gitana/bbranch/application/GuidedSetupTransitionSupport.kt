package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TransitionError
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult

internal data class GuidedSetupTransitionCursor(
    var version: Long,
    var phase: TaskPhase,
    var mutated: Boolean = false,
)

internal object GuidedSetupTransitionSupport {
    const val OP_TYPE_PROVISION = "provision_branch"
    const val UNKNOWN_REPO = "unknown/repo"
    const val UNKNOWN_SHA = "0000000000000000000000000000000000000000"
    const val UNKNOWN_DIGEST = "0000000000000000000000000000000000000000000000000000000000000000"
    const val DEFAULT_OPERATOR_SUBJECT = "operator"

    val SUBMISSION_EVENT_KINDS = setOf(
        "delivery_input_changed",
        "delivery_checked",
        "patch_validated",
        "patch_rejected",
        "patch_apply_failed",
        "tier_a_checked",
    )

    val OPERATOR_EVENT_KINDS = setOf(
        "instructions_copied",
        "instructions_shared",
        "agent_started",
        "transport_selected",
        "delivery_cleared",
        "patch_cleared",
        "contract_updated",
        "branch_deleted",
    )

    fun <T> TransitionResult<T>.unwrapOrThrow(taskId: String): T = when (this) {
        is TransitionResult.Applied -> value
        is TransitionResult.Rejected -> when (val err = error) {
            is TransitionError.VersionConflict ->
                throw StaleRecordVersionException(taskId, err.expectedVersion, err.actualVersion)
            else -> throw IllegalStateException("Transition rejected for task '$taskId': ${err.message}")
        }
    }

    fun <T> TransitionResult<T>.unwrapOrNull(): T? = when (this) {
        is TransitionResult.Applied -> value
        is TransitionResult.Rejected -> null
    }
}
