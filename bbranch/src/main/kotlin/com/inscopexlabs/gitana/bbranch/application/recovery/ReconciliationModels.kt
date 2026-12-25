package com.inscopexlabs.gitana.bbranch.application.recovery

import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition

/**
 * Outcome of comparing a durable operation intent against live provider state (P4.1, STA-2, RCV-1..5).
 */
enum class ReconciliationStatus {
    /** Provider state matches the intended postcondition and may be adopted safely (RCV-1). */
    ADOPTED,

    /** Provider proves the intended side effect did not occur; preconditions remain clean for retry. */
    CONFIRMED_ABSENT,

    /** Provider state confirms the operation failed without ambiguous residue. */
    CONFIRMED_FAILED,

    /** Provider state diverges from intent; never adopted, deleted, or overwritten automatically (RCV-1, RCV-2). */
    MISMATCH,

    /** A required branch carrying uncollected work is gone; reported as loss, never success (RCV-4). */
    LOST_WORK,

    /** Provider could not be consulted or evidence was insufficient to decide safely (STA-2). */
    CANNOT_DETERMINE,
}

/**
 * Defined next step paired with every reconciliation outcome (STA-2).
 */
enum class ReconciliationNextStep {
    NONE,
    SAFE_TO_RETRY,
    OPERATOR_DECISION_REQUIRED,
    RETRY_WHEN_ONLINE,
    INSPECT_LOSS,
}

/**
 * Operation-specific target descriptor supplying the preconditions and intended postconditions
 * required to reconcile one operation against GitHub (spec §8.3, OP-2, DEL-2).
 */
sealed class ReconciliationTarget {
    abstract val operationId: String
    abstract val taskId: String
    abstract val operationType: String
    abstract val repository: RepositoryRef
    abstract val branchRole: String?

    /**
     * Spec §8.3: ref exists and points at [baseSha], or every commit above [baseSha] is in [recordedCommits].
     */
    data class CreateBranch(
        override val operationId: String,
        override val taskId: String,
        override val repository: RepositoryRef,
        val branch: String,
        val baseSha: String,
        val recordedCommits: Set<String> = emptySet(),
        override val operationType: String = "create_branch",
        override val branchRole: String? = "task",
    ) : ReconciliationTarget()

    /**
     * Spec §8.3: expected blob digests or tree at branch head; parent is [expectedParentSha].
     */
    data class WriteCommit(
        override val operationId: String,
        override val taskId: String,
        override val repository: RepositoryRef,
        val branch: String,
        val expectedParentSha: String,
        val expectedCommitSha: String? = null,
        val expectedBlobShas: Map<String, String> = emptyMap(),
        override val operationType: String = "commit",
        override val branchRole: String? = "task",
    ) : ReconciliationTarget()

    /**
     * Spec §8.3: task head, tree entries, and transfer record agree; no partial acceptance.
     * Lost task branch with uncollected transfer reports [ReconciliationStatus.LOST_WORK] (RCV-4).
     */
    data class Transfer(
        override val operationId: String,
        override val taskId: String,
        override val repository: RepositoryRef,
        val branch: String,
        val expectedTaskHeadSha: String,
        val expectedTreeBlobShas: Map<String, String> = emptyMap(),
        val transferRecordCommitSha: String? = null,
        override val operationType: String = "transfer_response",
        override val branchRole: String? = "task",
    ) : ReconciliationTarget()

    /**
     * Spec §8.3 & DEL-2: search open and closed pull requests by repository, head, and base;
     * verify head SHA (and base SHA when specified).
     */
    data class OpenPullRequest(
        override val operationId: String,
        override val taskId: String,
        override val repository: RepositoryRef,
        val deliveryId: String,
        val headBranch: String,
        val baseBranch: String,
        val expectedHeadSha: String,
        val expectedBaseSha: String? = null,
        override val operationType: String = "open_pull_request",
        override val branchRole: String? = "delivery",
    ) : ReconciliationTarget()

    /**
     * Spec §8.3: ref absent -> adopted; ref present at [expectedHeadSha] -> safe to retry delete;
     * ref present at any other head -> mismatch (never delete modified branch).
     */
    data class DeleteBranch(
        override val operationId: String,
        override val taskId: String,
        override val repository: RepositoryRef,
        val branch: String,
        val expectedHeadSha: String,
        override val operationType: String = "delete_branch",
        override val branchRole: String? = "task",
    ) : ReconciliationTarget()
}

/**
 * Read-only observation returned by [OperationReconciler] for a single operation.
 */
data class ReconciliationObservation(
    val operationId: String,
    val taskId: String,
    val operationType: String,
    val status: ReconciliationStatus,
    val nextStep: ReconciliationNextStep,
    val disposition: OperationDisposition?,
    val summary: String,
    val detail: String,
    val observedHeadSha: String? = null,
    val observedPrNumber: Int? = null,
    val observedPrUrl: String? = null,
    val branchRole: String? = null,
)

/**
 * Operator decision for resolving an `OUTCOME_UNKNOWN` or mismatched operation (RCV-5).
 */
enum class OperatorResolutionDecision {
    MARK_SUCCEEDED,
    MARK_FAILED,
    ABANDON,
}

/**
 * Verified operator resolution request capturing identity, reason, and observed basis (RCV-5).
 */
data class OperatorResolutionRequest(
    val taskId: String,
    val operationId: String,
    val decision: OperatorResolutionDecision,
    val operatorSubject: String,
    val reason: String,
    val observationBasis: String,
    val expectedRecordVersion: Long,
    val branchRole: String? = null,
    val targetBranchState: BranchState? = null,
)

/**
 * Per-task outcome recorded during a startup or manual recovery run (RCV-3).
 */
data class TaskRecoveryReport(
    val taskId: String,
    val phase: TaskPhase,
    val transitionedFromStarted: List<String>,
    val observations: List<ReconciliationObservation>,
    val attentionCodes: List<String>,
)

/**
 * Summary of a recovery pass across all eligible tasks (RCV-3).
 */
data class RecoveryRunReport(
    val startedToUnknownCount: Int,
    val taskReports: List<TaskRecoveryReport>,
)
