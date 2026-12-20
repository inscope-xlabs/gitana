package com.inscopexlabs.gitana.bbranch.data.migration

import androidx.room.withTransaction
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.migration.MigrationConstants.MIGRATION_DIR
import com.inscopexlabs.gitana.bbranch.data.migration.MigrationConstants.MIGRATION_MARKER_FILE
import com.inscopexlabs.gitana.bbranch.data.migration.MigrationConstants.PROFILE_DOSSIER
import com.inscopexlabs.gitana.bbranch.data.migration.MigrationConstants.PROFILE_SINGLE_BRANCH
import com.inscopexlabs.gitana.bbranch.data.repository.ChainHealthStatus
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionHelpers
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionReport
import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjector
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.v31.records.FileTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import java.io.File

/**
 * Non-destructive, idempotent migrator from legacy `<filesDir>/bbranch/` file stores into
 * [BuildBranchDatabase] (`P2.6`, Spec §14, `ADD-002`, `MIG-1`..`MIG-5`).
 *
 * Classification: Standard 1, Stage 3 (Error and Edge-Case Handling).
 *
 * Guarantees:
 * - Legacy source directories (`task/`, `artifacts/`, `<taskId>/`, `drafts/`, `contracts/`,
 *   `templates/`, `repositories/`, `operations/`, `archive/`, `v31/`) are opened strictly
 *   read-only and are never modified or deleted (`MIG-5`).
 * - Published contract digests are checked against verbatim `contract_json` UTF-8 bytes without
 *   re-serialising (`CON-2`, `CON-3`).
 * - Interrupted migrations before `migration/migration-v1.done` is written remain safely
 *   re-runnable without duplicating tasks, revisions, artifacts, operations, or events (`MIG-3`).
 */
