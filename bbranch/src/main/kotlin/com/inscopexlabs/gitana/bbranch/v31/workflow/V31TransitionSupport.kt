package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.application.OperationSnapshot
import com.inscopexlabs.gitana.bbranch.application.TransitionOutcome
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult

internal object V31TransitionSupport {
    const val OP_PROVISION_DOSSIER = "provision_dossier"
    const val OP_TRANSFER_RESPONSE = "transfer_response"
    const val OP_DELIVER = "deliver"
    const val DELIVERY_MODE_PULL_REQUEST = "pull_request"

    val EXCLUSION_OPERATION_TYPES = setOf(OP_TRANSFER_RESPONSE, OP_DELIVER)
    val UNFINISHED_OPERATION_STATES = setOf(OperationState.STARTED, OperationState.OUTCOME_UNKNOWN)

    val AWAITING_ACTION_ATTEMPT_STATES = setOf(
        AttemptState.SUBMITTED,
        AttemptState.VALIDATED,
        AttemptState.SIGNED_OFF,
        AttemptState.QUEUED,
    )

    fun requireApplied(result: TransitionResult<TransitionOutcome<*>>): Long =
        when (result) {
            is TransitionResult.Applied -> result.value.recordVersion
            is TransitionResult.Rejected -> throw IllegalStateException(result.error.message)
        }

    fun unfinishedExclusionReason(operations: List<OperationSnapshot>): String? {
        val unfinished = operations.firstOrNull {
            it.operationType in EXCLUSION_OPERATION_TYPES && it.state in UNFINISHED_OPERATION_STATES
        } ?: return null
        return "Unfinished ${unfinished.operationType} operation (${unfinished.operationId}) is ${unfinished.state.wireName}; " +
            "reconcile before starting another transfer or delivery."
    }
}
