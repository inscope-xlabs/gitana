package com.inscopexlabs.gitana.bbranch.application

import androidx.room.withTransaction
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.ContractRevisionEntity
import com.inscopexlabs.gitana.bbranch.data.database.ProvisionedTaskEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveResult
import com.inscopexlabs.gitana.bbranch.delivery.Attestation
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAuditEvent
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchMetadata
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.state.TaskState
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Canonical pilot task phases stored in `tasks.phase` (spec §7, workflow merge Stage 1).
 */
object PilotTaskPhase {
    const val DRAFT: String = "DRAFT"
    const val FROZEN: String = "FROZEN"
    const val ACTIVE: String = "ACTIVE"
    const val COLLECTING: String = "COLLECTING"
    const val DELIVERING: String = "DELIVERING"
    const val COMPLETE: String = "COMPLETE"
    const val ABORTED: String = "ABORTED"
}

/**
 * Operator-facing task status labels derived from stored pilot phase and task progress
 * (workflow merge Stage 1).
 */
enum class TaskStatusLabel(val displayName: String) {
    DRAFT("Draft"),
    PROVISIONED("Provisioned"),
    SUBMITTED("Submitted"),
    COMMITTED("Committed"),
    ABORTED("Aborted"),
}

/**
 * Thrown when a repository update supplies a stale `record_version` for optimistic concurrency.
 */
class StaleRecordVersionException(
    val taskId: String,
    val expectedVersion: Long,
    val actualVersion: Long?,
) : IllegalStateException(
    "Stale record_version for task '$taskId': expected $expectedVersion, actual ${actualVersion ?: "missing"}.",
)

/**
 * Complete durable record for a provisioned `single_branch` task (workflow merge Stage 1 / PIR-003).
 *
 * No credentials or tokens are ever represented or stored here.
 * No cached "accepted" boolean is trusted across restarts: delivery/archive verification flags are
 * recomputed dynamically on reload.
 */
data class ProvisionedTaskRecord(
    val taskId: String,
    val recordVersion: Long = 1L,
    val phase: String = PilotTaskPhase.ACTIVE,
    val provisioned: ProvisionedTask,
    val taskState: TaskState = TaskState(
        execution = ExecutionState.READY,
        repository = RepositoryState.BRANCH_CREATED,
    ),
    val frozenContractJson: String? = null,
    val selectedTransport: String? = null,
    val deliveryText: String = "",
    val patchText: String = "",
    val patchInputMethod: PatchInputMethod = PatchInputMethod.PASTE,
    val patchAttempt: Int = 0,
    val commitSha: String = "",
    val uploadedBy: String = "",
    val attestation: Attestation? = null,
    val archive: ArchiveResult? = null,
    val lastPatchMetadata: PatchMetadata? = null,
    val patchAuditEvents: List<PatchAuditEvent> = emptyList(),
    val stagedPatchFiles: List<StagedPatchFileSummary> = emptyList(),
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    fun statusLabel(): TaskStatusLabel = deriveStatusLabel(
        phase = phase,
        provisioned = provisioned,
        taskState = taskState,
        commitSha = commitSha,
        deliveryText = deliveryText,
        patchText = patchText,
    )
}

/**
 * Derives the pilot task phase name stored in `tasks.phase`.
 */
fun derivePilotPhase(
    provisioned: ProvisionedTask?,
    taskState: TaskState,
    commitSha: String,
    deliveryText: String,
    patchText: String,
    archiveVerified: Boolean?,
    aborted: Boolean = false,
): String {
    if (aborted) return PilotTaskPhase.ABORTED
    if (provisioned == null) return PilotTaskPhase.DRAFT
    if (archiveVerified == true ||
        taskState.execution == ExecutionState.COMPLETED ||
        taskState.patchStatus == PatchDeliveryStatus.ARTIFACTS_VERIFIED
    ) {
        return PilotTaskPhase.COMPLETE
    }
    if (commitSha.isNotBlank() ||
        taskState.delivery == DeliveryState.DELIVERED ||
        taskState.patchStatus == PatchDeliveryStatus.PATCH_COMMITTED
    ) {
        return PilotTaskPhase.DELIVERING
    }
    if (deliveryText.isNotBlank() ||
        patchText.isNotBlank() ||
        taskState.delivery in setOf(
            DeliveryState.PREPARING,
            DeliveryState.SUBMITTED,
            DeliveryState.CHECKS_PASSED,
            DeliveryState.CHECKS_FAILED,
            DeliveryState.REJECTED,
        ) ||
        taskState.patchStatus != PatchDeliveryStatus.NOT_RECEIVED ||
        taskState.execution in setOf(
            ExecutionState.COMPLETION_REPORTED,
            ExecutionState.VALIDATING,
        )
    ) {
        return PilotTaskPhase.COLLECTING
    }
    return PilotTaskPhase.ACTIVE
}

