package com.inscopexlabs.gitana.bbranch.application

import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.AttemptStateTransitions
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.BranchStateTransitions
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryStateTransitions
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationStateTransitions
import com.inscopexlabs.gitana.bbranch.domain.PhaseTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskPhaseTransitions
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionDimension
import com.inscopexlabs.gitana.bbranch.domain.TransitionError
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.ledger.LedgerRedactor
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Pure Kotlin in-memory implementation of [TaskTransitionBoundary] for fast unit tests.
 *
 * Enforces the exact same declarative `domain` transition tables, optimistic `record_version`
 * checks, terminal immutability, and [LedgerRedactor] scrubbing as [RoomTaskTransitionBoundary].
 */
class InMemoryTaskTransitionBoundary(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val extraSecretsProvider: () -> Collection<String> = { emptyList() },
) : TaskTransitionBoundary {

    data class RecordedEvent(
        val eventId: Long,
        val taskId: String,
        val kind: String,
        val category: LedgerCategory,
        val actor: TransitionActor,
        val summary: String,
        val detail: String?,
        val recordedAtMillis: Long,
        val recordVersion: Long,
    )

    private data class StoredTask(
        val taskId: String,
        val profile: TaskProfile,
        val title: String,
        val repositorySlug: String,
        val baseSha: String,
        val phase: TaskPhase,
        val archived: Boolean,
        val createdAtMillis: Long,
        val updatedAtMillis: Long,
        val recordVersion: Long,
    )

    private data class StoredDelivery(
        val snapshot: DeliverySnapshot,
        val updatedAtMillis: Long,
    )

    private val mutex = Mutex()
    private val tasks = LinkedHashMap<String, StoredTask>()
    private val attempts = LinkedHashMap<Pair<String, String>, AttemptSnapshot>()
    private val branches = LinkedHashMap<Pair<String, String>, BranchSnapshot>()
    private val deliveries = LinkedHashMap<Pair<String, String>, StoredDelivery>()
    private val operations = LinkedHashMap<String, OperationSnapshot>()
    private val events = mutableListOf<RecordedEvent>()
    private var nextEventId = 1L
    private var nextLedgerSeq = 1L

    suspend fun eventsFor(taskId: String): List<RecordedEvent> = mutex.withLock {
        events.filter { it.taskId == taskId }
    }

    override suspend fun getSnapshot(taskId: String, branchRole: String): TaskLifecycleSnapshot? =
        mutex.withLock {
            val task = tasks[taskId] ?: return@withLock null
            buildSnapshot(task, branchRole)
        }

    override suspend fun listActiveTasks(branchRole: String): List<TaskLifecycleSnapshot> =
        mutex.withLock {
            tasks.values
                .filterNot { it.archived }
                .sortedByDescending { it.updatedAtMillis }
                .map { buildSnapshot(it, branchRole) }
        }

    override suspend fun listAllTasks(branchRole: String): List<TaskLifecycleSnapshot> =
        mutex.withLock {
            tasks.values
                .sortedByDescending { it.updatedAtMillis }
                .map { buildSnapshot(it, branchRole) }
        }

    override suspend fun listTasksForRecovery(branchRole: String): List<TaskLifecycleSnapshot> =
        mutex.withLock {
            tasks.values
                .filter { task ->
                    val nonTerminal = !task.phase.isTerminal
                    val hasUnfinished = operations.values.any { op ->
                        op.taskId == task.taskId &&
                            (op.state == OperationState.STARTED || op.state == OperationState.OUTCOME_UNKNOWN)
                    }
                    nonTerminal || hasUnfinished
                }
                .sortedByDescending { it.updatedAtMillis }
                .map { buildSnapshot(it, branchRole) }
        }

    override suspend fun createTask(
        command: CreateTaskCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = mutex.withLock {
        when {
            command.taskId.isBlank() -> return@withLock rejected(TransitionError.InvalidInput("Task id must not be blank."))
            command.title.isBlank() -> return@withLock rejected(TransitionError.InvalidInput("Task title must not be blank."))
            command.repositorySlug.isBlank() -> return@withLock rejected(TransitionError.InvalidInput("Repository slug must not be blank."))
            command.baseSha.isBlank() -> return@withLock rejected(TransitionError.InvalidInput("Base SHA must not be blank."))
            command.creatorSubject.isBlank() -> return@withLock rejected(TransitionError.InvalidInput("Creator subject must not be blank."))
        }
        TaskPhaseTransitions.validateCreation(command.actor)?.let { return@withLock rejected(it) }
        tasks[command.taskId]?.let { existing ->
            return@withLock rejected(TransitionError.VersionConflict(command.taskId, 0L, existing.recordVersion))
        }
        val now = clock()
        val stored = StoredTask(
            taskId = command.taskId,
            profile = command.profile,
            title = command.title,
            repositorySlug = command.repositorySlug,
            baseSha = command.baseSha,
            phase = TaskPhase.DRAFT,
            archived = false,
            createdAtMillis = now,
            updatedAtMillis = now,
            recordVersion = 1L,
        )
        tasks[command.taskId] = stored
        val (eventId, ledgerSeq) = recordEvent(
            taskId = command.taskId,
            kind = "phase_created",
            category = LedgerCategory.LIFECYCLE,
            actor = command.actor,
            summary = "Task created in DRAFT",
            detail = command.detail ?: "profile=${command.profile.wireName}; creator=${command.creatorSubject}",
            recordedAtMillis = now,
            recordVersion = 1L,
        )
        TransitionResult.Applied(
            TransitionOutcome(stored.toPhaseSnapshot(), 1L, eventId, ledgerSeq),
        )
    }

    override suspend fun transitionPhase(
        command: TransitionPhaseCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = mutex.withLock {
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        if (task.phase != command.expectedPhase) {
            return@withLock rejected(
                TransitionError.PhaseMismatch(command.taskId, command.expectedPhase, task.phase, task.phase.wireName),
            )
        }
        val unresolvedOps = if (command.targetPhase == TaskPhase.ABORTED && task.phase == TaskPhase.DELIVERING) {
            operations.values
                .filter { it.taskId == command.taskId && (it.state == OperationState.STARTED || it.state == OperationState.OUTCOME_UNKNOWN) }
                .map { it.operationId }
        } else {
            emptyList()
        }
        val ctx = PhaseTransitionContext(
            profile = task.profile,
            contractValidated = command.context.contractValidated,
            contractRevision = command.context.contractRevision,
            contractDigest = command.context.contractDigest,
            dossierGateF1Passed = command.context.dossierGateF1Passed,
            operatorMatchesCreator = command.context.operatorMatchesCreator,
            operatorSubject = command.context.operatorSubject,
            workspaceVerified = command.context.workspaceVerified,
            provisioningOperationIds = command.context.provisioningOperationIds,
            branchHeadSha = command.context.branchHeadSha,
            submissionId = command.context.submissionId,
            acceptedWorkExists = command.context.acceptedWorkExists,
            dependenciesSatisfied = command.context.dependenciesSatisfied,
            deliveryAuthorizationId = command.context.deliveryAuthorizationId,
            deliveryConfirmed = command.context.deliveryConfirmed,
            deliveryRecordId = command.context.deliveryRecordId,
            hasUnresolvedDeliveryOperation = unresolvedOps.isNotEmpty(),
            unresolvedDeliveryOperationIds = unresolvedOps,
            reason = command.context.reason,
        )
        TaskPhaseTransitions.validate(task.phase, command.targetPhase, command.actor, ctx, command.taskId)
            ?.let { return@withLock rejected(it) }

        val now = maxOf(clock(), task.updatedAtMillis)
        val updated = task.copy(phase = command.targetPhase, updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updated
        val (eventId, ledgerSeq) = recordEvent(
            taskId = task.taskId,
            kind = "phase_transition",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Phase ${task.phase.wireName} -> ${command.targetPhase.wireName}",
            detail = command.detail ?: command.context.reason,
            recordedAtMillis = now,
            recordVersion = updated.recordVersion,
        )
        TransitionResult.Applied(
            TransitionOutcome(updated.toPhaseSnapshot(), updated.recordVersion, eventId, ledgerSeq),
        )
    }

    override suspend fun issueAttempt(
        command: IssueAttemptCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = mutex.withLock {
        if (command.attemptId.isBlank()) return@withLock rejected(TransitionError.InvalidInput("Attempt id must not be blank."))
        if (command.contractRevision < 1) return@withLock rejected(TransitionError.InvalidInput("Contract revision must be >= 1."))
        if (command.contractDigest.isBlank()) return@withLock rejected(TransitionError.InvalidInput("Contract digest must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        AttemptStateTransitions.validateIssue(command.actor, task.phase, command.handoffEvidenceId)
            ?.let { return@withLock rejected(it) }
        val key = command.taskId to command.attemptId
        if (attempts.containsKey(key)) {
            return@withLock rejected(TransitionError.InvalidInput("Attempt '${command.attemptId}' already exists."))
        }
        val nextNum = (attempts.values.filter { it.taskId == command.taskId }.maxOfOrNull { it.attemptNumber } ?: 0) + 1
        val now = maxOf(clock(), task.updatedAtMillis)
        val updatedTask = task.copy(updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updatedTask
        val snapshot = AttemptSnapshot(
            taskId = command.taskId,
            attemptId = command.attemptId,
            attemptNumber = nextNum,
            state = AttemptState.ISSUED,
            contractRevision = command.contractRevision,
            contractDigest = command.contractDigest,
            issueBaseSha = command.issueBaseSha,
            assuranceLevel = command.assuranceLevel,
        )
        attempts[key] = snapshot
        val (eventId, ledgerSeq) = recordEvent(
            taskId = command.taskId,
            kind = "attempt_issued",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Attempt ${command.attemptId} issued",
            detail = command.detail ?: "handoff=${command.handoffEvidenceId}",
            recordedAtMillis = now,
            recordVersion = updatedTask.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(snapshot, updatedTask.recordVersion, eventId, ledgerSeq))
    }

    override suspend fun transitionAttempt(
        command: TransitionAttemptCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = mutex.withLock {
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        val key = command.taskId to command.attemptId
        val current = attempts[key]
            ?: return@withLock rejected(TransitionError.EntityNotFound(TransitionDimension.ATTEMPT, command.taskId, command.attemptId))
        if (current.state != command.expectedState) {
            return@withLock rejected(
                TransitionError.StateMismatch(TransitionDimension.ATTEMPT, command.taskId, command.attemptId, command.expectedState.wireName, current.state.wireName),
            )
        }
        val ctx = command.evidence.copy(profile = task.profile, taskPhase = task.phase)
        AttemptStateTransitions.validate(current.state, command.targetState, command.actor, ctx)
            ?.let { return@withLock rejected(it) }
        val now = maxOf(clock(), task.updatedAtMillis)
        val updatedTask = task.copy(updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updatedTask
        val updated = current.copy(state = command.targetState)
        attempts[key] = updated
        val (eventId, ledgerSeq) = recordEvent(
            taskId = command.taskId,
            kind = "attempt_transition",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Attempt ${command.attemptId} ${current.state.wireName} -> ${command.targetState.wireName}",
            detail = command.detail ?: ctx.reason,
            recordedAtMillis = now,
            recordVersion = updatedTask.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(updated, updatedTask.recordVersion, eventId, ledgerSeq))
    }

    override suspend fun recordResubmission(
        command: RecordResubmissionCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = mutex.withLock {
        if (command.submissionId.isBlank()) return@withLock rejected(TransitionError.InvalidInput("Submission id must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        val current = attempts[command.taskId to command.attemptId]
            ?: return@withLock rejected(TransitionError.EntityNotFound(TransitionDimension.ATTEMPT, command.taskId, command.attemptId))
        if (current.state.isTerminal) {
            return@withLock rejected(TransitionError.TerminalStateImmutable(TransitionDimension.ATTEMPT, current.state.wireName))
        }
        val now = maxOf(clock(), task.updatedAtMillis)
        val updatedTask = task.copy(updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updatedTask
        val (eventId, ledgerSeq) = recordEvent(
            taskId = command.taskId,
            kind = "attempt_resubmitted",
            category = LedgerCategory.STEP,
            actor = command.actor,
            summary = "Resubmission ${command.submissionId} recorded for attempt ${command.attemptId}",
            detail = command.detail,
            recordedAtMillis = now,
            recordVersion = updatedTask.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(current, updatedTask.recordVersion, eventId, ledgerSeq))
    }

    override suspend fun transitionBranch(
        command: TransitionBranchCommand,
    ): TransitionResult<TransitionOutcome<BranchSnapshot>> = mutex.withLock {
        if (command.role.isBlank()) return@withLock rejected(TransitionError.InvalidInput("Branch role must not be blank."))
        if (command.fullName.isBlank()) return@withLock rejected(TransitionError.InvalidInput("Branch name must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        val key = command.taskId to command.role
        val existing = branches[key]
        val actualState = existing?.state ?: BranchState.ABSENT
        if (actualState != command.expectedState) {
            return@withLock rejected(
                TransitionError.StateMismatch(TransitionDimension.BRANCH, command.taskId, command.role, command.expectedState.wireName, actualState.wireName),
            )
        }
        BranchStateTransitions.validate(actualState, command.targetState, command.actor, command.evidence)
            ?.let { return@withLock rejected(it) }
        val now = maxOf(clock(), task.updatedAtMillis)
        val updatedTask = task.copy(updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updatedTask
        val snapshot = BranchSnapshot(
            taskId = command.taskId,
            role = command.role,
            repositorySlug = command.repositorySlug,
            fullName = command.fullName,
            baseSha = command.baseSha,
            observedHead = command.evidence.observedHead ?: existing?.observedHead,
            state = command.targetState,
        )
        branches[key] = snapshot
        val (eventId, ledgerSeq) = recordEvent(
            taskId = command.taskId,
            kind = "branch_transition",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Branch ${command.role} ${actualState.wireName} -> ${command.targetState.wireName}",
            detail = command.detail ?: command.evidence.reason,
            recordedAtMillis = now,
            recordVersion = updatedTask.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(snapshot, updatedTask.recordVersion, eventId, ledgerSeq))
    }

    override suspend fun createDelivery(
        command: CreateDeliveryCommand,
    ): TransitionResult<TransitionOutcome<DeliverySnapshot>> = mutex.withLock {
        if (command.deliveryId.isBlank()) return@withLock rejected(TransitionError.InvalidInput("Delivery id must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        val key = command.taskId to command.deliveryId
        if (deliveries.containsKey(key)) {
            return@withLock rejected(TransitionError.InvalidInput("Delivery '${command.deliveryId}' already exists."))
        }
        val now = maxOf(clock(), task.updatedAtMillis)
        val updatedTask = task.copy(updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updatedTask
        val snapshot = DeliverySnapshot(
            taskId = command.taskId,
            deliveryId = command.deliveryId,
            mode = command.mode,
            target = command.target,
            deliveryBaseSha = command.deliveryBaseSha,
            commitSha = null,
            pullRequestNumber = null,
            state = DeliveryLifecycleState.NOT_STARTED,
        )
        deliveries[key] = StoredDelivery(snapshot, now)
        val (eventId, ledgerSeq) = recordEvent(
            taskId = command.taskId,
            kind = "delivery_created",
            category = LedgerCategory.PROCESS,
            actor = command.actor,
            summary = "Delivery ${command.deliveryId} created in NOT_STARTED",
            detail = command.detail,
            recordedAtMillis = now,
            recordVersion = updatedTask.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(snapshot, updatedTask.recordVersion, eventId, ledgerSeq))
    }

    override suspend fun transitionDelivery(
        command: TransitionDeliveryCommand,
    ): TransitionResult<TransitionOutcome<DeliverySnapshot>> = mutex.withLock {
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        val key = command.taskId to command.deliveryId
        val existing = deliveries[key]
            ?: return@withLock rejected(TransitionError.EntityNotFound(TransitionDimension.DELIVERY, command.taskId, command.deliveryId))
        if (existing.snapshot.state != command.expectedState) {
            return@withLock rejected(
                TransitionError.StateMismatch(TransitionDimension.DELIVERY, command.taskId, command.deliveryId, command.expectedState.wireName, existing.snapshot.state.wireName),
            )
        }
        DeliveryStateTransitions.validate(existing.snapshot.state, command.targetState, command.actor, command.evidence)
            ?.let { return@withLock rejected(it) }
        val now = maxOf(clock(), task.updatedAtMillis, existing.updatedAtMillis)
        val updatedTask = task.copy(updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updatedTask
        val updated = existing.snapshot.copy(
            state = command.targetState,
            commitSha = command.commitSha ?: existing.snapshot.commitSha,
            pullRequestNumber = command.pullRequestNumber ?: existing.snapshot.pullRequestNumber,
        )
        deliveries[key] = StoredDelivery(updated, now)
        val (eventId, ledgerSeq) = recordEvent(
            taskId = command.taskId,
            kind = "delivery_transition",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Delivery ${command.deliveryId} ${existing.snapshot.state.wireName} -> ${command.targetState.wireName}",
            detail = command.detail ?: command.evidence.reason,
            recordedAtMillis = now,
            recordVersion = updatedTask.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(updated, updatedTask.recordVersion, eventId, ledgerSeq))
    }

    override suspend fun recordOperation(
        command: RecordOperationCommand,
    ): TransitionResult<TransitionOutcome<OperationSnapshot>> = mutex.withLock {
        if (command.operationId.isBlank()) return@withLock rejected(TransitionError.InvalidInput("Operation id must not be blank."))
        if (command.operationType.isBlank()) return@withLock rejected(TransitionError.InvalidInput("Operation type must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        OperationStateTransitions.validateInitial(command.initialState, command.actor, command.intentRecorded)
            ?.let { return@withLock rejected(it) }
        if (operations.containsKey(command.operationId)) {
            return@withLock rejected(TransitionError.InvalidInput("Operation '${command.operationId}' already exists."))
        }
        val now = maxOf(clock(), task.updatedAtMillis)
        val updatedTask = task.copy(updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updatedTask
        val safeDetail = LedgerRedactor.redactOrNull(command.detail, extraSecretsProvider())
        val snapshot = OperationSnapshot(
            taskId = command.taskId,
            operationId = command.operationId,
            operationType = command.operationType,
            state = command.initialState,
            disposition = null,
            detail = safeDetail,
        )
        operations[command.operationId] = snapshot
        val (eventId, ledgerSeq) = recordEvent(
            taskId = command.taskId,
            kind = "operation_${command.initialState.wireName.lowercase()}",
            category = LedgerCategory.PROCESS,
            actor = command.actor,
            summary = "Operation ${command.operationId} recorded as ${command.initialState.wireName}",
            detail = safeDetail,
            recordedAtMillis = now,
            recordVersion = updatedTask.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(snapshot, updatedTask.recordVersion, eventId, ledgerSeq))
    }

    override suspend fun transitionOperation(
        command: TransitionOperationCommand,
    ): TransitionResult<TransitionOutcome<OperationSnapshot>> = mutex.withLock {
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        val existing = operations[command.operationId]?.takeIf { it.taskId == command.taskId }
            ?: return@withLock rejected(TransitionError.EntityNotFound(TransitionDimension.OPERATION, command.taskId, command.operationId))
        if (existing.state != command.expectedState) {
            return@withLock rejected(
                TransitionError.StateMismatch(TransitionDimension.OPERATION, command.taskId, command.operationId, command.expectedState.wireName, existing.state.wireName),
            )
        }
        OperationStateTransitions.validate(existing.state, command.targetState, command.actor, command.evidence)
            ?.let { return@withLock rejected(it) }
        val now = maxOf(clock(), task.updatedAtMillis)
        val updatedTask = task.copy(updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updatedTask
        val safeDetail = buildOperationDetail(
            LedgerRedactor.redactOrNull(command.detail ?: command.evidence.reason, extraSecretsProvider()),
            command.disposition,
        )
        val updated = existing.copy(
            state = command.targetState,
            disposition = command.disposition,
            detail = safeDetail,
        )
        operations[command.operationId] = updated
        val (eventId, ledgerSeq) = recordEvent(
            taskId = command.taskId,
            kind = "operation_transition",
            category = LedgerCategory.PROCESS,
            actor = command.actor,
            summary = "Operation ${command.operationId} ${existing.state.wireName} -> ${command.targetState.wireName}",
            detail = safeDetail,
            recordedAtMillis = now,
            recordVersion = updatedTask.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(updated, updatedTask.recordVersion, eventId, ledgerSeq))
    }

    override suspend fun setArchived(
        command: SetTaskArchivedCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = mutex.withLock {
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        if (command.archived && !task.phase.isTerminal) {
            return@withLock rejected(
                TransitionError.PreconditionFailed(
                    TransitionDimension.ARCHIVE,
                    "TASK_NOT_TERMINAL",
                    "Only terminal tasks (COMPLETE or ABORTED) may be archived (LIF-2); was ${task.phase.wireName}.",
                ),
            )
        }
        val now = maxOf(clock(), task.updatedAtMillis)
        val updated = task.copy(archived = command.archived, updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updated
        val (eventId, ledgerSeq) = recordEvent(
            taskId = task.taskId,
            kind = if (command.archived) "task_archived" else "task_unarchived",
            category = LedgerCategory.LIFECYCLE,
            actor = command.actor,
            summary = if (command.archived) "Task archived" else "Task unarchived",
            detail = command.reason,
            recordedAtMillis = now,
            recordVersion = updated.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(updated.toPhaseSnapshot(), updated.recordVersion, eventId, ledgerSeq))
    }

    override suspend fun recordAttention(
        command: RecordAttentionCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = mutex.withLock {
        if (command.code.isBlank()) return@withLock rejected(TransitionError.InvalidInput("Attention code must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        val now = maxOf(clock(), task.updatedAtMillis)
        val updated = task.copy(updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updated
        val (eventId, ledgerSeq) = recordEvent(
            taskId = task.taskId,
            kind = "task_attention",
            category = LedgerCategory.NOTIFICATION,
            actor = command.actor,
            summary = "Attention: ${command.code}",
            detail = command.message,
            recordedAtMillis = now,
            recordVersion = updated.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(updated.toPhaseSnapshot(), updated.recordVersion, eventId, ledgerSeq))
    }

    override suspend fun recordStep(
        command: RecordStepCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = mutex.withLock {
        if (command.eventKind.isBlank()) return@withLock rejected(TransitionError.InvalidInput("Step eventKind must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
            ?: return@withLock rejectedVersionOrMissing(command.taskId, command.expectedRecordVersion)
        val now = maxOf(clock(), task.updatedAtMillis)
        val updated = task.copy(updatedAtMillis = now, recordVersion = task.recordVersion + 1L)
        tasks[task.taskId] = updated
        val (eventId, ledgerSeq) = recordEvent(
            taskId = task.taskId,
            kind = command.eventKind,
            category = LedgerCategory.STEP,
            actor = command.actor,
            summary = command.summary.ifBlank { command.eventKind },
            detail = command.detail,
            recordedAtMillis = now,
            recordVersion = updated.recordVersion,
        )
        TransitionResult.Applied(TransitionOutcome(updated.toPhaseSnapshot(), updated.recordVersion, eventId, ledgerSeq))
    }

    private fun requireTaskAtVersion(taskId: String, expectedVersion: Long): StoredTask? =
        tasks[taskId]?.takeIf { it.recordVersion == expectedVersion }

    private fun rejectedVersionOrMissing(taskId: String, expectedVersion: Long): TransitionResult.Rejected {
        val actual = tasks[taskId]
            ?: return TransitionResult.Rejected(TransitionError.TaskNotFound(taskId))
        return TransitionResult.Rejected(TransitionError.VersionConflict(taskId, expectedVersion, actual.recordVersion))
    }

    private fun buildSnapshot(task: StoredTask, branchRole: String): TaskLifecycleSnapshot {
        val latestDelivery = deliveries.values
            .filter { it.snapshot.taskId == task.taskId }
            .maxByOrNull { it.updatedAtMillis }
            ?.snapshot
        return TaskLifecycleSnapshot(
            taskId = task.taskId,
            profile = task.profile,
            title = task.title,
            repositorySlug = task.repositorySlug,
            baseSha = task.baseSha,
            phase = task.phase,
            archived = task.archived,
            recordVersion = task.recordVersion,
            createdAtMillis = task.createdAtMillis,
            updatedAtMillis = task.updatedAtMillis,
            branch = branches[task.taskId to branchRole],
            latestDelivery = latestDelivery,
            operations = operations.values.filter { it.taskId == task.taskId },
            attempts = attempts.values.filter { it.taskId == task.taskId },
        )
    }

    private fun recordEvent(
        taskId: String,
        kind: String,
        category: LedgerCategory,
        actor: TransitionActor,
        summary: String,
        detail: String?,
        recordedAtMillis: Long,
        recordVersion: Long,
    ): Pair<Long, Long> {
        val secrets = extraSecretsProvider()
        val eventId = nextEventId++
        val ledgerSeq = nextLedgerSeq++
        events += RecordedEvent(
            eventId = eventId,
            taskId = taskId,
            kind = kind,
            category = category,
            actor = actor,
            summary = LedgerRedactor.redact(summary, secrets),
            detail = LedgerRedactor.redactOrNull(detail, secrets),
            recordedAtMillis = recordedAtMillis,
            recordVersion = recordVersion,
        )
        return eventId to ledgerSeq
    }

    private fun buildOperationDetail(detail: String?, disposition: OperationDisposition?): String? =
        when {
            disposition == null -> detail
            detail.isNullOrBlank() -> "disposition=${disposition.wireName}"
            detail.contains("disposition=${disposition.wireName}") -> detail
            else -> "$detail; disposition=${disposition.wireName}"
        }

    private fun StoredTask.toPhaseSnapshot(): TaskPhaseSnapshot = TaskPhaseSnapshot(
        taskId = taskId,
        profile = profile,
        phase = phase,
        archived = archived,
        recordVersion = recordVersion,
    )

    private fun rejected(error: TransitionError): TransitionResult.Rejected = TransitionResult.Rejected(error)
}
