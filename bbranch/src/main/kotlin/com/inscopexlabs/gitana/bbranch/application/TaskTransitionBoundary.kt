package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult

/**
 * Read side of the task transition boundary so callers inspect authoritative phase,
 * `record_version`, branch, delivery, and operation state without bypassing the boundary.
 */
interface TaskLifecycleReader {
    suspend fun getSnapshot(taskId: String, branchRole: String = DEFAULT_BRANCH_ROLE): TaskLifecycleSnapshot?
    suspend fun listActiveTasks(branchRole: String = DEFAULT_BRANCH_ROLE): List<TaskLifecycleSnapshot>
    suspend fun listAllTasks(branchRole: String = DEFAULT_BRANCH_ROLE): List<TaskLifecycleSnapshot>
    suspend fun listTasksForRecovery(branchRole: String = DEFAULT_BRANCH_ROLE): List<TaskLifecycleSnapshot>

    companion object {
        const val DEFAULT_BRANCH_ROLE: String = "task"
    }
}

/**
 * The single authoritative transition boundary for Build Branch lifecycle state
 * (P3.1, PR-3, PR-8, LIF-1..6, ATT-1..5, STA-1..4, closeout Q13 A / Q14 A, D-12).
 *
 * Every mutation executes inside a single Room database transaction that:
 * 1. Verifies optimistic-concurrency `record_version` and expected current state (LIF-5).
 * 2. Validates the transition and preconditions against the pure `domain` rule tables.
 * 3. Persists the updated state row and increments `tasks.record_version`.
 * 4. Appends a redacted `task_events` row AND a redacted, hash-chained `audit_ledger` row (LIF-6, Q14 A).
 *
 * Any validation rejection or database/ledger failure rolls back the entire transaction.
 */
interface TaskTransitionBoundary : TaskLifecycleReader {
    suspend fun createTask(command: CreateTaskCommand): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>>
    suspend fun transitionPhase(command: TransitionPhaseCommand): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>>
    suspend fun issueAttempt(command: IssueAttemptCommand): TransitionResult<TransitionOutcome<AttemptSnapshot>>
    suspend fun transitionAttempt(command: TransitionAttemptCommand): TransitionResult<TransitionOutcome<AttemptSnapshot>>
    suspend fun recordResubmission(command: RecordResubmissionCommand): TransitionResult<TransitionOutcome<AttemptSnapshot>>
    suspend fun transitionBranch(command: TransitionBranchCommand): TransitionResult<TransitionOutcome<BranchSnapshot>>
    suspend fun createDelivery(command: CreateDeliveryCommand): TransitionResult<TransitionOutcome<DeliverySnapshot>>
    suspend fun transitionDelivery(command: TransitionDeliveryCommand): TransitionResult<TransitionOutcome<DeliverySnapshot>>
    suspend fun recordOperation(command: RecordOperationCommand): TransitionResult<TransitionOutcome<OperationSnapshot>>
    suspend fun transitionOperation(command: TransitionOperationCommand): TransitionResult<TransitionOutcome<OperationSnapshot>>
    suspend fun setArchived(command: SetTaskArchivedCommand): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>>
    suspend fun recordAttention(command: RecordAttentionCommand): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>>
    suspend fun recordStep(command: RecordStepCommand): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>>
}

/**
 * Room-backed implementation of [TaskTransitionBoundary] (Standard 2).
 *
 * @param database the single [BuildBranchDatabase] owning tasks, events, and `audit_ledger`.
 * @param clock millisecond clock used for timestamps and hash-chain inputs.
 * @param extraSecretsProvider optional supplier of live session secrets (e.g. active GitHub token)
 *   scrubbed from every text field before persistence as defense in depth (Q14 A).
 */
class RoomTaskTransitionBoundary(
    database: BuildBranchDatabase,
    clock: () -> Long = { System.currentTimeMillis() },
    extraSecretsProvider: () -> Collection<String> = { emptyList() },
) : TaskTransitionBoundary {
    private val support = TaskTransitionSupport(database, clock, extraSecretsProvider)
    private val reader = TaskLifecycleSnapshotReader(database, support)
    private val phases = TaskPhaseTransitionHandler(database, clock, support)
    private val attempts = TaskAttemptTransitionHandler(database, support)
    private val resources = TaskBranchDeliveryOperationHandler(database, support)

    override suspend fun getSnapshot(taskId: String, branchRole: String): TaskLifecycleSnapshot? =
        reader.getSnapshot(taskId, branchRole)

    override suspend fun listActiveTasks(branchRole: String): List<TaskLifecycleSnapshot> =
        reader.listActiveTasks(branchRole)

    override suspend fun listAllTasks(branchRole: String): List<TaskLifecycleSnapshot> =
        reader.listAllTasks(branchRole)

    override suspend fun listTasksForRecovery(branchRole: String): List<TaskLifecycleSnapshot> =
        reader.listTasksForRecovery(branchRole)

    override suspend fun createTask(
        command: CreateTaskCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = phases.createTask(command)

    override suspend fun transitionPhase(
        command: TransitionPhaseCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = phases.transitionPhase(command)

    override suspend fun issueAttempt(
        command: IssueAttemptCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = attempts.issueAttempt(command)

    override suspend fun transitionAttempt(
        command: TransitionAttemptCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = attempts.transitionAttempt(command)

    override suspend fun recordResubmission(
        command: RecordResubmissionCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = attempts.recordResubmission(command)

    override suspend fun transitionBranch(
        command: TransitionBranchCommand,
    ): TransitionResult<TransitionOutcome<BranchSnapshot>> = resources.transitionBranch(command)

    override suspend fun createDelivery(
        command: CreateDeliveryCommand,
    ): TransitionResult<TransitionOutcome<DeliverySnapshot>> = resources.createDelivery(command)

    override suspend fun transitionDelivery(
        command: TransitionDeliveryCommand,
    ): TransitionResult<TransitionOutcome<DeliverySnapshot>> = resources.transitionDelivery(command)

    override suspend fun recordOperation(
        command: RecordOperationCommand,
    ): TransitionResult<TransitionOutcome<OperationSnapshot>> = resources.recordOperation(command)

    override suspend fun transitionOperation(
        command: TransitionOperationCommand,
    ): TransitionResult<TransitionOutcome<OperationSnapshot>> = resources.transitionOperation(command)

    override suspend fun setArchived(
        command: SetTaskArchivedCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = phases.setArchived(command)

    override suspend fun recordAttention(
        command: RecordAttentionCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = phases.recordAttention(command)

    override suspend fun recordStep(
        command: RecordStepCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = phases.recordStep(command)
}
