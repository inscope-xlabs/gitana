package com.inscopexlabs.gitana.bbranch.application

import androidx.room.withTransaction
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.toJson
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.DeliveryRecordEntity
import com.inscopexlabs.gitana.bbranch.data.database.ExecutionAttemptEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskBranchEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEventEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskOperationEntity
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
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.ledger.LedgerRedactor
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition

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
    private val database: BuildBranchDatabase,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val extraSecretsProvider: () -> Collection<String> = { emptyList() },
) : TaskTransitionBoundary {

    override suspend fun getSnapshot(taskId: String, branchRole: String): TaskLifecycleSnapshot? =
        database.withTransaction {
            val task = database.taskDao().getById(taskId) ?: return@withTransaction null
            buildSnapshot(task, branchRole)
        }

    override suspend fun listActiveTasks(branchRole: String): List<TaskLifecycleSnapshot> =
        database.withTransaction {
            database.taskDao().listActive().mapNotNull { task -> buildSnapshot(task, branchRole) }
        }

    override suspend fun listAllTasks(branchRole: String): List<TaskLifecycleSnapshot> =
        database.withTransaction {
            database.taskDao().listAll().mapNotNull { task -> buildSnapshot(task, branchRole) }
        }

    override suspend fun listTasksForRecovery(branchRole: String): List<TaskLifecycleSnapshot> =
        database.withTransaction {
            database.taskDao().listForRecovery().mapNotNull { task -> buildSnapshot(task, branchRole) }
        }

    private suspend fun buildSnapshot(task: TaskEntity, branchRole: String): TaskLifecycleSnapshot? {
        val profile = TaskProfile.fromWire(task.profile) ?: return null
        val phase = TaskPhase.fromWire(task.phase) ?: return null
        val branch = database.taskBranchDao().get(task.taskId, branchRole)?.let { entity ->
            val state = storedBranchState(entity.ownershipState) ?: return@let null
            BranchSnapshot(
                taskId = entity.taskId,
                role = entity.role,
                repositorySlug = entity.repositorySlug,
                fullName = entity.fullName,
                baseSha = entity.baseSha,
                observedHead = entity.observedHead,
                state = state,
            )
        }
        val latestDelivery = database.deliveryRecordDao().listByTask(task.taskId)
            .maxByOrNull { it.updatedAtMillis }
            ?.let { entity ->
                val state = DeliveryLifecycleState.fromWire(entity.state) ?: return@let null
                entity.toSnapshot(state)
            }
        val operations = database.taskOperationDao().listByTask(task.taskId).mapNotNull { entity ->
            val state = OperationState.fromWire(entity.state) ?: return@mapNotNull null
            entity.toSnapshot(state, parseDisposition(entity.detail))
        }
        val attempts = database.executionAttemptDao().listByTask(task.taskId).mapNotNull { entity ->
            val state = AttemptState.fromWire(entity.state) ?: return@mapNotNull null
            entity.toSnapshot(state)
        }
        return TaskLifecycleSnapshot(
            taskId = task.taskId,
            profile = profile,
            title = task.title,
            repositorySlug = task.repositorySlug,
            baseSha = task.baseSha,
            phase = phase,
            archived = task.archived,
            recordVersion = task.recordVersion,
            createdAtMillis = task.createdAtMillis,
            updatedAtMillis = task.updatedAtMillis,
            branch = branch,
            latestDelivery = latestDelivery,
            operations = operations,
            attempts = attempts,
        )
    }

    /** Reads a branch row, including the ownership words that the migration stores (§14.2). */
    private fun storedBranchState(value: String): BranchState? = when (value) {
        "OWNED" -> BranchState.PRESENT
        "UNVERIFIED" -> BranchState.UNKNOWN
        else -> BranchState.fromWire(value)
    }

    private fun parseDisposition(detail: String?): OperationDisposition? {
        if (detail.isNullOrBlank()) return null
        val match = DISPOSITION_REGEX.find(detail)?.groupValues?.getOrNull(1) ?: return null
        return OperationDisposition.entries.firstOrNull { it.wireName == match }
    }

    override suspend fun createTask(
        command: CreateTaskCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = runTransactional {
        if (command.taskId.isBlank()) reject(TransitionError.InvalidInput("Task id must not be blank."))
        if (command.title.isBlank()) reject(TransitionError.InvalidInput("Task title must not be blank."))
        if (command.repositorySlug.isBlank()) reject(TransitionError.InvalidInput("Repository slug must not be blank."))
        if (command.baseSha.isBlank()) reject(TransitionError.InvalidInput("Base SHA must not be blank."))
        if (command.creatorSubject.isBlank()) reject(TransitionError.InvalidInput("Creator subject must not be blank."))
        TaskPhaseTransitions.validateCreation(command.actor)?.let(::reject)

        val existing = database.taskDao().getById(command.taskId)
        if (existing != null) {
            reject(TransitionError.VersionConflict(command.taskId, expectedVersion = 0L, actualVersion = existing.recordVersion))
        }

        val now = clock()
        database.taskDao().insert(
            TaskEntity(
                taskId = command.taskId,
                profile = command.profile.wireName,
                title = command.title,
                repositoryId = command.repositoryId,
                repositorySlug = command.repositorySlug,
                baseSha = command.baseSha,
                phase = TaskPhase.DRAFT.wireName,
                archived = false,
                createdAtMillis = now,
                updatedAtMillis = now,
                recordVersion = 1L,
            ),
        )

        val safeDetail = command.detail ?: "profile=${command.profile.wireName}; creator=${command.creatorSubject}"
        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "phase_created",
            category = LedgerCategory.LIFECYCLE,
            actor = command.actor,
            summary = "Task created in DRAFT",
            detail = safeDetail,
            extraPayload = mapOf(
                "record_version" to 1L.toJson(),
                "phase" to TaskPhase.DRAFT.wireName.toJson(),
                "profile" to command.profile.wireName.toJson(),
                "creator" to redact(command.creatorSubject).toJson(),
            ),
        )
        TransitionOutcome(
            value = TaskPhaseSnapshot(
                taskId = command.taskId,
                profile = command.profile,
                phase = TaskPhase.DRAFT,
                archived = false,
                recordVersion = 1L,
            ),
            recordVersion = 1L,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun transitionPhase(
        command: TransitionPhaseCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = runTransactional {
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val currentPhase = TaskPhase.fromWire(task.phase)
        if (currentPhase != command.expectedPhase) {
            reject(
                TransitionError.PhaseMismatch(
                    taskId = command.taskId,
                    expectedPhase = command.expectedPhase,
                    actualPhase = currentPhase,
                    rawPhase = task.phase,
                ),
            )
        }
        val profile = requireProfile(task)
        val unresolvedOps = if (command.targetPhase == TaskPhase.ABORTED && currentPhase == TaskPhase.DELIVERING) {
            database.taskOperationDao().listByTask(command.taskId)
                .filter { op ->
                    op.state == OperationState.STARTED.wireName || op.state == OperationState.OUTCOME_UNKNOWN.wireName
                }
                .map { it.operationId }
        } else {
            emptyList()
        }

        val ctx = PhaseTransitionContext(
            profile = profile,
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
        TaskPhaseTransitions.validate(
            from = currentPhase,
            to = command.targetPhase,
            actor = command.actor,
            context = ctx,
            taskId = command.taskId,
        )?.let(::reject)

        val now = nextTimestamp(task.updatedAtMillis)
        val nextVersion = bumpTaskVersion(
            task = task,
            expectedVersion = command.expectedRecordVersion,
            phase = command.targetPhase.wireName,
            archived = task.archived,
            updatedAtMillis = now,
        )

        val summary = "Phase ${currentPhase.wireName} -> ${command.targetPhase.wireName}"
        val detailText = command.detail ?: command.context.reason
        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "phase_transition",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = summary,
            detail = detailText,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "from" to currentPhase.wireName.toJson(),
                "to" to command.targetPhase.wireName.toJson(),
                "actor" to command.actor.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = TaskPhaseSnapshot(
                taskId = task.taskId,
                profile = profile,
                phase = command.targetPhase,
                archived = task.archived,
                recordVersion = nextVersion,
            ),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun issueAttempt(
        command: IssueAttemptCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = runTransactional {
        if (command.attemptId.isBlank()) reject(TransitionError.InvalidInput("Attempt id must not be blank."))
        if (command.contractRevision < 1) reject(TransitionError.InvalidInput("Contract revision must be >= 1."))
        if (command.contractDigest.isBlank()) reject(TransitionError.InvalidInput("Contract digest must not be blank."))

        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val currentPhase = TaskPhase.fromWire(task.phase)
            ?: reject(TransitionError.PhaseMismatch(command.taskId, TaskPhase.ACTIVE, null, task.phase))
        AttemptStateTransitions.validateIssue(
            actor = command.actor,
            taskPhase = currentPhase,
            handoffEvidenceId = command.handoffEvidenceId,
        )?.let(::reject)

        val existing = database.executionAttemptDao().get(command.taskId, command.attemptId)
        if (existing != null) {
            reject(
                TransitionError.InvalidInput(
                    "Attempt '${command.attemptId}' already exists for task '${command.taskId}'.",
                ),
            )
        }
        val nextNumber = (database.executionAttemptDao().listByTask(command.taskId).maxOfOrNull { it.attemptNumber } ?: 0) + 1
        val now = nextTimestamp(task.updatedAtMillis)
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)

        val entity = ExecutionAttemptEntity(
            taskId = command.taskId,
            attemptId = command.attemptId,
            attemptNumber = nextNumber,
            state = AttemptState.ISSUED.wireName,
            contractRevision = command.contractRevision,
            contractDigest = command.contractDigest,
            issueBaseSha = command.issueBaseSha,
            assuranceLevel = command.assuranceLevel,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        database.executionAttemptDao().insert(entity)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "attempt_issued",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Attempt ${command.attemptId} issued",
            detail = command.detail ?: "handoff=${command.handoffEvidenceId}",
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "attempt_id" to command.attemptId.toJson(),
                "attempt_number" to nextNumber.toJson(),
                "to" to AttemptState.ISSUED.wireName.toJson(),
                "handoff_evidence_id" to command.handoffEvidenceId.orEmpty().toJson(),
            ),
        )
        TransitionOutcome(
            value = entity.toSnapshot(AttemptState.ISSUED),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun transitionAttempt(
        command: TransitionAttemptCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = runTransactional {
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val profile = requireProfile(task)
        val attempt = database.executionAttemptDao().get(command.taskId, command.attemptId)
            ?: reject(TransitionError.EntityNotFound(TransitionDimension.ATTEMPT, command.taskId, command.attemptId))

        val currentState = AttemptState.fromWire(attempt.state)
        if (currentState == null || currentState != command.expectedState) {
            reject(
                TransitionError.StateMismatch(
                    dimension = TransitionDimension.ATTEMPT,
                    taskId = command.taskId,
                    entityId = command.attemptId,
                    expectedState = command.expectedState.wireName,
                    actualState = attempt.state,
                ),
            )
        }
        val context = command.evidence.copy(
            profile = profile,
            taskPhase = TaskPhase.fromWire(task.phase),
        )
        AttemptStateTransitions.validate(
            from = currentState,
            to = command.targetState,
            actor = command.actor,
            context = context,
        )?.let(::reject)

        val now = nextTimestamp(maxOf(task.updatedAtMillis, attempt.updatedAtMillis))
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val updated = attempt.copy(state = command.targetState.wireName, updatedAtMillis = now)
        database.executionAttemptDao().update(updated)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "attempt_transition",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Attempt ${command.attemptId} ${currentState.wireName} -> ${command.targetState.wireName}",
            detail = command.detail ?: context.reason,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "attempt_id" to command.attemptId.toJson(),
                "from" to currentState.wireName.toJson(),
                "to" to command.targetState.wireName.toJson(),
                "actor" to command.actor.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = updated.toSnapshot(command.targetState),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun recordResubmission(
        command: RecordResubmissionCommand,
    ): TransitionResult<TransitionOutcome<AttemptSnapshot>> = runTransactional {
        if (command.submissionId.isBlank()) reject(TransitionError.InvalidInput("Submission id must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val attempt = database.executionAttemptDao().get(command.taskId, command.attemptId)
            ?: reject(TransitionError.EntityNotFound(TransitionDimension.ATTEMPT, command.taskId, command.attemptId))
        val currentState = AttemptState.fromWire(attempt.state)
            ?: reject(
                TransitionError.StateMismatch(
                    TransitionDimension.ATTEMPT,
                    command.taskId,
                    command.attemptId,
                    "open",
                    attempt.state,
                ),
            )
        if (currentState.isTerminal) {
            reject(TransitionError.TerminalStateImmutable(TransitionDimension.ATTEMPT, currentState.wireName))
        }

        val now = nextTimestamp(maxOf(task.updatedAtMillis, attempt.updatedAtMillis))
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "attempt_resubmitted",
            category = LedgerCategory.STEP,
            actor = command.actor,
            summary = "Resubmission ${command.submissionId} recorded for attempt ${command.attemptId}",
            detail = command.detail,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "attempt_id" to command.attemptId.toJson(),
                "submission_id" to command.submissionId.toJson(),
                "attempt_state" to currentState.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = attempt.toSnapshot(currentState),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun transitionBranch(
        command: TransitionBranchCommand,
    ): TransitionResult<TransitionOutcome<BranchSnapshot>> = runTransactional {
        if (command.role.isBlank()) reject(TransitionError.InvalidInput("Branch role must not be blank."))
        if (command.fullName.isBlank()) reject(TransitionError.InvalidInput("Branch name must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val existing = database.taskBranchDao().get(command.taskId, command.role)
        val actualState = existing?.let { storedBranchState(it.ownershipState) } ?: BranchState.ABSENT
        if (actualState != command.expectedState) {
            reject(
                TransitionError.StateMismatch(
                    dimension = TransitionDimension.BRANCH,
                    taskId = command.taskId,
                    entityId = command.role,
                    expectedState = command.expectedState.wireName,
                    actualState = existing?.ownershipState ?: BranchState.ABSENT.wireName,
                ),
            )
        }
        BranchStateTransitions.validate(
            from = actualState,
            to = command.targetState,
            actor = command.actor,
            context = command.evidence,
        )?.let(::reject)

        val now = nextTimestamp(task.updatedAtMillis)
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val entity = TaskBranchEntity(
            taskId = command.taskId,
            role = command.role,
            repositoryId = command.repositoryId ?: existing?.repositoryId,
            repositorySlug = command.repositorySlug,
            fullName = command.fullName,
            baseSha = command.baseSha,
            observedHead = command.evidence.observedHead ?: existing?.observedHead,
            observedAtMillis = now,
            ownershipState = command.targetState.wireName,
        )
        database.taskBranchDao().upsert(entity)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "branch_transition",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Branch ${command.role} ${actualState.wireName} -> ${command.targetState.wireName}",
            detail = command.detail ?: command.evidence.reason,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "role" to command.role.toJson(),
                "full_name" to command.fullName.toJson(),
                "from" to actualState.wireName.toJson(),
                "to" to command.targetState.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = BranchSnapshot(
                taskId = entity.taskId,
                role = entity.role,
                repositorySlug = entity.repositorySlug,
                fullName = entity.fullName,
                baseSha = entity.baseSha,
                observedHead = entity.observedHead,
                state = command.targetState,
            ),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun createDelivery(
        command: CreateDeliveryCommand,
    ): TransitionResult<TransitionOutcome<DeliverySnapshot>> = runTransactional {
        if (command.deliveryId.isBlank()) reject(TransitionError.InvalidInput("Delivery id must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val existing = database.deliveryRecordDao().listByTask(command.taskId)
            .firstOrNull { it.deliveryId == command.deliveryId }
        if (existing != null) {
            reject(
                TransitionError.InvalidInput(
                    "Delivery '${command.deliveryId}' already exists for task '${command.taskId}'.",
                ),
            )
        }
        val now = nextTimestamp(task.updatedAtMillis)
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val entity = DeliveryRecordEntity(
            taskId = command.taskId,
            deliveryId = command.deliveryId,
            mode = command.mode,
            target = command.target,
            deliveryBaseSha = command.deliveryBaseSha,
            commitSha = null,
            pullRequestNumber = null,
            state = DeliveryLifecycleState.NOT_STARTED.wireName,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        database.deliveryRecordDao().insert(entity)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "delivery_created",
            category = LedgerCategory.PROCESS,
            actor = command.actor,
            summary = "Delivery ${command.deliveryId} created in NOT_STARTED",
            detail = command.detail,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "delivery_id" to command.deliveryId.toJson(),
                "mode" to command.mode.toJson(),
                "to" to DeliveryLifecycleState.NOT_STARTED.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = entity.toSnapshot(DeliveryLifecycleState.NOT_STARTED),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun transitionDelivery(
        command: TransitionDeliveryCommand,
    ): TransitionResult<TransitionOutcome<DeliverySnapshot>> = runTransactional {
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val delivery = database.deliveryRecordDao().listByTask(command.taskId)
            .firstOrNull { it.deliveryId == command.deliveryId }
            ?: reject(TransitionError.EntityNotFound(TransitionDimension.DELIVERY, command.taskId, command.deliveryId))
        val actualState = DeliveryLifecycleState.fromWire(delivery.state)
        if (actualState == null || actualState != command.expectedState) {
            reject(
                TransitionError.StateMismatch(
                    dimension = TransitionDimension.DELIVERY,
                    taskId = command.taskId,
                    entityId = command.deliveryId,
                    expectedState = command.expectedState.wireName,
                    actualState = delivery.state,
                ),
            )
        }
        DeliveryStateTransitions.validate(
            from = actualState,
            to = command.targetState,
            actor = command.actor,
            context = command.evidence,
        )?.let(::reject)

        val now = nextTimestamp(maxOf(task.updatedAtMillis, delivery.updatedAtMillis))
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val updated = delivery.copy(
            state = command.targetState.wireName,
            commitSha = command.commitSha ?: delivery.commitSha,
            pullRequestNumber = command.pullRequestNumber ?: delivery.pullRequestNumber,
            updatedAtMillis = now,
        )
        database.deliveryRecordDao().update(updated)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "delivery_transition",
            category = LedgerCategory.STATE_CHANGE,
            actor = command.actor,
            summary = "Delivery ${command.deliveryId} ${actualState.wireName} -> ${command.targetState.wireName}",
            detail = command.detail ?: command.evidence.reason,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "delivery_id" to command.deliveryId.toJson(),
                "from" to actualState.wireName.toJson(),
                "to" to command.targetState.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = updated.toSnapshot(command.targetState),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun recordOperation(
        command: RecordOperationCommand,
    ): TransitionResult<TransitionOutcome<OperationSnapshot>> = runTransactional {
        if (command.operationId.isBlank()) reject(TransitionError.InvalidInput("Operation id must not be blank."))
        if (command.operationType.isBlank()) reject(TransitionError.InvalidInput("Operation type must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        OperationStateTransitions.validateInitial(
            target = command.initialState,
            actor = command.actor,
            intentRecorded = command.intentRecorded,
        )?.let(::reject)

        val existing = database.taskOperationDao().getByOperationId(command.operationId)
        if (existing != null) {
            reject(TransitionError.InvalidInput("Operation '${command.operationId}' already exists."))
        }
        val now = nextTimestamp(task.updatedAtMillis)
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val safeDetail = redactOrNull(command.detail)
        val entity = TaskOperationEntity(
            taskId = command.taskId,
            operationId = command.operationId,
            operationType = command.operationType,
            state = command.initialState.wireName,
            intentAtMillis = if (command.intentRecorded || command.initialState == OperationState.STARTED) now else null,
            outcomeAtMillis = null,
            detail = safeDetail,
        )
        database.taskOperationDao().insert(entity)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "operation_${command.initialState.wireName.lowercase()}",
            category = LedgerCategory.PROCESS,
            actor = command.actor,
            summary = "Operation ${command.operationId} recorded as ${command.initialState.wireName}",
            detail = safeDetail,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "operation_id" to command.operationId.toJson(),
                "operation_type" to command.operationType.toJson(),
                "to" to command.initialState.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = entity.toSnapshot(command.initialState, null),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun transitionOperation(
        command: TransitionOperationCommand,
    ): TransitionResult<TransitionOutcome<OperationSnapshot>> = runTransactional {
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val op = database.taskOperationDao().getByOperationId(command.operationId)
            ?: reject(TransitionError.EntityNotFound(TransitionDimension.OPERATION, command.taskId, command.operationId))
        if (op.taskId != command.taskId) {
            reject(TransitionError.EntityNotFound(TransitionDimension.OPERATION, command.taskId, command.operationId))
        }
        val actualState = OperationState.fromWire(op.state)
        if (actualState == null || actualState != command.expectedState) {
            reject(
                TransitionError.StateMismatch(
                    dimension = TransitionDimension.OPERATION,
                    taskId = command.taskId,
                    entityId = command.operationId,
                    expectedState = command.expectedState.wireName,
                    actualState = op.state,
                ),
            )
        }
        OperationStateTransitions.validate(
            from = actualState,
            to = command.targetState,
            actor = command.actor,
            context = command.evidence,
        )?.let(::reject)

        val now = nextTimestamp(task.updatedAtMillis)
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)
        val baseDetail = redactOrNull(command.detail ?: command.evidence.reason)
        val persistedDetail = buildOperationDetail(baseDetail, command.disposition)
        val updated = op.copy(
            state = command.targetState.wireName,
            intentAtMillis = if (command.targetState == OperationState.STARTED) {
                op.intentAtMillis ?: now
            } else {
                op.intentAtMillis
            },
            outcomeAtMillis = if (command.targetState != OperationState.PLANNED && command.targetState != OperationState.STARTED) {
                now
            } else {
                op.outcomeAtMillis
            },
            detail = persistedDetail,
        )
        database.taskOperationDao().update(updated)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "operation_transition",
            category = LedgerCategory.PROCESS,
            actor = command.actor,
            summary = "Operation ${command.operationId} ${actualState.wireName} -> ${command.targetState.wireName}",
            detail = persistedDetail,
            extraPayload = buildMap {
                put("record_version", nextVersion.toJson())
                put("operation_id", command.operationId.toJson())
                put("from", actualState.wireName.toJson())
                put("to", command.targetState.wireName.toJson())
                command.disposition?.let { put("disposition", it.wireName.toJson()) }
            },
        )
        TransitionOutcome(
            value = updated.toSnapshot(command.targetState, command.disposition),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun setArchived(
        command: SetTaskArchivedCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = runTransactional {
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val phase = TaskPhase.fromWire(task.phase)
            ?: reject(TransitionError.PhaseMismatch(command.taskId, TaskPhase.COMPLETE, null, task.phase))
        if (command.archived && !phase.isTerminal) {
            reject(
                TransitionError.PreconditionFailed(
                    dimension = TransitionDimension.ARCHIVE,
                    code = "TASK_NOT_TERMINAL",
                    message = "Only terminal tasks (COMPLETE or ABORTED) may be archived (LIF-2); was ${phase.wireName}.",
                ),
            )
        }
        val profile = requireProfile(task)
        val now = nextTimestamp(task.updatedAtMillis)
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, command.archived, now)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = if (command.archived) "task_archived" else "task_unarchived",
            category = LedgerCategory.LIFECYCLE,
            actor = command.actor,
            summary = if (command.archived) "Task archived" else "Task unarchived",
            detail = command.reason,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "phase" to phase.wireName.toJson(),
                "archived" to command.archived.toJson(),
            ),
        )
        TransitionOutcome(
            value = TaskPhaseSnapshot(
                taskId = task.taskId,
                profile = profile,
                phase = phase,
                archived = command.archived,
                recordVersion = nextVersion,
            ),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun recordAttention(
        command: RecordAttentionCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = runTransactional {
        if (command.code.isBlank()) reject(TransitionError.InvalidInput("Attention code must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val phase = TaskPhase.fromWire(task.phase)
            ?: reject(TransitionError.PhaseMismatch(command.taskId, TaskPhase.ACTIVE, null, task.phase))
        val profile = requireProfile(task)
        val now = nextTimestamp(task.updatedAtMillis)
        // LIF-4 / STA-3: phase stays unchanged; record_version advances with the attention event.
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = "task_attention",
            category = LedgerCategory.NOTIFICATION,
            actor = command.actor,
            summary = "Attention: ${command.code}",
            detail = command.message,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "phase" to phase.wireName.toJson(),
                "code" to command.code.toJson(),
            ),
        )
        TransitionOutcome(
            value = TaskPhaseSnapshot(
                taskId = task.taskId,
                profile = profile,
                phase = phase,
                archived = task.archived,
                recordVersion = nextVersion,
            ),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    override suspend fun recordStep(
        command: RecordStepCommand,
    ): TransitionResult<TransitionOutcome<TaskPhaseSnapshot>> = runTransactional {
        if (command.eventKind.isBlank()) reject(TransitionError.InvalidInput("Step eventKind must not be blank."))
        val task = requireTaskAtVersion(command.taskId, command.expectedRecordVersion)
        val phase = TaskPhase.fromWire(task.phase)
            ?: reject(TransitionError.PhaseMismatch(command.taskId, TaskPhase.ACTIVE, null, task.phase))
        val profile = requireProfile(task)
        val now = nextTimestamp(task.updatedAtMillis)
        val nextVersion = bumpTaskVersion(task, command.expectedRecordVersion, task.phase, task.archived, now)

        val (eventId, ledgerSeq) = appendEventAndLedger(
            taskId = command.taskId,
            recordedAtMillis = now,
            eventKind = command.eventKind,
            category = LedgerCategory.STEP,
            actor = command.actor,
            summary = command.summary.ifBlank { command.eventKind },
            detail = command.detail,
            extraPayload = mapOf(
                "record_version" to nextVersion.toJson(),
                "phase" to phase.wireName.toJson(),
            ),
        )
        TransitionOutcome(
            value = TaskPhaseSnapshot(
                taskId = task.taskId,
                profile = profile,
                phase = phase,
                archived = task.archived,
                recordVersion = nextVersion,
            ),
            recordVersion = nextVersion,
            eventId = eventId,
            ledgerSeq = ledgerSeq,
        )
    }

    private suspend fun <T> runTransactional(block: suspend () -> T): TransitionResult<T> = try {
        TransitionResult.Applied(database.withTransaction { block() })
    } catch (rejected: TransitionRejectedException) {
        TransitionResult.Rejected(rejected.error)
    }

    private suspend fun requireTaskAtVersion(taskId: String, expectedVersion: Long): TaskEntity {
        val task = database.taskDao().getById(taskId) ?: reject(TransitionError.TaskNotFound(taskId))
        if (task.recordVersion != expectedVersion) {
            reject(TransitionError.VersionConflict(taskId, expectedVersion, task.recordVersion))
        }
        return task
    }

    private fun requireProfile(task: TaskEntity): TaskProfile =
        TaskProfile.fromWire(task.profile)
            ?: reject(TransitionError.InvalidInput("Unknown task profile '${task.profile}' for task '${task.taskId}'."))

    private suspend fun bumpTaskVersion(
        task: TaskEntity,
        expectedVersion: Long,
        phase: String,
        archived: Boolean,
        updatedAtMillis: Long,
    ): Long {
        val rows = database.taskDao().updateIfVersionMatches(
            taskId = task.taskId,
            title = task.title,
            repositorySlug = task.repositorySlug,
            baseSha = task.baseSha,
            phase = phase,
            archived = archived,
            updatedAtMillis = updatedAtMillis,
            expectedRecordVersion = expectedVersion,
        )
        if (rows != 1) {
            val actual = database.taskDao().getById(task.taskId)?.recordVersion
            reject(TransitionError.VersionConflict(task.taskId, expectedVersion, actual))
        }
        return expectedVersion + 1L
    }

    private suspend fun appendEventAndLedger(
        taskId: String,
        recordedAtMillis: Long,
        eventKind: String,
        category: LedgerCategory,
        actor: TransitionActor,
        summary: String,
        detail: String?,
        extraPayload: Map<String, JsonValue>,
    ): Pair<Long, Long> {
        val secrets = extraSecretsProvider()
        val safeSummary = LedgerRedactor.redact(summary, secrets)
        val safeDetail = LedgerRedactor.redactOrNull(detail, secrets)
        val payloadFields = LinkedHashMap<String, JsonValue>(extraPayload.size + 2)
        payloadFields.putAll(extraPayload)
        if (safeDetail != null) {
            payloadFields["detail"] = safeDetail.toJson()
        }
        val eventId = database.taskEventDao().insert(
            TaskEventEntity(
                taskId = taskId,
                kind = eventKind,
                payloadJson = Json.write(JsonValue.Obj(payloadFields)),
                recordedAtMillis = recordedAtMillis,
            ),
        )
        val ledgerActor = when (actor) {
            TransitionActor.OPERATOR -> AuditEntry.ACTOR_USER
            TransitionActor.SYSTEM -> AuditEntry.ACTOR_SYSTEM
        }
        val ledgerSeq = RoomAuditLedger.appendStrict(
            ledger = database.auditLedgerDao(),
            subjectId = taskId,
            recordedAtMillis = recordedAtMillis,
            category = category,
            event = eventKind,
            actor = ledgerActor,
            summary = safeSummary,
            detail = safeDetail,
            explicitSecrets = secrets,
        )
        return eventId to ledgerSeq
    }

    private fun redact(value: String): String = LedgerRedactor.redact(value, extraSecretsProvider())

    private fun redactOrNull(value: String?): String? = LedgerRedactor.redactOrNull(value, extraSecretsProvider())

    private fun buildOperationDetail(detail: String?, disposition: OperationDisposition?): String? =
        when {
            disposition == null -> detail
            detail.isNullOrBlank() -> "disposition=${disposition.wireName}"
            detail.contains("disposition=${disposition.wireName}") -> detail
            else -> "$detail; disposition=${disposition.wireName}"
        }

    private fun nextTimestamp(previousMillis: Long): Long = maxOf(clock(), previousMillis)

    private fun reject(error: TransitionError): Nothing = throw TransitionRejectedException(error)

    private class TransitionRejectedException(val error: TransitionError) : RuntimeException(error.message)

    private fun ExecutionAttemptEntity.toSnapshot(state: AttemptState): AttemptSnapshot = AttemptSnapshot(
        taskId = taskId,
        attemptId = attemptId,
        attemptNumber = attemptNumber,
        state = state,
        contractRevision = contractRevision,
        contractDigest = contractDigest,
        issueBaseSha = issueBaseSha,
        assuranceLevel = assuranceLevel,
    )

    private fun DeliveryRecordEntity.toSnapshot(state: DeliveryLifecycleState): DeliverySnapshot = DeliverySnapshot(
        taskId = taskId,
        deliveryId = deliveryId,
        mode = mode,
        target = target,
        deliveryBaseSha = deliveryBaseSha,
        commitSha = commitSha,
        pullRequestNumber = pullRequestNumber,
        state = state,
    )

    private fun TaskOperationEntity.toSnapshot(
        state: OperationState,
        disposition: OperationDisposition?,
    ): OperationSnapshot = OperationSnapshot(
        taskId = taskId,
        operationId = operationId,
        operationType = operationType,
        state = state,
        disposition = disposition,
        detail = detail,
    )

    companion object {
        private val DISPOSITION_REGEX = Regex("""disposition=([a-z_]+)""")
    }
}
