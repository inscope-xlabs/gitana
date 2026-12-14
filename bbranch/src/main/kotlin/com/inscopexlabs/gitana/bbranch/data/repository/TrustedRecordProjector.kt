package com.inscopexlabs.gitana.bbranch.data.repository

import androidx.room.withTransaction
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.KIND_OPERATOR_GRANT
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.PROFILE_DOSSIER
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.buildOperatorNotices
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.buildResponseToTaskMap
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.parseIsoMillis
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers.resolveTaskId
import com.inscopexlabs.gitana.bbranch.v31.credential.CredentialRevocationRegistry
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore

/**
 * Idempotent projector from the [TrustedRecordStore] port (`PER-6`) into the Room orchestration
 * database (`PER-1`, `PER-2`, `PER-4`).
 *
 * Classification: Standard 1, Stage 3 (Error and Edge-Case Handling).
 *
 * Architectural boundaries:
 * - There is no transaction spanning both stores; trusted facts are appended to
 *   [TrustedRecordStore] first and projected idempotently by record ID (`PER-2`).
 * - Gates MUST read [TrustedRecordStore], never this projection (`PER-3`).
 * - Broken hash links and truncated trailing crash lines fail closed for affected tasks and are
 *   explicitly reported to the operator without deleting or discarding source lines (`PER-4`).
 */