/**
 * Derives the screen status label (**Draft**, **Provisioned**, **Submitted**, **Committed**)
 * from stored task phase and task state.
 */
fun deriveStatusLabel(
    phase: String?,
    provisioned: ProvisionedTask?,
    taskState: TaskState,
    commitSha: String,
    deliveryText: String,
    patchText: String,
): TaskStatusLabel {
    if (phase == PilotTaskPhase.ABORTED) return TaskStatusLabel.ABORTED
    if (provisioned == null) return TaskStatusLabel.DRAFT
    if (commitSha.isNotBlank() ||
        taskState.delivery == DeliveryState.DELIVERED ||
        taskState.patchStatus == PatchDeliveryStatus.PATCH_COMMITTED ||
        taskState.patchStatus == PatchDeliveryStatus.ARTIFACTS_VERIFIED ||
        phase == PilotTaskPhase.COMPLETE
    ) {
        return TaskStatusLabel.COMMITTED
    }
    if (deliveryText.isNotBlank() ||
        patchText.isNotBlank() ||
        provisioned.state in setOf(
            ProvisioningState.SUBMITTED,
            ProvisioningState.ACCEPTED,
            ProvisioningState.RUNNING,
        ) ||
        phase == PilotTaskPhase.COLLECTING ||
        taskState.delivery in setOf(
            DeliveryState.SUBMITTED,
            DeliveryState.CHECKS_PASSED,
            DeliveryState.CHECKS_FAILED,
            DeliveryState.REJECTED,
        ) ||
        taskState.patchStatus != PatchDeliveryStatus.NOT_RECEIVED
    ) {
        return TaskStatusLabel.SUBMITTED
    }
    return TaskStatusLabel.PROVISIONED
}

/**
 * Immutable contract revision row stored in `contract_revisions` (CON-7).
 */
data class ContractRevisionRecord(
    val taskId: String,
    val revision: Int,
    val digest: String,
    val contractJson: String,
    val frozen: Boolean,
    val wireVersion: String,
    val createdAtMillis: Long,
)

/**
 * The single persistence boundary and sole writer for provisioned task state (Stage 1 / PIR-003).
 *
 * Every mutation checks the expected `record_version` for optimistic concurrency and refuses
 * stale updates with [StaleRecordVersionException].
 */
interface ProvisionedTaskRepository {

    suspend fun load(taskId: String): ProvisionedTaskRecord?

    suspend fun listAll(): List<ProvisionedTaskRecord>

    suspend fun listContractRevisions(taskId: String): List<ContractRevisionRecord>

    suspend fun create(
        record: ProvisionedTaskRecord,
        eventKind: String = "task_provisioned",
        eventDetail: String = "Provisioned branch ${record.provisioned.branch}",
    ): ProvisionedTaskRecord

    suspend fun update(
        taskId: String,
        expectedRecordVersion: Long,
        eventKind: String,
        eventDetail: String,
        transform: (ProvisionedTaskRecord) -> ProvisionedTaskRecord,
    ): ProvisionedTaskRecord
}

/**
 * Room-backed implementation of [ProvisionedTaskRepository].
 *
 * Owns payload tables (`provisioned_tasks`, `contract_revisions`) while delegating all lifecycle
 * state mutations (`tasks`, `task_branches`, `execution_attempts`, `delivery_records`,
 * `task_operations`, `task_events`, `audit_ledger`) exclusively to [transitionBoundary].
 */
