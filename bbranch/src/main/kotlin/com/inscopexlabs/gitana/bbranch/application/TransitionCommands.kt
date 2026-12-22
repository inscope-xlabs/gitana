package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.AttemptTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition

/**
 * Commands and outcome records for [TaskTransitionBoundary] (P3.1, PR-3, PR-8, LIF-1..6, ATT-1..5).
 */

data class TransitionOutcome<T>(
    val value: T,
    val recordVersion: Long,
    val eventId: Long,
    val ledgerSeq: Long,
)

data class TaskPhaseSnapshot(
    val taskId: String,
    val profile: TaskProfile,
    val phase: TaskPhase,
    val archived: Boolean,
    val recordVersion: Long,
)

data class AttemptSnapshot(
    val taskId: String,
    val attemptId: String,
    val attemptNumber: Int,
    val state: AttemptState,
    val contractRevision: Int,
    val contractDigest: String,
    val issueBaseSha: String?,
    val assuranceLevel: String?,
)

data class BranchSnapshot(
    val taskId: String,
    val role: String,
    val repositorySlug: String,
    val fullName: String,
    val baseSha: String,
    val observedHead: String?,
    val state: BranchState,
)

data class DeliverySnapshot(
    val taskId: String,
    val deliveryId: String,
    val mode: String,
    val target: String?,
    val deliveryBaseSha: String?,
    val commitSha: String?,
    val pullRequestNumber: Int?,
    val state: DeliveryLifecycleState,
)

data class OperationSnapshot(
    val taskId: String,
    val operationId: String,
    val operationType: String,
    val state: OperationState,
    val disposition: OperationDisposition?,
    val detail: String?,
)

/**
 * Consistent read projection of a task's current lifecycle state across dimensions (P3.2).
 */
data class TaskLifecycleSnapshot(
    val taskId: String,
    val profile: TaskProfile,
    val title: String,
    val repositorySlug: String,
    val baseSha: String,
    val phase: TaskPhase,
    val archived: Boolean,
    val recordVersion: Long,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val branch: BranchSnapshot?,
    val latestDelivery: DeliverySnapshot?,
    val operations: List<OperationSnapshot>,
    val attempts: List<AttemptSnapshot> = emptyList(),
)

data class CreateTaskCommand(
    val taskId: String,
    val profile: TaskProfile,
    val title: String,
    val repositorySlug: String,
    val repositoryId: String? = null,
    val baseSha: String,
    val actor: TransitionActor = TransitionActor.OPERATOR,
    val creatorSubject: String,
    val detail: String? = null,
)

data class TransitionPhaseCommand(
    val taskId: String,
    val expectedPhase: TaskPhase,
    val expectedRecordVersion: Long,
    val targetPhase: TaskPhase,
    val actor: TransitionActor,
    val context: PhaseTransitionEvidence = PhaseTransitionEvidence(),
    val detail: String? = null,
)

data class PhaseTransitionEvidence(
    val contractValidated: Boolean = false,
    val contractRevision: Int? = null,
    val contractDigest: String? = null,
    val dossierGateF1Passed: Boolean = false,
    val operatorMatchesCreator: Boolean = false,
    val operatorSubject: String? = null,
    val workspaceVerified: Boolean = false,
    val provisioningOperationIds: List<String> = emptyList(),
    val branchHeadSha: String? = null,
    val submissionId: String? = null,
    val acceptedWorkExists: Boolean = false,
    val dependenciesSatisfied: Boolean = false,
    val deliveryAuthorizationId: String? = null,
    val deliveryConfirmed: Boolean = false,
    val deliveryRecordId: String? = null,
    val reason: String? = null,
)

data class IssueAttemptCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val attemptId: String,
    val contractRevision: Int,
    val contractDigest: String,
    val issueBaseSha: String?,
    val assuranceLevel: String? = null,
    val handoffEvidenceId: String?,
    val actor: TransitionActor = TransitionActor.SYSTEM,
    val detail: String? = null,
)

data class TransitionAttemptCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val attemptId: String,
    val expectedState: AttemptState,
    val targetState: AttemptState,
    val actor: TransitionActor,
    val evidence: AttemptTransitionContext,
    val detail: String? = null,
)

/**
 * ATT-4: resubmission inside an open attempt appends an immutable submission event without
 * altering attempt state.
 */
data class RecordResubmissionCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val attemptId: String,
    val submissionId: String,
    val actor: TransitionActor = TransitionActor.SYSTEM,
    val detail: String? = null,
)

data class TransitionBranchCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val role: String,
    val repositoryId: String? = null,
    val repositorySlug: String,
    val fullName: String,
    val baseSha: String,
    val expectedState: BranchState,
    val targetState: BranchState,
    val actor: TransitionActor,
    val evidence: BranchTransitionContext,
    val detail: String? = null,
)

data class CreateDeliveryCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val deliveryId: String,
    val mode: String,
    val target: String?,
    val deliveryBaseSha: String?,
    val actor: TransitionActor = TransitionActor.SYSTEM,
    val detail: String? = null,
)

data class TransitionDeliveryCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val deliveryId: String,
    val expectedState: DeliveryLifecycleState,
    val targetState: DeliveryLifecycleState,
    val actor: TransitionActor,
    val evidence: DeliveryTransitionContext,
    val commitSha: String? = null,
    val pullRequestNumber: Int? = null,
    val detail: String? = null,
)

data class RecordOperationCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val operationId: String,
    val operationType: String,
    val initialState: OperationState,
    val intentRecorded: Boolean,
    val actor: TransitionActor = TransitionActor.SYSTEM,
    val detail: String? = null,
)

data class TransitionOperationCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val operationId: String,
    val expectedState: OperationState,
    val targetState: OperationState,
    val actor: TransitionActor,
    val evidence: OperationTransitionContext,
    val disposition: OperationDisposition? = null,
    val detail: String? = null,
)

/**
 * LIF-2: archive is a flag on a terminal task (`COMPLETE` or `ABORTED`), never a phase.
 */
data class SetTaskArchivedCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val archived: Boolean,
    val actor: TransitionActor = TransitionActor.OPERATOR,
    val reason: String? = null,
)

/**
 * LIF-4 / STA-3: records an operational failure or attention notice without changing task phase.
 */
data class RecordAttentionCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val code: String,
    val message: String,
    val actor: TransitionActor = TransitionActor.SYSTEM,
)

/**
 * LIF-6: records a non-phase-changing operational step through the transition boundary so
 * `tasks.record_version`, `task_events`, and `audit_ledger` stay atomically synchronized.
 */
data class RecordStepCommand(
    val taskId: String,
    val expectedRecordVersion: Long,
    val eventKind: String,
    val summary: String,
    val detail: String? = null,
    val actor: TransitionActor = TransitionActor.SYSTEM,
)