class TrustedRecordProjector(
    private val store: TrustedRecordStore,
    private val database: BuildBranchDatabase,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    /**
     * Inspects the store chain and projects the verified intact prefix into [database]
     * idempotently inside a single Room transaction.
     */
    suspend fun project(): TrustedRecordProjectionReport {
        val inspection = store.inspectChain()
        val records = inspection.records
        val prefixEnd = inspection.brokenFromIndex ?: records.size

        val responseToTask = buildResponseToTaskMap(records)
        val affectedTaskIds = linkedSetOf<String>()
        val extraProblems = mutableListOf<String>()
        var storeWideDamage = false

        inspection.truncatedFinalLine?.let { truncated ->
            val hint = truncated.suspectedTaskId
            if (hint != null) affectedTaskIds += hint else storeWideDamage = true
        }
        inspection.corruptLines.forEach { corrupt ->
            val hint = corrupt.suspectedTaskId
            if (hint != null) affectedTaskIds += hint else storeWideDamage = true
        }

        var skippedDamaged = 0
        for (index in prefixEnd until records.size) {
            skippedDamaged++
            val damagedRecord = records[index]
            val taskId = resolveTaskId(damagedRecord, responseToTask)
            if (taskId != null) {
                affectedTaskIds += taskId
            } else if (damagedRecord.kind != KIND_OPERATOR_GRANT) {
                storeWideDamage = true
            }
        }

        var projectedApplied = 0
        var alreadyProjected = 0
        var globalSeen = 0

        database.withTransaction {
            val applier = TrustedRecordEntityProjectionApplier(database)

            for (index in 0 until prefixEnd) {
                val record = records[index]
                if (record.kind == KIND_OPERATOR_GRANT) {
                    globalSeen++
                    continue
                }
                val obj = record.payload.asObject()
                if (obj == null) {
                    extraProblems += "Record ${record.id} (${record.kind}) has a non-object payload."
                    storeWideDamage = true
                    continue
                }
                val taskId = resolveTaskId(record, responseToTask)
                if (taskId == null) {
                    if (record.kind == CredentialRevocationRegistry.ISSUED_KIND ||
                        record.kind == CredentialRevocationRegistry.REVOKED_KIND ||
                        record.kind == CredentialRevocationRegistry.RESPONSE_STATE_KIND
                    ) {
                        globalSeen++
                    } else {
                        extraProblems += "Record ${record.id} (${record.kind}) has no task_id and cannot be scoped."
                        storeWideDamage = true
                    }
                    continue
                }

                val knownEvents = applier.knownEventRecordIds(taskId)
                val alreadySeenEvent = record.id in knownEvents
                val isTaskDamaged = storeWideDamage || taskId in affectedTaskIds
                val recordedAtMillis = parseIsoMillis(record.recordedAt)

                if (record.kind == TaskBaselineRecord.KIND) {
                    val baseline = TaskBaselineRecord.fromJson(obj)
                    val baselineOk = applier.projectBaseline(
                        record = record,
                        baseline = baseline,
                        recordedAtMillis = recordedAtMillis,
                        isTaskDamaged = isTaskDamaged,
                        extraProblems = extraProblems,
                        affectedTaskIds = affectedTaskIds,
                    )
                    if (!baselineOk) continue
                    val inserted = applier.appendProjectedEventIfMissing(
                        taskId = taskId,
                        recordId = record.id,
                        eventKind = "trusted_task_baseline",
                        summary = "Baseline frozen on ${baseline.taskBranch} (${baseline.baseSha})",
                        recordHash = record.hash,
                        recordedAtMillis = recordedAtMillis,
                    )
                    if (inserted) projectedApplied++ else alreadyProjected++
                    continue
                }

                val existingTask = database.taskDao().getById(taskId)
                if (existingTask == null) {
                    affectedTaskIds += taskId
                    extraProblems += "Record ${record.id} (${record.kind}) for task $taskId has no task row or baseline."
                    continue
                }

                val eventInfo = applier.projectTaskScopedRecord(
                    existingTask = existingTask,
                    record = record,
                    obj = obj,
                    recordedAtMillis = recordedAtMillis,
                    alreadySeenEvent = alreadySeenEvent,
                    isTaskDamaged = isTaskDamaged,
                )

                val inserted = applier.appendProjectedEventIfMissing(
                    taskId = existingTask.taskId,
                    recordId = record.id,
                    eventKind = eventInfo.first,
                    summary = eventInfo.second,
                    recordHash = record.hash,
                    recordedAtMillis = recordedAtMillis,
                )
                if (inserted) projectedApplied++ else alreadyProjected++
            }

            val allProblems = inspection.problems + extraProblems
            if (allProblems.isNotEmpty() || inspection.truncatedFinalLine != null || inspection.corruptLines.isNotEmpty()) {
                val targets = linkedSetOf<String>().apply {
                    addAll(affectedTaskIds)
                    if (storeWideDamage) {
                        database.taskDao().listByProfile(PROFILE_DOSSIER).forEach { add(it.taskId) }
                    }
                }
                val damageKind = if (inspection.truncatedFinalLine != null &&
                    inspection.corruptLines.isEmpty() &&
                    inspection.brokenRecordIds.isEmpty() &&
                    inspection.brokenFromIndex == null
                ) {
                    "trusted_chain_truncated_tail"
                } else {
                    "trusted_chain_damaged"
                }
                val summary = allProblems.joinToString(" | ").ifBlank { "Trusted record chain damage detected." }
                val damageKey = "damage:" + sha256Hex("$damageKind:$summary".toByteArray(Charsets.UTF_8)).substring(0, 16)
                val noticeAt = clock()
                for (targetTaskId in targets) {
                    if (database.taskDao().getById(targetTaskId) != null) {
                        applier.appendProjectedEventIfMissing(
                            taskId = targetTaskId,
                            recordId = damageKey,
                            eventKind = damageKind,
                            summary = summary,
                            recordHash = "",
                            recordedAtMillis = noticeAt,
                        )
                    }
                }
            }
        }

        val allProblems = inspection.problems + extraProblems
        val status = when {
            inspection.brokenRecordIds.isNotEmpty() ||
                inspection.corruptLines.isNotEmpty() ||
                inspection.brokenFromIndex != null ||
                extraProblems.isNotEmpty() -> ChainHealthStatus.BROKEN_CHAIN
            inspection.truncatedFinalLine != null -> ChainHealthStatus.TRUNCATED_TAIL
            else -> ChainHealthStatus.INTACT
        }
        val notices = buildOperatorNotices(
            status = status,
            truncatedFinalLine = inspection.truncatedFinalLine,
            corruptLines = inspection.corruptLines,
            problems = allProblems,
            affectedTaskIds = affectedTaskIds,
            storeWideDamage = storeWideDamage,
        )

        return TrustedRecordProjectionReport(
            status = status,
            totalRecordsInspected = records.size,
            intactPrefixCount = prefixEnd,
            projectedRecordsApplied = projectedApplied,
            alreadyProjectedCount = alreadyProjected,
            skippedDamagedRecordCount = skippedDamaged,
            globalRecordsSeen = globalSeen,
            affectedTaskIds = affectedTaskIds,
            storeWideDamage = storeWideDamage,
            truncatedFinalLine = inspection.truncatedFinalLine,
            corruptLines = inspection.corruptLines,
            problems = allProblems,
            operatorNotices = notices,
        )
    }
}
