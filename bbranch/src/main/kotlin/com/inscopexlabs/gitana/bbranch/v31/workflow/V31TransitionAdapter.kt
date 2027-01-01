package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.v31.delivery.RebuildAuthorization
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIssuance
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferOutcome

/**
 * Routes the v3.1 (`dossier`) workflow's lifecycle state changes through
 * [TaskTransitionBoundary] (P3.4, DEL-1, STA-4, ATT-3, LIF-1..6).
 *
 * Holds zero direct DAO references so [TaskTransitionBoundary] remains the sole authority
 * over `tasks.phase`, `tasks.record_version`, `task_branches.ownership_state`,
 * `execution_attempts.state`, `delivery_records.state`, `task_operations.state`,
 * `task_events`, and `audit_ledger`.
 */
internal class V31TransitionAdapter(
    boundary: TaskTransitionBoundary,
) {
    private val freeze = V31FreezeTransitions(boundary)
    private val responses = V31ResponseTransitions(boundary)
    private val transfers = V31TransferTransitions(boundary)
    private val deliveries = V31DeliveryTransitions(boundary)

    suspend fun checkDossierProfile(taskId: String): String? = freeze.checkDossierProfile(taskId)

    suspend fun beginFreeze(
        repository: RepositoryRef,
        taskId: String,
        title: String,
        baseSha: String,
        contractDigest: String,
        operatorSubject: String,
    ): FreezePrep = freeze.beginFreeze(repository, taskId, title, baseSha, contractDigest, operatorSubject)

    suspend fun onFreezeFailed(taskId: String, operationId: String, reason: String) =
        freeze.onFreezeFailed(taskId, operationId, reason)

    suspend fun completeFreeze(
        repository: RepositoryRef,
        baseline: TaskBaselineRecord,
        operationId: String,
        headSha: String,
    ) = freeze.completeFreeze(repository, baseline, operationId, headSha)

    suspend fun onResponseIssued(
        repository: RepositoryRef,
        issuance: ResponseIssuance,
    ): String? = responses.onResponseIssued(repository, issuance)

    suspend fun onSubmissionRecorded(submission: ResponseSubmission): String? =
        responses.onSubmissionRecorded(submission)

    suspend fun onValidationRecorded(
        validation: ValidationRecord,
        failureReason: String?,
    ): String? = responses.onValidationRecorded(validation, failureReason)

    suspend fun onSignOffRecorded(
        taskId: String,
        responseId: String,
        decision: SignOffDecision,
        record: SignOffRecord,
        boundCommitSha: String,
        reason: String?,
    ): String? = responses.onSignOffRecorded(taskId, responseId, decision, record, boundCommitSha, reason)

    suspend fun checkTransferReady(taskId: String, responseId: String): String? =
        transfers.checkTransferReady(taskId, responseId)

    suspend fun beginTransfer(
        taskId: String,
        responseId: String,
        submissionCommitSha: String,
    ): TransferPrep = transfers.beginTransfer(taskId, responseId, submissionCommitSha)

    suspend fun onTransferOutcome(
        taskId: String,
        responseId: String,
        operationId: String?,
        outcome: TransferOutcome,
    ) = transfers.onTransferOutcome(taskId, responseId, operationId, outcome)

    suspend fun beginDelivery(
        taskId: String,
        targetBranch: String,
        baseSha: String,
        rebuildAuthorized: Boolean,
    ): DeliveryPrep = deliveries.beginDelivery(taskId, targetBranch, baseSha, rebuildAuthorized)

    suspend fun onDeliveryOutcome(
        repository: RepositoryRef,
        taskId: String,
        deliveryId: String?,
        targetBranch: String,
        outcome: DeliveryOutcome,
        operationId: String? = null,
    ) = deliveries.onDeliveryOutcome(repository, taskId, deliveryId, targetBranch, outcome, operationId)

    suspend fun onRebuildAuthorized(
        taskId: String,
        newBaseSha: String,
        record: RebuildAuthorization,
    ) = deliveries.onRebuildAuthorized(taskId, newBaseSha, record)

    sealed class FreezePrep {
        data class Ready(val operationId: String) : FreezePrep()
        data object AlreadyActive : FreezePrep()
        data class Refused(val reason: String) : FreezePrep()
    }

    sealed class TransferPrep {
        data class Ready(val operationId: String) : TransferPrep()
        data object Untracked : TransferPrep()
        data class Refused(val reason: String) : TransferPrep()
    }

    sealed class DeliveryPrep {
        data class Ready(val deliveryId: String, val operationId: String? = null) : DeliveryPrep()
        data object Untracked : DeliveryPrep()
        data class Refused(val reason: String) : DeliveryPrep()
    }

    companion object {
        const val DELIVERY_BRANCH_ROLE: String = "delivery"

        fun responseBranchRole(responseId: String): String = "response:$responseId"

        fun deliveryIdFor(taskId: String, targetBranch: String): String = "delivery-$taskId-$targetBranch"
    }
}
