package com.inscopexlabs.gitana.bbranch.application

import androidx.room.withTransaction
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.toJson
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.DeliveryRecordEntity
import com.inscopexlabs.gitana.bbranch.data.database.ExecutionAttemptEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEventEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskOperationEntity
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionError
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.ledger.LedgerRedactor
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition

/**
 * Shared transactional execution, optimistic locking, redaction, ledger appending,
 * and entity-to-snapshot mapping helpers for [RoomTaskTransitionBoundary].
 */
internal class TaskTransitionSupport(
    private val database: BuildBranchDatabase,
    private val clock: () -> Long,
    private val extraSecretsProvider: () -> Collection<String>,
) {
    suspend fun <T> runTransactional(block: suspend () -> T): TransitionResult<T> = try {
        TransitionResult.Applied(database.withTransaction { block() })
    } catch (rejected: TransitionRejectedException) {
        TransitionResult.Rejected(rejected.error)
    }

    suspend fun requireTaskAtVersion(taskId: String, expectedVersion: Long): TaskEntity {
        val task = database.taskDao().getById(taskId) ?: reject(TransitionError.TaskNotFound(taskId))
        if (task.recordVersion != expectedVersion) {
            reject(TransitionError.VersionConflict(taskId, expectedVersion, task.recordVersion))
        }
        return task
    }

    fun requireProfile(task: TaskEntity): TaskProfile =
        TaskProfile.fromWire(task.profile)
            ?: reject(TransitionError.InvalidInput("Unknown task profile '${task.profile}' for task '${task.taskId}'."))

    suspend fun bumpTaskVersion(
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

    suspend fun appendEventAndLedger(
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

    fun redact(value: String): String = LedgerRedactor.redact(value, extraSecretsProvider())

    fun redactOrNull(value: String?): String? = LedgerRedactor.redactOrNull(value, extraSecretsProvider())

    fun buildOperationDetail(detail: String?, disposition: OperationDisposition?): String? =
        when {
            disposition == null -> detail
            detail.isNullOrBlank() -> "disposition=${disposition.wireName}"
            detail.contains("disposition=${disposition.wireName}") -> detail
            else -> "$detail; disposition=${disposition.wireName}"
        }

    fun nextTimestamp(previousMillis: Long): Long = maxOf(clock(), previousMillis)

    fun reject(error: TransitionError): Nothing = throw TransitionRejectedException(error)

    /** Reads a branch row, including the ownership words that the migration stores (§14.2). */
    fun storedBranchState(value: String): BranchState? = when (value) {
        "OWNED" -> BranchState.PRESENT
        "UNVERIFIED" -> BranchState.UNKNOWN
        else -> BranchState.fromWire(value)
    }

    fun parseDisposition(detail: String?): OperationDisposition? {
        if (detail.isNullOrBlank()) return null
        val match = DISPOSITION_REGEX.find(detail)?.groupValues?.getOrNull(1) ?: return null
        return OperationDisposition.entries.firstOrNull { it.wireName == match }
    }

    fun ExecutionAttemptEntity.toSnapshot(state: AttemptState): AttemptSnapshot = AttemptSnapshot(
        taskId = taskId,
        attemptId = attemptId,
        attemptNumber = attemptNumber,
        state = state,
        contractRevision = contractRevision,
        contractDigest = contractDigest,
        issueBaseSha = issueBaseSha,
        assuranceLevel = assuranceLevel,
    )

    fun DeliveryRecordEntity.toSnapshot(state: DeliveryLifecycleState): DeliverySnapshot = DeliverySnapshot(
        taskId = taskId,
        deliveryId = deliveryId,
        mode = mode,
        target = target,
        deliveryBaseSha = deliveryBaseSha,
        commitSha = commitSha,
        pullRequestNumber = pullRequestNumber,
        state = state,
    )

    fun TaskOperationEntity.toSnapshot(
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

    private class TransitionRejectedException(val error: TransitionError) : RuntimeException(error.message)

    companion object {
        private val DISPOSITION_REGEX = Regex("""disposition=([a-z_]+)""")
    }
}