class RoomProvisionedTaskRepository(
    private val database: BuildBranchDatabase,
    transitionBoundary: TaskTransitionBoundary? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ProvisionedTaskRepository {

    private val boundary: TaskTransitionBoundary =
        transitionBoundary ?: RoomTaskTransitionBoundary(database = database, clock = clock)
    private val adapter = GuidedSetupTransitionAdapter(boundary)

    override suspend fun load(taskId: String): ProvisionedTaskRecord? {
        val task = database.taskDao().getById(taskId) ?: return null
        val row = database.provisionedTaskDao().getById(taskId) ?: return null
        return row.toRecord(task)
    }

    override suspend fun listAll(): List<ProvisionedTaskRecord> =
        database.provisionedTaskDao().listAll().mapNotNull { row ->
            val task = database.taskDao().getById(row.taskId) ?: return@mapNotNull null
            row.toRecord(task)
        }

    override suspend fun listContractRevisions(taskId: String): List<ContractRevisionRecord> =
        database.contractRevisionDao().listByTask(taskId).map { entity ->
            ContractRevisionRecord(
                taskId = entity.taskId,
                revision = entity.revision,
                digest = entity.digest,
                contractJson = entity.canonicalBytes.toString(Charsets.UTF_8),
                frozen = entity.frozen,
                wireVersion = entity.wireVersion,
                createdAtMillis = entity.createdAtMillis,
            )
        }

    override suspend fun create(
        record: ProvisionedTaskRecord,
        eventKind: String,
        eventDetail: String,
    ): ProvisionedTaskRecord = database.withTransaction {
        val now = clock()
        val existingTask = database.taskDao().getById(record.taskId)
        val existingProvisioned = database.provisionedTaskDao().getById(record.taskId)
        if (existingProvisioned != null) {
            throw StaleRecordVersionException(
                taskId = record.taskId,
                expectedVersion = 0L,
                actualVersion = existingTask?.recordVersion,
            )
        }

        val createdAt = existingTask?.createdAtMillis ?: record.createdAtMillis.takeIf { it > 0L } ?: now
        val updatedAt = maxOf(createdAt, now)
        val activeRevisionNumber = computeContractRevisionNumber(record)
        val phaseSnapshot = adapter.ensureProvisionedInBoundary(
            record = record,
            activeContractRevision = activeRevisionNumber,
            eventKind = eventKind,
            eventDetail = eventDetail,
        )
        persistContractRevisionIfNeeded(
            record = record,
            createdAtMillis = createdAt,
            updatedAtMillis = updatedAt,
        )
        val saved = record.copy(
            recordVersion = phaseSnapshot.recordVersion,
            phase = phaseSnapshot.phase.wireName,
            createdAtMillis = createdAt,
            updatedAtMillis = updatedAt,
        )
        persistProvisionedPayload(saved, updatedAt)
        saved
    }

    override suspend fun update(
        taskId: String,
        expectedRecordVersion: Long,
        eventKind: String,
        eventDetail: String,
        transform: (ProvisionedTaskRecord) -> ProvisionedTaskRecord,
    ): ProvisionedTaskRecord = database.withTransaction {
        val currentTask = database.taskDao().getById(taskId)
            ?: throw StaleRecordVersionException(taskId, expectedRecordVersion, null)
        if (currentTask.recordVersion != expectedRecordVersion) {
            throw StaleRecordVersionException(taskId, expectedRecordVersion, currentTask.recordVersion)
        }
        val currentProvisioned = database.provisionedTaskDao().getById(taskId)
            ?: throw IllegalStateException("Provisioned task '$taskId' has no provisioned_tasks row.")

        val currentRecord = currentProvisioned.toRecord(currentTask)
        val candidate = transform(currentRecord).copy(taskId = taskId)
        val now = maxOf(clock(), currentTask.updatedAtMillis)
        val activeRevisionNumber = computeContractRevisionNumber(candidate)
        val phaseSnapshot = adapter.applyUpdateTransitions(
            previous = currentRecord,
            candidate = candidate,
            expectedRecordVersion = expectedRecordVersion,
            activeContractRevision = activeRevisionNumber,
            eventKind = eventKind,
            eventDetail = eventDetail,
        )
        persistContractRevisionIfNeeded(
            record = candidate,
            createdAtMillis = currentTask.createdAtMillis,
            updatedAtMillis = now,
        )
        val updatedRecord = candidate.copy(
            taskId = taskId,
            recordVersion = phaseSnapshot.recordVersion,
            phase = phaseSnapshot.phase.wireName,
            createdAtMillis = currentTask.createdAtMillis,
            updatedAtMillis = now,
        )
        persistProvisionedPayload(updatedRecord, now)
        updatedRecord
    }

    private suspend fun persistProvisionedPayload(
        record: ProvisionedTaskRecord,
        updatedAtMillis: Long,
    ) {
        val provisioned = record.provisioned
        val (archiveLocation, archiveManifestJson) = ProvisionedTaskCodecs.encodeArchive(record.archive)

        database.provisionedTaskDao().upsert(
            ProvisionedTaskEntity(
                taskId = record.taskId,
                executionId = provisioned.executionId,
                repository = provisioned.repository,
                branch = provisioned.branch,
                title = provisioned.title,
                baseCommitSha = provisioned.baseCommitSha,
                branchHeadSha = provisioned.branchHeadSha,
                templateRevision = provisioned.templateRevision,
                contractDigest = provisioned.contractDigest,
                writtenPathsJson = ProvisionedTaskCodecs.encodeStringList(provisioned.writtenPaths),
                deliverablesJson = ProvisionedTaskCodecs.encodeDeliverables(provisioned.deliverables),
                prompt = provisioned.prompt,
                provisioningState = provisioned.state.name,
                failure = provisioned.failure,
                frozenContractJson = record.frozenContractJson,
                selectedTransport = record.selectedTransport,
                deliveryText = record.deliveryText,
                patchText = record.patchText,
                patchInputMethod = record.patchInputMethod.name,
                patchAttempt = record.patchAttempt,
                commitSha = record.commitSha,
                uploadedBy = record.uploadedBy,
                attestationJson = ProvisionedTaskCodecs.encodeAttestation(record.attestation),
                archiveLocation = archiveLocation,
                archiveManifestJson = archiveManifestJson,
                executionState = record.taskState.execution.name,
                deliveryState = record.taskState.delivery.name,
                repositoryState = record.taskState.repository.name,
                patchStatus = record.taskState.patchStatus.name,
                lastPatchMetadataJson = ProvisionedTaskCodecs.encodePatchMetadata(record.lastPatchMetadata),
                patchAuditEventsJson = ProvisionedTaskCodecs.encodeAuditEvents(record.patchAuditEvents),
                stagedPatchFilesJson = ProvisionedTaskCodecs.encodeStagedPatchFiles(record.stagedPatchFiles),
                updatedAtMillis = updatedAtMillis,
            ),
        )
    }

    private suspend fun computeContractRevisionNumber(record: ProvisionedTaskRecord): Int {
        val existingRevisions = database.contractRevisionDao().listByTask(record.taskId)
        val matchingRevision = existingRevisions.firstOrNull { it.digest == record.provisioned.contractDigest }
        val frozenJson = record.frozenContractJson
        return if (!frozenJson.isNullOrBlank() && matchingRevision == null) {
            (existingRevisions.maxOfOrNull { it.revision } ?: 0) + 1
        } else {
            matchingRevision?.revision ?: (existingRevisions.maxOfOrNull { it.revision } ?: 1)
        }
    }

    private suspend fun persistContractRevisionIfNeeded(
        record: ProvisionedTaskRecord,
        createdAtMillis: Long,
        updatedAtMillis: Long,
    ): Int {
        val frozenJson = record.frozenContractJson
        val existingRevisions = database.contractRevisionDao().listByTask(record.taskId)
        val matchingRevision = existingRevisions.firstOrNull { it.digest == record.provisioned.contractDigest }
        return if (!frozenJson.isNullOrBlank() && matchingRevision == null) {
            val nextRevision = (existingRevisions.maxOfOrNull { it.revision } ?: 0) + 1
            database.contractRevisionDao().insert(
                ContractRevisionEntity(
                    taskId = record.taskId,
                    revision = nextRevision,
                    digest = record.provisioned.contractDigest,
                    canonicalBytes = frozenJson.toByteArray(Charsets.UTF_8),
                    frozen = ProvisionedTaskCodecs.isFrozenContract(frozenJson),
                    wireVersion = ProvisionedTaskCodecs.extractContractWireVersion(frozenJson),
                    createdAtMillis = if (nextRevision > 1) updatedAtMillis else createdAtMillis,
                ),
            )
            nextRevision
        } else {
            matchingRevision?.revision ?: (existingRevisions.maxOfOrNull { it.revision } ?: 1)
        }
    }

    private fun ProvisionedTaskEntity.toRecord(task: TaskEntity): ProvisionedTaskRecord =
        ProvisionedTaskRecord(
            taskId = taskId,
            recordVersion = task.recordVersion,
            phase = task.phase,
            provisioned = ProvisionedTask(
                taskId = taskId,
                executionId = executionId,
                repository = repository,
                branch = branch,
                title = title,
                baseCommitSha = baseCommitSha,
                templateRevision = templateRevision,
                contractDigest = contractDigest,
                writtenPaths = ProvisionedTaskCodecs.decodeStringList(writtenPathsJson),
                deliverables = ProvisionedTaskCodecs.decodeDeliverables(deliverablesJson),
                prompt = prompt,
                state = runCatching { ProvisioningState.valueOf(provisioningState) }
                    .getOrDefault(ProvisioningState.PROVISIONED),
                failure = failure,
                branchHeadSha = branchHeadSha,
            ),
            taskState = TaskState(
                execution = runCatching { ExecutionState.valueOf(executionState) }
                    .getOrDefault(ExecutionState.READY),
                delivery = runCatching { DeliveryState.valueOf(deliveryState) }
                    .getOrDefault(DeliveryState.PENDING),
                repository = runCatching { RepositoryState.valueOf(repositoryState) }
                    .getOrDefault(RepositoryState.BRANCH_CREATED),
                patchStatus = runCatching { PatchDeliveryStatus.valueOf(patchStatus) }
                    .getOrDefault(PatchDeliveryStatus.NOT_RECEIVED),
            ),
            frozenContractJson = frozenContractJson,
            selectedTransport = selectedTransport,
            deliveryText = deliveryText,
            patchText = patchText,
            patchInputMethod = runCatching { PatchInputMethod.valueOf(patchInputMethod) }
                .getOrDefault(PatchInputMethod.PASTE),
            patchAttempt = patchAttempt,
            commitSha = commitSha,
            uploadedBy = uploadedBy,
            attestation = ProvisionedTaskCodecs.decodeAttestation(attestationJson),
            archive = ProvisionedTaskCodecs.decodeArchive(archiveLocation, archiveManifestJson),
            lastPatchMetadata = ProvisionedTaskCodecs.decodePatchMetadata(lastPatchMetadataJson),
            patchAuditEvents = ProvisionedTaskCodecs.decodeAuditEvents(patchAuditEventsJson),
            stagedPatchFiles = ProvisionedTaskCodecs.decodeStagedPatchFiles(stagedPatchFilesJson),
            createdAtMillis = task.createdAtMillis,
            updatedAtMillis = updatedAtMillis,
        )
}

/**
 * Pure in-memory implementation of [ProvisionedTaskRepository] preserving identical
 * optimistic-concurrency, contract-revision, and transition-boundary semantics for unit tests.
 */
class InMemoryProvisionedTaskRepository(
    private val transitionBoundary: TaskTransitionBoundary? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ProvisionedTaskRepository {

    private val mutex = Mutex()
    private val records = linkedMapOf<String, ProvisionedTaskRecord>()
    private val revisions = linkedMapOf<String, MutableList<ContractRevisionRecord>>()
    private val adapter = transitionBoundary?.let(::GuidedSetupTransitionAdapter)

    override suspend fun load(taskId: String): ProvisionedTaskRecord? = mutex.withLock {
        records[taskId]
    }

    override suspend fun listAll(): List<ProvisionedTaskRecord> = mutex.withLock {
        records.values.sortedByDescending { it.updatedAtMillis }
    }

    override suspend fun listContractRevisions(taskId: String): List<ContractRevisionRecord> = mutex.withLock {
        revisions[taskId].orEmpty().sortedByDescending { it.revision }
    }

    override suspend fun create(
        record: ProvisionedTaskRecord,
        eventKind: String,
        eventDetail: String,
    ): ProvisionedTaskRecord = mutex.withLock {
        val existing = records[record.taskId]
        if (existing != null) {
            throw StaleRecordVersionException(record.taskId, 0L, existing.recordVersion)
        }
        val now = clock()
        val createdAt = record.createdAtMillis.takeIf { it > 0L } ?: now
        val activeRevision = recordRevisionIfNeeded(record, createdAt)
        val created = if (adapter != null) {
            val phaseSnapshot = adapter.ensureProvisionedInBoundary(
                record = record,
                activeContractRevision = activeRevision,
                eventKind = eventKind,
                eventDetail = eventDetail,
            )
            record.copy(
                recordVersion = phaseSnapshot.recordVersion,
                phase = phaseSnapshot.phase.wireName,
                createdAtMillis = createdAt,
                updatedAtMillis = now,
            )
        } else {
            val phase = derivePilotPhase(
                provisioned = record.provisioned,
                taskState = record.taskState,
                commitSha = record.commitSha,
                deliveryText = record.deliveryText,
                patchText = record.patchText,
                archiveVerified = record.taskState.execution == ExecutionState.COMPLETED,
            )
            record.copy(
                recordVersion = 1L,
                phase = phase,
                createdAtMillis = createdAt,
                updatedAtMillis = now,
            )
        }
        records[record.taskId] = created
        created
    }

    override suspend fun update(
        taskId: String,
        expectedRecordVersion: Long,
        eventKind: String,
        eventDetail: String,
        transform: (ProvisionedTaskRecord) -> ProvisionedTaskRecord,
    ): ProvisionedTaskRecord = mutex.withLock {
        val current = records[taskId]
            ?: throw StaleRecordVersionException(taskId, expectedRecordVersion, null)
        if (current.recordVersion != expectedRecordVersion) {
            throw StaleRecordVersionException(taskId, expectedRecordVersion, current.recordVersion)
        }
        val candidate = transform(current).copy(taskId = taskId)
        val now = maxOf(clock(), current.updatedAtMillis)
        val activeRevision = recordRevisionIfNeeded(candidate, now)
        val updated = if (adapter != null) {
            val phaseSnapshot = adapter.applyUpdateTransitions(
                previous = current,
                candidate = candidate,
                expectedRecordVersion = expectedRecordVersion,
                activeContractRevision = activeRevision,
                eventKind = eventKind,
                eventDetail = eventDetail,
            )
            candidate.copy(
                taskId = taskId,
                recordVersion = phaseSnapshot.recordVersion,
                phase = phaseSnapshot.phase.wireName,
                createdAtMillis = current.createdAtMillis,
                updatedAtMillis = now,
            )
        } else {
            val nextPhase = candidate.phase.takeIf { it == PilotTaskPhase.ABORTED }
                ?: derivePilotPhase(
                    provisioned = candidate.provisioned,
                    taskState = candidate.taskState,
                    commitSha = candidate.commitSha,
                    deliveryText = candidate.deliveryText,
                    patchText = candidate.patchText,
                    archiveVerified = candidate.taskState.execution == ExecutionState.COMPLETED ||
                        candidate.taskState.patchStatus == PatchDeliveryStatus.ARTIFACTS_VERIFIED,
                    aborted = candidate.phase == PilotTaskPhase.ABORTED,
                )
            candidate.copy(
                taskId = taskId,
                recordVersion = expectedRecordVersion + 1L,
                phase = nextPhase,
                createdAtMillis = current.createdAtMillis,
                updatedAtMillis = now,
            )
        }
        records[taskId] = updated
        updated
    }

    private fun recordRevisionIfNeeded(
        record: ProvisionedTaskRecord,
        timestampMillis: Long,
    ): Int {
        val list = revisions.getOrPut(record.taskId) { mutableListOf() }
        val matching = list.firstOrNull { it.digest == record.provisioned.contractDigest }
        val frozenJson = record.frozenContractJson?.takeIf { it.isNotBlank() }
        if (frozenJson != null && matching == null) {
            val nextRevision = (list.maxOfOrNull { it.revision } ?: 0) + 1
            list += ContractRevisionRecord(
                taskId = record.taskId,
                revision = nextRevision,
                digest = record.provisioned.contractDigest,
                contractJson = frozenJson,
                frozen = ProvisionedTaskCodecs.isFrozenContract(frozenJson),
                wireVersion = ProvisionedTaskCodecs.extractContractWireVersion(frozenJson),
                createdAtMillis = timestampMillis,
            )
            return nextRevision
        }
        return matching?.revision ?: (list.maxOfOrNull { it.revision } ?: 1)
    }
}
