package com.inscopexlabs.gitana.bbranch.data.journal

import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.TaskEventEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskOperationEntity
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationOutcomeState
import com.inscopexlabs.gitana.bbranch.provision.OperationRecord
import com.inscopexlabs.gitana.bbranch.provision.OperationType

/**
 * Room-backed [OperationJournal] (P2.4).
 *
 * Rows live in `task_operations`; material changes are also appended to `task_events`.
 * On [markUncertainOnRestart], every STARTED row becomes OUTCOME_UNKNOWN with disposition restart.
 */
class RoomOperationJournal(
    private val database: BuildBranchDatabase,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : OperationJournal {

    private val operations get() = database.taskOperationDao()
    private val events get() = database.taskEventDao()

    override suspend fun isDone(operationId: String): Boolean =
        operations.getByOperationId(operationId)?.state == OperationOutcomeState.SUCCEEDED.wireName

    override suspend fun detail(operationId: String): String? =
        operations.getByOperationId(operationId)?.detail

    override suspend fun record(operationId: String, detail: String) {
        val existing = operations.getByOperationId(operationId)
            ?: error("Cannot record success for unknown operation $operationId; recordIntent first.")
        val updated = existing.copy(
            state = OperationOutcomeState.SUCCEEDED.wireName,
            outcomeAtMillis = clock(),
            detail = detail,
        )
        operations.update(updated)
        appendEvent(existing.taskId, "operation_succeeded", operationId, detail)
    }

    override suspend fun recordFailure(operationId: String, detail: String) {
        val existing = operations.getByOperationId(operationId)
            ?: error("Cannot record failure for unknown operation $operationId; recordIntent first.")
        operations.update(
            existing.copy(
                state = OperationOutcomeState.FAILED.wireName,
                outcomeAtMillis = clock(),
                detail = detail,
            ),
        )
        appendEvent(existing.taskId, "operation_failed", operationId, detail)
    }

    override suspend fun doneOperations(): List<String> =
        database.taskOperationDao()
            .listByState(OperationOutcomeState.SUCCEEDED.wireName)
            .map { it.operationId }

    override suspend fun recordIntent(intent: OperationIntent) {
        val existing = operations.getByOperationId(intent.operationId)
        if (existing != null) {
            if (existing.state == OperationOutcomeState.SUCCEEDED.wireName) return
            operations.update(
                existing.copy(
                    state = OperationOutcomeState.STARTED.wireName,
                    intentAtMillis = intent.recordedAtMillis.takeIf { it > 0 } ?: clock(),
                    outcomeAtMillis = null,
                    detail = null,
                    operationType = intent.operationType.wireName,
                ),
            )
        } else {
            operations.insert(
                TaskOperationEntity(
                    taskId = intent.taskId,
                    operationId = intent.operationId,
                    operationType = intent.operationType.wireName,
                    state = OperationOutcomeState.STARTED.wireName,
                    intentAtMillis = intent.recordedAtMillis.takeIf { it > 0 } ?: clock(),
                    outcomeAtMillis = null,
                    detail = null,
                ),
            )
        }
        appendEvent(intent.taskId, "operation_intent", intent.operationId, intent.operationType.wireName)
    }

    override suspend fun intent(operationId: String): OperationIntent? {
        val row = operations.getByOperationId(operationId) ?: return null
        if (row.state != OperationOutcomeState.STARTED.wireName) return null
        return OperationIntent(
            operationId = row.operationId,
            taskId = row.taskId,
            operationType = OperationType.fromWire(row.operationType) ?: OperationType.CREATE_BRANCH,
            repository = "",
            branch = "",
            baseSha = "",
            recordedAtMillis = row.intentAtMillis ?: 0L,
        )
    }

    override suspend fun pendingIntents(): List<OperationIntent> {
        // Without a global STARTED query, rely on markUncertain and task-scoped access.
        // Implemented via listStarted on the DAO.
        return database.taskOperationDao().listByState(OperationOutcomeState.STARTED.wireName).map { row ->
            OperationIntent(
                operationId = row.operationId,
                taskId = row.taskId,
                operationType = OperationType.fromWire(row.operationType) ?: OperationType.CREATE_BRANCH,
                repository = "",
                branch = "",
                baseSha = "",
                recordedAtMillis = row.intentAtMillis ?: 0L,
            )
        }
    }

    override suspend fun detailsWithPrefix(prefix: String): Map<String, String> =
        database.taskOperationDao().listByOperationIdPrefix(prefix)
            .mapNotNull { row -> row.detail?.let { row.operationId to it } }
            .toMap()

    override suspend fun state(operationId: String): OperationOutcomeState? =
        operations.getByOperationId(operationId)?.state?.let { OperationOutcomeState.fromWire(it) }

    override suspend fun recordsForTask(taskId: String): List<OperationRecord> =
        operations.listByTask(taskId).map { row ->
            OperationRecord(
                operationId = row.operationId,
                taskId = row.taskId,
                operationType = row.operationType,
                state = OperationOutcomeState.fromWire(row.state) ?: OperationOutcomeState.STARTED,
                disposition = dispositionFromDetail(row.detail),
                detail = row.detail,
                intentAtMillis = row.intentAtMillis,
                outcomeAtMillis = row.outcomeAtMillis,
            )
        }

    override suspend fun markUncertainOnRestart(): Int {
        val started = database.taskOperationDao().listByState(OperationOutcomeState.STARTED.wireName)
        started.forEach { row ->
            operations.update(
                row.copy(
                    state = OperationOutcomeState.OUTCOME_UNKNOWN.wireName,
                    outcomeAtMillis = clock(),
                    detail = "OUTCOME_UNKNOWN: restart; disposition=${OperationDisposition.RESTART.wireName}",
                ),
            )
            appendEvent(row.taskId, "operation_outcome_unknown", row.operationId, "restart")
        }
        return started.size
    }

    private suspend fun appendEvent(taskId: String, kind: String, operationId: String, detail: String) {
        events.insert(
            TaskEventEntity(
                taskId = taskId,
                kind = kind,
                payloadJson = """{"operationId":"$operationId","detail":${jsonString(detail)}}""",
                recordedAtMillis = clock(),
            ),
        )
    }

    private fun dispositionFromDetail(detail: String?): OperationDisposition? {
        if (detail == null) return null
        return when {
            detail.contains("disposition=${OperationDisposition.RESTART.wireName}") ->
                OperationDisposition.RESTART
            detail.startsWith("OUTCOME_UNKNOWN") -> OperationDisposition.RESTART
            else -> null
        }
    }

    private fun jsonString(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