class LegacyStorageMigrator(
    private val rootDirectory: File,
    private val database: BuildBranchDatabase,
    private val trustedRecordStore: TrustedRecordStore? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    fun hasCompletedMarker(): Boolean = markerFile().isFile

    /**
     * Imports legacy on-device Build Branch records into [database].
     *
     * When `migration/migration-v1.done` already exists and [forceReimport] is false, returns
     * immediately without scanning or writing.
     */
    suspend fun migrate(forceReimport: Boolean = false): MigrationReport {
        if (hasCompletedMarker() && !forceReimport) {
            return MigrationReport(
                skippedAlreadyMigrated = true,
                completionMarkerWritten = true,
            )
        }

        val issues = mutableListOf<MigrationIssue>()
        val preservedCorrupt = linkedSetOf<String>()

        // 1. Validate v31/operators.json read-only without modifying or importing credentials/secrets.
        val operatorsFile = File(File(rootDirectory, "v31"), "operators.json")
        LegacySourceParsers.validateOperatorDirectoryFile(operatorsFile)?.let { issue ->
            issues += issue
            preservedCorrupt += issue.sourcePath
        }

        // 2. Project v31/trusted-records.jsonl first via P2.5 projector (PER-2, PER-4).
        val trustedFile = File(File(rootDirectory, "v31"), "trusted-records.jsonl")
        val effectiveStore = trustedRecordStore ?: FileTrustedRecordStore(trustedFile)
        val trustedReport = projectTrustedRecords(effectiveStore, trustedFile, issues, preservedCorrupt)

        // 3. Parse PoC task/task.txt read-only.
        val taskFile = File(File(rootDirectory, "task"), "task.txt")
        val pocTask: BuildBranchTask? = if (taskFile.isFile) {
            when (val parsed = LegacySourceParsers.parseTaskTxtStrict(taskFile)) {
                is ParseOutcome.Success -> parsed.value
                is ParseOutcome.Failure -> {
                    issues += parsed.issue
                    preservedCorrupt += parsed.issue.sourcePath
                    null
                }
            }
        } else {
            null
        }

        // 4. Parse Guided Setup drafts/*.json and contracts/*.json read-only.
        val parsedDrafts = mutableListOf<Pair<File, TaskSetupDraft>>()
        val draftsDir = File(rootDirectory, "drafts")
        if (draftsDir.isDirectory) {
            draftsDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".json") }
                ?.sortedBy { it.name }
                ?.forEach { draftFile ->
                    when (val parsed = LegacySourceParsers.parseDraftStrict(draftFile)) {
                        is ParseOutcome.Success -> parsedDrafts += draftFile to parsed.value
                        is ParseOutcome.Failure -> {
                            issues += parsed.issue
                            preservedCorrupt += parsed.issue.sourcePath
                        }
                    }
                }
        }

        val contractsByTask = linkedMapOf<String, ParsedPublishedContract>()
        var contractCollisions = 0
        val contractsDir = File(rootDirectory, "contracts")
        if (contractsDir.isDirectory) {
            contractsDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".json") }
                ?.sortedBy { it.name }
                ?.forEach { contractFile ->
                    when (val parsed = LegacySourceParsers.parsePublishedContractStrict(contractFile)) {
                        is ParseOutcome.Success -> {
                            val contract = parsed.value
                            val taskId = contract.published.taskId
                            if (!contract.digestMatches) {
                                preservedCorrupt += contractFile.absolutePath
                            }
                            if (taskId in contractsByTask) {
                                contractCollisions++
                                preservedCorrupt += contractFile.absolutePath
                                issues += MigrationIssue(
                                    sourcePath = contractFile.absolutePath,
                                    taskId = taskId,
                                    severity = MigrationSeverity.COLLISION_ATTENTION,
                                    message = "Multiple published contract files claim task '$taskId'; preserved without overwrite (MIG-1).",
                                )
                            } else {
                                contractsByTask[taskId] = contract
                            }
                        }
                        is ParseOutcome.Failure -> {
                            issues += parsed.issue
                            preservedCorrupt += parsed.issue.sourcePath
                        }
                    }
                }
        }

        // 5. Scan artifacts/<taskId>/*.record, <taskId>/ payloads, and archive/<taskId>/... read-only.
        val pocExecutionIdByTask = buildMap {
            if (pocTask != null && pocTask.executionId.isNotBlank()) {
                put(pocTask.taskId, pocTask.executionId)
            }
        }
        val eventWriter = MigrationEventWriter(database)
        val taskContractImporter = LegacyTaskAndContractImporter(database, eventWriter, clock)
        val artifactOpImporter = LegacyArtifactAndOperationImporter(rootDirectory, database, eventWriter, clock)

        val scannedArtifacts = artifactOpImporter.scanAndVerifyFilesOnDisk(pocExecutionIdByTask)
        issues += scannedArtifacts.parseIssues
        preservedCorrupt += scannedArtifacts.preservedCorruptFiles

        // 6. Classify operations/*.intent & *.done under ADD-002 / PIR-009.
        val knownTaskIds = collectKnownTaskIds(pocTask, parsedDrafts, contractsByTask, effectiveStore)
        val digestToTaskId = buildDigestToTaskMap(pocTask, parsedDrafts, contractsByTask)
        val responseToTaskId = runCatching {
            TrustedRecordProjectionHelpers.buildResponseToTaskMap(effectiveStore.inspectChain().records)
        }.getOrDefault(emptyMap())

        val journalScan = OperationJournalClassifier().scanDirectory(
            operationsDir = File(rootDirectory, "operations"),
            knownTaskIds = knownTaskIds,
            digestToTaskId = digestToTaskId,
            responseToTaskId = responseToTaskId,
        )
        issues += journalScan.issues
        preservedCorrupt += journalScan.preservedCorruptFiles

        val journalByTask = journalScan.entries
            .filter { !it.taskId.isNullOrBlank() }
            .groupBy { it.taskId!! }

        // 7. Apply single atomic Room import transaction (MIG-3).
        val pocCounts = LegacyTaskAndContractImporter.MutableTaskCounts()
        lateinit var guidedCounts: GuidedSetupImportResult
        lateinit var artifactCounts: LegacyArtifactAndOperationImporter.ArtifactImportCounts
        lateinit var journalCounts: LegacyArtifactAndOperationImporter.JournalImportCounts

        database.withTransaction {
            if (pocTask != null) {
                val hasCollected = scannedArtifacts.collectedRecords.any {
                    it.taskId == pocTask.taskId && it.admissionStatus == "VERIFIED"
                }
                taskContractImporter.importPocTask(
                    task = pocTask,
                    taskFile = taskFile,
                    archiveVerified = scannedArtifacts.verifiedArchiveByTask[pocTask.taskId],
                    hasCollectedArtifacts = hasCollected,
                    journalEntries = journalByTask[pocTask.taskId].orEmpty(),
                    issues = issues,
                    resultCounts = pocCounts,
                )
            }

            guidedCounts = taskContractImporter.importGuidedSetupTasks(
                drafts = parsedDrafts,
                contractsByTaskId = contractsByTask,
                archivesVerifiedByTask = scannedArtifacts.verifiedArchiveByTask,
                journalEntriesByTask = journalByTask,
                issues = issues,
            )

            artifactCounts = artifactOpImporter.importArtifactsAndArchivesInTransaction(
                scanned = scannedArtifacts,
                issues = issues,
            )

            journalCounts = artifactOpImporter.importJournalEntriesInTransaction(
                entries = journalScan.entries,
                issues = issues,
            )

            recordTaskAttentionEventsInTransaction(issues, eventWriter)
        }

        // 8. Keep the findings that belong to no task, so they outlive this report (MIG-4, PIR-024).
        persistNonTaskIssues(issues)

        // 9. Persist the atomic completion marker only after the DB transaction succeeded and nothing is
        //    left unresolved (MIG-3, MIG-5, PIR-024). A preserved source or a colliding ID may be repaired,
        //    and a marker would make the next run skip it. Imports are idempotent, so a repeat is safe.
        val totalConflicts = pocCounts.conflictsDetected +
            guidedCounts.conflictsDetected +
            journalCounts.conflicts +
            contractCollisions
        val deferredReason = when {
            preservedCorrupt.isNotEmpty() ->
                "${preservedCorrupt.size} source(s) preserved as unreadable or inconsistent; the next run imports again."
            totalConflicts > 0 ->
                "$totalConflicts collision(s) need an operator decision; the next run imports again."
            else -> null
        }
        val markerWritten = deferredReason == null && writeCompletionMarkerAtomically()

        return MigrationReport(
            skippedAlreadyMigrated = false,
            completionMarkerWritten = markerWritten,
            tasksImported = pocCounts.tasksImported + guidedCounts.tasksImported,
            tasksUpdated = pocCounts.tasksUpdated + guidedCounts.tasksUpdated,
            contractRevisionsImported = guidedCounts.contractRevisionsImported,
            legacyReadOnlyContracts = guidedCounts.legacyReadOnlyContracts,
            attemptsImported = pocCounts.attemptsImported,
            branchesImported = pocCounts.branchesImported + guidedCounts.branchesImported,
            artifactsVerifiedAndImported = artifactCounts.verifiedArtifacts,
            artifactsFlagged = artifactCounts.flaggedArtifacts,
            archivesVerified = artifactCounts.archivesVerified,
            archivesFlagged = artifactCounts.archivesFlagged,
            operationsSucceeded = journalCounts.succeeded,
            operationsFailed = journalCounts.failed,
            operationsOutcomeUnknown = journalCounts.unknown,
            operationsFlaggedUnrecognized = journalCounts.flagged,
            trustedRecordProjection = trustedReport,
            conflictsDetected = pocCounts.conflictsDetected +
                guidedCounts.conflictsDetected +
                journalCounts.conflicts +
                contractCollisions,
            issues = issues,
            preservedCorruptFiles = preservedCorrupt.toList(),
            completionDeferredReason = deferredReason,
        )
    }

    /**
     * Writes every finding that names no task to the ledger subject [MigrationConstants.LEDGER_SUBJECT].
     * A finding already recorded with the same text and source is not recorded again, so repeated runs
     * add nothing. The text is capped; no file content is copied.
     */
    private suspend fun persistNonTaskIssues(issues: List<MigrationIssue>) {
        val findings = issues.filter { it.taskId == null && it.severity != MigrationSeverity.INFO }
        if (findings.isEmpty()) return
        val ledger = RoomAuditLedger(database.auditLedgerDao(), clock = clock)
        val known = ledger.entries(MigrationConstants.LEDGER_SUBJECT)
            .map { it.summary + "|" + it.detail }
            .toMutableSet()
        findings.forEach { issue ->
            val summary = issue.message.take(MigrationConstants.LEDGER_TEXT_LIMIT)
            val detail = "severity=${issue.severity.name}; source=${issue.sourcePath}"
                .take(MigrationConstants.LEDGER_TEXT_LIMIT)
            if (known.add(summary + "|" + detail)) {
                ledger.record(
                    taskId = MigrationConstants.LEDGER_SUBJECT,
                    category = LedgerCategory.SYSTEM,
                    event = "migration_issue",
                    summary = summary,
                    actor = "migration",
                    detail = detail,
                )
            }
        }
    }

    private suspend fun projectTrustedRecords(
        store: TrustedRecordStore,
        trustedFile: File,
        issues: MutableList<MigrationIssue>,
        preservedCorrupt: MutableSet<String>,
    ): TrustedRecordProjectionReport {
        val report = TrustedRecordProjector(store, database, clock).project()
        if (report.truncatedFinalLine != null) {
            preservedCorrupt += trustedFile.absolutePath
            issues += MigrationIssue(
                sourcePath = trustedFile.absolutePath,
                taskId = report.truncatedFinalLine.suspectedTaskId,
                severity = MigrationSeverity.CORRUPT_PRESERVED,
                message = "Truncated trailing line ${report.truncatedFinalLine.lineNumber} in trusted-records.jsonl preserved.",
            )
        }
        if (report.corruptLines.isNotEmpty() || report.status == ChainHealthStatus.BROKEN_CHAIN) {
            preservedCorrupt += trustedFile.absolutePath
            val scopeTask = report.affectedTaskIds.singleOrNull()
            val detail = report.problems.firstOrNull() ?: "Broken hash chain in trusted-records.jsonl."
            issues += MigrationIssue(
                sourcePath = trustedFile.absolutePath,
                taskId = scopeTask,
                severity = MigrationSeverity.CORRUPT_PRESERVED,
                message = detail,
            )
        }
        return report
    }

    private suspend fun collectKnownTaskIds(
        pocTask: BuildBranchTask?,
        drafts: List<Pair<File, TaskSetupDraft>>,
        contractsByTask: Map<String, ParsedPublishedContract>,
        store: TrustedRecordStore,
    ): Set<String> {
        val ids = linkedSetOf<String>()
        database.taskDao().listByProfile(PROFILE_SINGLE_BRANCH).forEach { ids += it.taskId }
        database.taskDao().listByProfile(PROFILE_DOSSIER).forEach { ids += it.taskId }
        pocTask?.let { ids += it.taskId }
        drafts.forEach { (_, draft) -> ids += draft.id }
        ids += contractsByTask.keys
        runCatching { store.inspectChain().records }.getOrNull()?.forEach { rec ->
            val obj = rec.payload as? JsonValue.Obj ?: return@forEach
            val tid = (obj.fields["task_id"] as? JsonValue.Text)?.value
            if (!tid.isNullOrBlank()) ids += tid
        }
        return ids
    }

    private suspend fun buildDigestToTaskMap(
        pocTask: BuildBranchTask?,
        drafts: List<Pair<File, TaskSetupDraft>>,
        contractsByTask: Map<String, ParsedPublishedContract>,
    ): Map<String, String> {
        val map = linkedMapOf<String, String>()
        pocTask?.contractDigest?.takeIf { it.isNotBlank() }?.let { map[it] = pocTask.taskId }
        drafts.forEach { (_, draft) ->
            draft.publishedDigest?.takeIf { it.isNotBlank() }?.let { map.putIfAbsent(it, draft.id) }
        }
        contractsByTask.forEach { (taskId, parsed) ->
            map[parsed.published.digest] = taskId
        }
        val existingTasks = database.taskDao().listByProfile(PROFILE_SINGLE_BRANCH) +
            database.taskDao().listByProfile(PROFILE_DOSSIER)
        for (task in existingTasks) {
            database.contractRevisionDao().listByTask(task.taskId).forEach { rev ->
                map.putIfAbsent(rev.digest, task.taskId)
            }
        }
        return map
    }

    private suspend fun recordTaskAttentionEventsInTransaction(
        issues: List<MigrationIssue>,
        eventWriter: MigrationEventWriter,
    ) {
        val now = clock()
        issues.asSequence()
            .filter { it.taskId != null && it.severity != MigrationSeverity.INFO }
            .groupBy { it.taskId!! }
            .forEach { (taskId, taskIssues) ->
                if (database.taskDao().getById(taskId) != null) {
                    val summary = taskIssues.joinToString("; ") { it.message }
                    eventWriter.appendIfMissing(
                        taskId = taskId,
                        migrationKey = "migration:attention:$taskId:${summary.hashCode()}",
                        eventKind = "migration_attention_required",
                        summary = summary,
                        recordedAtMillis = now,
                    )
                }
            }
    }

    private fun writeCompletionMarkerAtomically(): Boolean {
        val dir = File(rootDirectory, MIGRATION_DIR)
        if (!dir.exists() && !dir.mkdirs()) {
            return false
        }
        val marker = markerFile()
        val temp = File(dir, "$MIGRATION_MARKER_FILE.tmp")
        val content = Json.write(
            jsonObject(
                "version" to JsonValue.Num("1"),
                "completed_at_millis" to JsonValue.Num(clock().toString()),
            ),
        ) + "\n"
        temp.writeText(content, Charsets.UTF_8)
        val verified = runCatching { temp.readText(Charsets.UTF_8) == content }.getOrDefault(false)
        if (!verified) {
            temp.delete()
            return false
        }
        if (marker.exists()) {
            marker.delete()
        }
        if (!temp.renameTo(marker)) {
            temp.delete()
            return false
        }
        return marker.isFile
    }

    private fun markerFile(): File = File(File(rootDirectory, MIGRATION_DIR), MIGRATION_MARKER_FILE)
}
