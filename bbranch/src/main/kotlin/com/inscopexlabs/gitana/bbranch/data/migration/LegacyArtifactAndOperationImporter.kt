package com.inscopexlabs.gitana.bbranch.data.migration

import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.data.database.ArtifactEntity
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.TaskOperationEntity
import com.inscopexlabs.gitana.bbranch.data.migration.MigrationConstants.KNOWN_SIBLING_DIRS
import java.io.File

internal data class ScannedArtifactsAndArchives(
    val collectedRecords: List<ArtifactVerificationItem>,
    val unreferencedFiles: List<UnreferencedArtifactItem>,
    val archiveVerifications: List<VerifiedArchiveBundle>,
    val verifiedArchiveByTask: Map<String, Boolean?>,
    val parseIssues: List<MigrationIssue>,
    val preservedCorruptFiles: List<String>,
)

internal data class ArtifactVerificationItem(
    val taskId: String,
    val attemptId: String?,
    val artifactId: String,
    val fileName: String,
    val resolvedFile: File?,
    val expectedSha256: String,
    val actualSha256: String?,
    val admissionStatus: String,
    val collectedAtMillis: Long,
    val mismatchMessage: String?,
    val recordSourceFile: File,
)

internal data class UnreferencedArtifactItem(
    val taskId: String,
    val attemptId: String?,
    val artifactId: String,
    val file: File,
    val sha256: String,
    val recordedAtMillis: Long,
)

internal data class VerifiedArchiveBundle(
    val taskId: String,
    val attemptId: String?,
    val manifestFile: File,
    val verified: Boolean,
    val items: List<ArchivedItemResult>,
    val problems: List<String>,
)

internal data class ArchivedItemResult(
    val artifactId: String,
    val path: String,
    val mediaType: String,
    val attemptId: String?,
    val storageRef: String?,
    val sha256: String,
    val admissionStatus: String,
)

/**
 * Verifies legacy artifacts, pre-P2.3/P2.3 archives, and imports `TaskOperationEntity` rows
 * idempotently without modifying or deleting any legacy files (`MIG-3`, `MIG-4`, `MIG-5`, `PIR-009`, `PIR-022`).
 */
internal class LegacyArtifactAndOperationImporter(
    private val rootDirectory: File,
    private val database: BuildBranchDatabase,
    private val eventWriter: MigrationEventWriter,
    private val clock: () -> Long,
) {

    fun scanAndVerifyFilesOnDisk(pocExecutionIdByTask: Map<String, String>): ScannedArtifactsAndArchives {
        val issues = mutableListOf<MigrationIssue>()
        val corruptFiles = mutableListOf<String>()
        val collectedItems = mutableListOf<ArtifactVerificationItem>()
        val referencedPaths = linkedSetOf<String>()

        // 1. Scan artifacts/<taskId>/*.record (both P2.3 <attemptId>__<file>.record and pre-P2.3 <file>.record).
        val artifactsRoot = File(rootDirectory, "artifacts")
        if (artifactsRoot.exists() && artifactsRoot.isDirectory) {
            artifactsRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { taskDir ->
                val taskId = taskDir.name
                taskDir.listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".record") }
                    ?.sortedBy { it.name }
                    ?.forEach { recordFile ->
                        when (val parsed = LegacySourceParsers.parseArtifactRecordStrict(recordFile, taskId)) {
                            is ParseOutcome.Failure -> {
                                issues += parsed.issue
                                corruptFiles += recordFile.absolutePath
                            }
                            is ParseOutcome.Success -> {
                                val rec = parsed.value
                                val effectiveAttempt = rec.attemptId ?: pocExecutionIdByTask[rec.taskId]
                                val resolved = resolveArtifactPayloadFile(rec, effectiveAttempt)
                                val actualBytes = resolved?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }
                                val actualSha = actualBytes?.let { sha256Hex(it) }
                                val mismatch = when {
                                    resolved == null || !resolved.isFile || actualBytes == null ->
                                        "Artifact payload file missing for ${rec.fileName} (expected ${rec.localPath})."
                                    actualBytes.size.toLong() != rec.sizeBytes ->
                                        "Artifact ${rec.fileName} size mismatch: expected ${rec.sizeBytes}, found ${actualBytes.size}."
                                    !actualSha.equals(rec.sha256, ignoreCase = true) ->
                                        "Artifact ${rec.fileName} SHA-256 mismatch."
                                    effectiveAttempt == null ->
                                        "Pre-P2.3 artifact ${rec.fileName} has no attemptId and no matching task executionId."
                                    else -> null
                                }
                                if (resolved != null && resolved.isFile) {
                                    referencedPaths += runCatching { resolved.canonicalPath }.getOrDefault(resolved.absolutePath)
                                }
                                if (mismatch != null) {
                                    issues += MigrationIssue(recordFile.absolutePath, rec.taskId, MigrationSeverity.WARNING_ATTENTION, mismatch)
                                }
                                val stableAttemptSegment = effectiveAttempt ?: "unattributed"
                                collectedItems += ArtifactVerificationItem(
                                    taskId = rec.taskId,
                                    attemptId = effectiveAttempt,
                                    artifactId = "record:$stableAttemptSegment:${rec.fileName}",
                                    fileName = rec.fileName,
                                    resolvedFile = resolved,
                                    expectedSha256 = rec.sha256,
                                    actualSha256 = actualSha,
                                    admissionStatus = if (mismatch == null) "VERIFIED" else "FLAGGED",
                                    collectedAtMillis = rec.collectedAtMillis,
                                    mismatchMessage = mismatch,
                                    recordSourceFile = recordFile,
                                )
                            }
                        }
                    }
            }
        }

        // 2. Scan <rootDirectory>/<taskId>/ payload directories, skipping FIXED sibling directories and *.tmp.
        val unreferenced = mutableListOf<UnreferencedArtifactItem>()
        rootDirectory.listFiles()
            ?.filter { it.isDirectory && it.name !in KNOWN_SIBLING_DIRS }
            ?.sortedBy { it.name }
            ?.forEach { taskDir ->
                val taskId = taskDir.name
                taskDir.walkTopDown()
                    .filter { it.isFile && !it.name.endsWith(".tmp") }
                    .forEach { file ->
                        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                        if (canonical in referencedPaths) return@forEach
                        val rel = file.relativeTo(taskDir).path.replace(File.separatorChar, '/')
                        val parts = rel.split('/')
                        val attemptId = if (parts.size >= 2) parts.first() else pocExecutionIdByTask[taskId]
                        val bytes = runCatching { file.readBytes() }.getOrNull()
                        val sha = bytes?.let { sha256Hex(it) }.orEmpty()
                        unreferenced += UnreferencedArtifactItem(
                            taskId = taskId,
                            attemptId = attemptId,
                            artifactId = "unreferenced:$rel",
                            file = file,
                            sha256 = sha,
                            recordedAtMillis = file.lastModified().takeIf { it > 0L } ?: clock(),
                        )
                        issues += MigrationIssue(
                            sourcePath = file.absolutePath,
                            taskId = taskId,
                            severity = MigrationSeverity.WARNING_ATTENTION,
                            message = "Unreferenced legacy file '$rel' under <taskId>/ indexed for operator attention.",
                        )
                    }
            }

        // 3. Scan archive/<taskId>/[<attemptId>/]manifest.json (both P2.3 attempt-scoped and pre-P2.3 task-scoped).
        val archiveBundles = mutableListOf<VerifiedArchiveBundle>()
        val archiveStatusByTask = linkedMapOf<String, Boolean?>()
        val archiveRoot = File(rootDirectory, "archive")
        if (archiveRoot.exists() && archiveRoot.isDirectory) {
            archiveRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { taskArchiveDir ->
                val taskId = taskArchiveDir.name
                val manifestCandidates = mutableListOf<Pair<String?, File>>()
                val rootManifest = File(taskArchiveDir, "manifest.json")
                if (rootManifest.isFile) {
                    manifestCandidates += null to rootManifest
                }
                taskArchiveDir.listFiles()?.filter { it.isDirectory && it.name != "files" }?.sortedBy { it.name }?.forEach { attemptDir ->
                    val subManifest = File(attemptDir, "manifest.json")
                    if (subManifest.isFile) {
                        manifestCandidates += attemptDir.name to subManifest
                    }
                }
                if (manifestCandidates.isEmpty()) return@forEach

                var allTaskArchivesOk = true
                for ((dirAttemptId, manifestFile) in manifestCandidates) {
                    when (val parsed = LegacySourceParsers.parseManifestStrict(manifestFile, taskId, dirAttemptId)) {
                        is ParseOutcome.Failure -> {
                            issues += parsed.issue
                            corruptFiles += manifestFile.absolutePath
                            allTaskArchivesOk = false
                        }
                        is ParseOutcome.Success -> {
                            val bundle = verifyManifestEntries(parsed.value, manifestFile.parentFile ?: archiveRoot)
                            archiveBundles += bundle
                            if (!bundle.verified) {
                                allTaskArchivesOk = false
                                bundle.problems.forEach { prob ->
                                    issues += MigrationIssue(manifestFile.absolutePath, taskId, MigrationSeverity.WARNING_ATTENTION, prob)
                                }
                            }
                        }
                    }
                }
                archiveStatusByTask[taskId] = allTaskArchivesOk
            }
        }

        return ScannedArtifactsAndArchives(
            collectedRecords = collectedItems,
            unreferencedFiles = unreferenced,
            archiveVerifications = archiveBundles,
            verifiedArchiveByTask = archiveStatusByTask,
            parseIssues = issues,
            preservedCorruptFiles = corruptFiles,
        )
    }

    suspend fun importArtifactsAndArchivesInTransaction(
        scanned: ScannedArtifactsAndArchives,
        issues: MutableList<MigrationIssue>,
    ): ArtifactImportCounts {
        var verifiedArtifacts = 0
        var flaggedArtifacts = 0
        var archivesVerified = 0
        var archivesFlagged = 0

        for (item in scanned.collectedRecords) {
            val task = database.taskDao().getById(item.taskId)
            if (task == null) {
                flaggedArtifacts++
                issues += MigrationIssue(
                    sourcePath = item.recordSourceFile.absolutePath,
                    taskId = item.taskId,
                    severity = MigrationSeverity.WARNING_ATTENTION,
                    message = "Collected artifact '${item.fileName}' belongs to unknown task '${item.taskId}'; preserved on disk without DB insert.",
                )
                continue
            }
            val existing = database.artifactDao().listByTask(item.taskId)
            if (existing.none { it.artifactId == item.artifactId }) {
                database.artifactDao().insert(
                    ArtifactEntity(
                        taskId = item.taskId,
                        artifactId = item.artifactId,
                        attemptId = item.attemptId,
                        type = "collected_output",
                        mediaType = null,
                        storageRef = item.resolvedFile?.absolutePath,
                        repositoryPath = null,
                        digest = item.actualSha256 ?: item.expectedSha256,
                        admissionStatus = item.admissionStatus,
                        createdAtMillis = item.collectedAtMillis,
                    ),
                )
            }
            if (item.admissionStatus == "VERIFIED") verifiedArtifacts++ else flaggedArtifacts++
        }

        for (item in scanned.unreferencedFiles) {
            val task = database.taskDao().getById(item.taskId)
            if (task == null) {
                flaggedArtifacts++
                issues += MigrationIssue(
                    sourcePath = item.file.absolutePath,
                    taskId = item.taskId,
                    severity = MigrationSeverity.WARNING_ATTENTION,
                    message = "Unreferenced legacy file '${item.file.name}' has no parent task '${item.taskId}'; preserved on disk.",
                )
                continue
            }
            val existing = database.artifactDao().listByTask(item.taskId)
            if (existing.none { it.artifactId == item.artifactId }) {
                database.artifactDao().insert(
                    ArtifactEntity(
                        taskId = item.taskId,
                        artifactId = item.artifactId,
                        attemptId = item.attemptId,
                        type = "collected_output",
                        mediaType = null,
                        storageRef = item.file.absolutePath,
                        repositoryPath = null,
                        digest = item.sha256,
                        admissionStatus = "UNREFERENCED_FLAGGED",
                        createdAtMillis = item.recordedAtMillis,
                    ),
                )
            }
            flaggedArtifacts++
        }

        val now = clock()
        for (bundle in scanned.archiveVerifications) {
            if (bundle.verified) archivesVerified++ else archivesFlagged++
            val task = database.taskDao().getById(bundle.taskId) ?: continue
            val existing = database.artifactDao().listByTask(task.taskId)
            for (archived in bundle.items) {
                if (existing.none { it.artifactId == archived.artifactId }) {
                    database.artifactDao().insert(
                        ArtifactEntity(
                            taskId = task.taskId,
                            artifactId = archived.artifactId,
                            attemptId = archived.attemptId,
                            type = "archived_deliverable",
                            mediaType = archived.mediaType.ifBlank { null },
                            storageRef = archived.storageRef,
                            repositoryPath = archived.path,
                            digest = archived.sha256,
                            admissionStatus = archived.admissionStatus,
                            createdAtMillis = now,
                        ),
                    )
                }
            }
        }

        return ArtifactImportCounts(
            verifiedArtifacts = verifiedArtifacts,
            flaggedArtifacts = flaggedArtifacts,
            archivesVerified = archivesVerified,
            archivesFlagged = archivesFlagged,
        )
    }

    suspend fun importJournalEntriesInTransaction(
        entries: List<ClassifiedJournalEntry>,
        issues: MutableList<MigrationIssue>,
    ): JournalImportCounts {
        var succeeded = 0
        var failed = 0
        var unknown = 0
        var flagged = 0
        var conflicts = 0
        val now = clock()

        for (entry in entries) {
            when (entry.disposition) {
                MigrationJournalDisposition.SUCCEEDED -> succeeded++
                MigrationJournalDisposition.FAILED -> failed++
                MigrationJournalDisposition.OUTCOME_UNKNOWN -> unknown++
                MigrationJournalDisposition.UNRECOGNIZED_FLAGGED -> flagged++
            }
            val taskId = entry.taskId
            if (taskId == null || database.taskDao().getById(taskId) == null) {
                issues += MigrationIssue(
                    sourcePath = entry.sourceFilePath,
                    taskId = taskId,
                    severity = MigrationSeverity.WARNING_ATTENTION,
                    message = "Journal entry '${entry.operationId}' (${entry.disposition}) could not be attached to an imported task.",
                )
                continue
            }

            val existing = database.taskOperationDao().getByOperationId(entry.operationId)
            if (existing == null) {
                database.taskOperationDao().insert(
                    TaskOperationEntity(
                        taskId = taskId,
                        operationId = entry.operationId,
                        operationType = entry.operationType,
                        state = entry.state,
                        intentAtMillis = entry.intentAtMillis,
                        outcomeAtMillis = entry.outcomeAtMillis,
                        detail = entry.detail,
                    ),
                )
            } else if (existing.taskId != taskId) {
                conflicts++
                issues += MigrationIssue(
                    sourcePath = entry.sourceFilePath,
                    taskId = taskId,
                    severity = MigrationSeverity.COLLISION_ATTENTION,
                    message = "Operation '${entry.operationId}' collides with existing operation under task '${existing.taskId}'.",
                )
                continue
            } else if ((database.taskDao().getById(taskId)?.recordVersion ?: 1L) > 1L) {
                // The task changed in Room after it was stored, so its operation row is newer (P3.5).
                continue
            } else {
                val updated = existing.copy(
                    operationType = existing.operationType.ifBlank { entry.operationType },
                    state = entry.state,
                    intentAtMillis = existing.intentAtMillis ?: entry.intentAtMillis,
                    outcomeAtMillis = existing.outcomeAtMillis ?: entry.outcomeAtMillis,
                    detail = entry.detail ?: existing.detail,
                )
                if (updated != existing) {
                    database.taskOperationDao().update(updated)
                }
            }

            eventWriter.appendIfMissing(
                taskId = taskId,
                migrationKey = "migration:op:${entry.operationId}",
                eventKind = "migration_operation_${entry.disposition.name.lowercase()}",
                summary = entry.note ?: "Imported operation ${entry.operationId} as ${entry.state}",
                recordedAtMillis = entry.outcomeAtMillis ?: entry.intentAtMillis ?: now,
            )
        }

        return JournalImportCounts(
            succeeded = succeeded,
            failed = failed,
            unknown = unknown,
            flagged = flagged,
            conflicts = conflicts,
        )
    }

    private fun resolveArtifactPayloadFile(rec: ParsedLegacyArtifactRecord, attemptId: String?): File? {
        val direct = File(rec.localPath)
        if (direct.isFile) return direct
        if (attemptId != null) {
            val attemptRelative = File(File(File(rootDirectory, rec.taskId), attemptId), rec.fileName)
            if (attemptRelative.isFile) return attemptRelative
        }
        val legacyFlat = File(File(rootDirectory, rec.taskId), rec.fileName)
        return legacyFlat.takeIf { it.isFile }
    }

    private fun verifyManifestEntries(manifest: ParsedArchiveManifest, archiveDir: File): VerifiedArchiveBundle {
        if (manifest.entries.isEmpty()) {
            return VerifiedArchiveBundle(
                taskId = manifest.taskId,
                attemptId = manifest.attemptId,
                manifestFile = manifest.manifestFile,
                verified = false,
                items = emptyList(),
                problems = listOf("Archive manifest for ${manifest.taskId} has no artifact entries."),
            )
        }
        val problems = mutableListOf<String>()
        val items = mutableListOf<ArchivedItemResult>()
        for (entry in manifest.entries) {
            val recordedFile = File(entry.archiveLocation)
            val fallbackRelative = File(File(archiveDir, "files"), entry.path)
            val resolvedFile = when {
                entry.archiveLocation.isNotBlank() && recordedFile.isFile -> recordedFile
                fallbackRelative.isFile -> fallbackRelative
                else -> null
            }
            val effectiveAttempt = manifest.attemptId ?: entry.executionId.takeIf { it.isNotBlank() }
            val mismatch = if (resolvedFile == null) {
                "Archived file missing on device for ${entry.path}."
            } else {
                val bytes = runCatching { resolvedFile.readBytes() }.getOrNull()
                when {
                    bytes == null -> "Cannot read archived file ${entry.path}."
                    bytes.size.toLong() != entry.sizeBytes -> "Archived file ${entry.path} size mismatch."
                    !sha256Hex(bytes).equals(entry.sha256, ignoreCase = true) -> "Archived file ${entry.path} SHA-256 mismatch."
                    else -> null
                }
            }
            if (mismatch != null) {
                problems += mismatch
            }
            val attemptKey = effectiveAttempt ?: "legacy"
            items += ArchivedItemResult(
                artifactId = "archive:$attemptKey:${entry.path}",
                path = entry.path,
                mediaType = entry.mediaType,
                attemptId = effectiveAttempt,
                storageRef = resolvedFile?.absolutePath,
                sha256 = entry.sha256,
                admissionStatus = if (mismatch == null) "VERIFIED" else "FLAGGED",
            )
        }
        return VerifiedArchiveBundle(
            taskId = manifest.taskId,
            attemptId = manifest.attemptId,
            manifestFile = manifest.manifestFile,
            verified = problems.isEmpty(),
            items = items,
            problems = problems,
        )
    }

    data class ArtifactImportCounts(
        val verifiedArtifacts: Int,
        val flaggedArtifacts: Int,
        val archivesVerified: Int,
        val archivesFlagged: Int,
    )

    data class JournalImportCounts(
        val succeeded: Int,
        val failed: Int,
        val unknown: Int,
        val flagged: Int,
        val conflicts: Int,
    )
}
