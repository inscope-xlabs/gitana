package com.inscopexlabs.gitana.bbranch.data.migration

import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationOutcomeState
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import java.io.File

/**
 * Classifies legacy `<filesDir>/bbranch/operations/` `.intent` and `.done` files per `ADD-002`
 * and `design/migration-inventory.md` §4 (`PIR-009`).
 *
 * Classification: Standard 1, Stage 3 (Error and Edge-Case Handling).
 *
 * Rules enforced:
 * - Nothing is assumed successful by `.done` filename alone.
 * - `CANDIDATE:` is checked before general rules and ALWAYS classifies as `OUTCOME_UNKNOWN`.
 * - Pending `.intent` files without a superseding `.done` classify as `OUTCOME_UNKNOWN`.
 * - Empty or unrecognised `.done` / `.intent` files are preserved and flagged (`MIG-4`),
 *   never imported as `SUCCEEDED`.
 */
class OperationJournalClassifier {

    data class DirectoryScanResult(
        val entries: List<ClassifiedJournalEntry>,
        val issues: List<MigrationIssue>,
        val preservedCorruptFiles: List<String>,
    )

    /**
     * Scans and classifies every `.intent` and `.done` file in [operationsDir] without modifying
     * or deleting any file on disk (`MIG-5`).
     */
    fun scanDirectory(
        operationsDir: File,
        knownTaskIds: Set<String> = emptySet(),
        digestToTaskId: Map<String, String> = emptyMap(),
        responseToTaskId: Map<String, String> = emptyMap(),
    ): DirectoryScanResult {
        if (!operationsDir.exists() || !operationsDir.isDirectory) {
            return DirectoryScanResult(emptyList(), emptyList(), emptyList())
        }

        val files = operationsDir.listFiles()?.sortedBy { it.name }.orEmpty()
        val entries = mutableListOf<ClassifiedJournalEntry>()
        val issues = mutableListOf<MigrationIssue>()
        val corruptFiles = mutableListOf<String>()
        val intentsByOpId = linkedMapOf<String, OperationIntent>()
        val doneFiles = mutableListOf<File>()

        for (file in files) {
            if (!file.isFile) continue
            when {
                file.name.endsWith(INTENT_SUFFIX) -> {
                    val parsed = runCatching { parseIntentFile(file) }
                    val intent = parsed.getOrNull()
                    if (intent == null) {
                        issues += MigrationIssue(
                            sourcePath = file.absolutePath,
                            taskId = null,
                            severity = MigrationSeverity.CORRUPT_PRESERVED,
                            message = "Unparseable or unknown-header .intent file preserved without assuming success.",
                        )
                        corruptFiles += file.absolutePath
                    } else {
                        intentsByOpId[intent.operationId] = intent
                    }
                }
                file.name.endsWith(DONE_SUFFIX) -> {
                    doneFiles += file
                }
            }
        }

        val doneOpIds = linkedSetOf<String>()
        for (file in doneFiles) {
            val opId = file.name.removeSuffix(DONE_SUFFIX)
            doneOpIds += opId
            val readResult = runCatching { file.readText(Charsets.UTF_8) }
            if (readResult.isFailure) {
                issues += MigrationIssue(
                    sourcePath = file.absolutePath,
                    taskId = null,
                    severity = MigrationSeverity.CORRUPT_PRESERVED,
                    message = "Failed to read .done file: ${readResult.exceptionOrNull()?.message ?: "unknown error"}.",
                )
                corruptFiles += file.absolutePath
                continue
            }
            val classified = classifyDoneDetail(
                operationId = opId,
                detail = readResult.getOrThrow(),
                matchingIntent = intentsByOpId[opId],
                sourceFile = file,
                knownTaskIds = knownTaskIds,
                digestToTaskId = digestToTaskId,
                responseToTaskId = responseToTaskId,
            )
            entries += classified
            if (classified.disposition == MigrationJournalDisposition.UNRECOGNIZED_FLAGGED) {
                issues += MigrationIssue(
                    sourcePath = file.absolutePath,
                    taskId = classified.taskId,
                    severity = MigrationSeverity.CORRUPT_PRESERVED,
                    message = "Unrecognised or empty .done journal entry '$opId' flagged; never assumed SUCCEEDED (ADD-002).",
                )
                corruptFiles += file.absolutePath
            }
        }

        // Pending intents without a superseding .done entry import as OUTCOME_UNKNOWN (ADD-002).
        for ((opId, intent) in intentsByOpId) {
            if (opId in doneOpIds) continue
            entries += ClassifiedJournalEntry(
                operationId = intent.operationId,
                taskId = intent.taskId,
                operationType = intent.operationType.wireName,
                state = OperationOutcomeState.OUTCOME_UNKNOWN.wireName,
                disposition = MigrationJournalDisposition.OUTCOME_UNKNOWN,
                operationDispositionWire = OperationDisposition.RESTART.wireName,
                detail = "OUTCOME_UNKNOWN: pending .intent migrated without terminal .done record",
                intentAtMillis = intent.recordedAtMillis.takeIf { it > 0L },
                outcomeAtMillis = null,
                sourceFilePath = File(operationsDir, "$opId$INTENT_SUFFIX").absolutePath,
                note = "Pending intent imported as OUTCOME_UNKNOWN; requires reconciliation (RCV-1).",
            )
        }

        return DirectoryScanResult(
            entries = entries.sortedBy { it.operationId },
            issues = issues,
            preservedCorruptFiles = corruptFiles,
        )
    }

    /**
     * Classifies a single `.done` entry string per `ADD-002` / `migration-inventory.md` §4.2.
     */
    fun classifyDoneDetail(
        operationId: String,
        detail: String,
        matchingIntent: OperationIntent? = null,
        sourceFile: File? = null,
        knownTaskIds: Set<String> = emptySet(),
        digestToTaskId: Map<String, String> = emptyMap(),
        responseToTaskId: Map<String, String> = emptyMap(),
    ): ClassifiedJournalEntry {
        val sourcePath = sourceFile?.absolutePath ?: "$operationId$DONE_SUFFIX"
        val fileMtime = sourceFile?.lastModified()?.takeIf { it > 0L }
        val resolvedTaskId = resolveTaskId(
            operationId = operationId,
            detail = detail,
            intent = matchingIntent,
            knownTaskIds = knownTaskIds,
            digestToTaskId = digestToTaskId,
            responseToTaskId = responseToTaskId,
        )
        val trimmed = detail.trim()

        // 1. CANDIDATE: MUST be checked before general rules so a candidate-only .done is NEVER SUCCEEDED (ADD-002).
        if (trimmed.startsWith(PREFIX_CANDIDATE)) {
            return ClassifiedJournalEntry(
                operationId = operationId,
                taskId = resolvedTaskId,
                operationType = matchingIntent?.operationType?.wireName ?: OperationType.COMMIT.wireName,
                state = OperationOutcomeState.OUTCOME_UNKNOWN.wireName,
                disposition = MigrationJournalDisposition.OUTCOME_UNKNOWN,
                operationDispositionWire = null,
                detail = detail,
                intentAtMillis = matchingIntent?.recordedAtMillis?.takeIf { it > 0L } ?: fileMtime,
                outcomeAtMillis = null,
                sourceFilePath = sourcePath,
                note = "Candidate commit only; reconcile against branch head before treating as committed (ADD-002).",
            )
        }

        // 2. OUTCOME_UNKNOWN written by P2.4 markUncertainOnRestart.
        if (trimmed.startsWith(PREFIX_OUTCOME_UNKNOWN)) {
            val parsedLines = detail.lines()
                .filter { it.contains('=') }
                .associate { it.substringBefore('=').trim() to unescape(it.substringAfter('=')) }
            return ClassifiedJournalEntry(
                operationId = operationId,
                taskId = parsedLines["taskId"]?.takeIf { it.isNotBlank() } ?: resolvedTaskId,
                operationType = matchingIntent?.operationType?.wireName ?: inferOperationType(operationId),
                state = OperationOutcomeState.OUTCOME_UNKNOWN.wireName,
                disposition = MigrationJournalDisposition.OUTCOME_UNKNOWN,
                operationDispositionWire = parsedLines["disposition"] ?: OperationDisposition.RESTART.wireName,
                detail = detail,
                intentAtMillis = matchingIntent?.recordedAtMillis?.takeIf { it > 0L } ?: fileMtime,
                outcomeAtMillis = fileMtime,
                sourceFilePath = sourcePath,
            )
        }

        // 3. Explicit FAILED: prefix.
        if (trimmed.startsWith(PREFIX_FAILED)) {
            return ClassifiedJournalEntry(
                operationId = operationId,
                taskId = resolvedTaskId,
                operationType = matchingIntent?.operationType?.wireName ?: inferOperationType(operationId),
                state = OperationOutcomeState.FAILED.wireName,
                disposition = MigrationJournalDisposition.FAILED,
                operationDispositionWire = OperationDisposition.OBSERVED.wireName,
                detail = detail,
                intentAtMillis = matchingIntent?.recordedAtMillis?.takeIf { it > 0L } ?: fileMtime,
                outcomeAtMillis = fileMtime,
                sourceFilePath = sourcePath,
            )
        }

        // 4. Verified COMMITTED: prefix (both "COMMITTED:<sha>" and "COMMITTED: created branch ...").
        if (trimmed.startsWith(PREFIX_COMMITTED)) {
            val opType = if (trimmed.startsWith("COMMITTED: created branch ")) {
                OperationType.CREATE_BRANCH.wireName
            } else {
                matchingIntent?.operationType?.wireName ?: inferOperationType(operationId)
            }
            return ClassifiedJournalEntry(
                operationId = operationId,
                taskId = resolvedTaskId,
                operationType = opType,
                state = OperationOutcomeState.SUCCEEDED.wireName,
                disposition = MigrationJournalDisposition.SUCCEEDED,
                operationDispositionWire = OperationDisposition.OBSERVED.wireName,
                detail = detail,
                intentAtMillis = matchingIntent?.recordedAtMillis?.takeIf { it > 0L } ?: fileMtime,
                outcomeAtMillis = fileMtime,
                sourceFilePath = sourcePath,
            )
        }

        // 5. Known provisioner / committer / response-branch success strings from migration-inventory.md §4.2.
        val knownSuccessType = matchKnownSuccessOperationType(trimmed)
        if (knownSuccessType != null) {
            return ClassifiedJournalEntry(
                operationId = operationId,
                taskId = resolvedTaskId,
                operationType = matchingIntent?.operationType?.wireName ?: knownSuccessType,
                state = OperationOutcomeState.SUCCEEDED.wireName,
                disposition = MigrationJournalDisposition.SUCCEEDED,
                operationDispositionWire = OperationDisposition.OBSERVED.wireName,
                detail = detail,
                intentAtMillis = matchingIntent?.recordedAtMillis?.takeIf { it > 0L } ?: fileMtime,
                outcomeAtMillis = fileMtime,
                sourceFilePath = sourcePath,
            )
        }

        // 6. Anything unrecognised or empty MUST be flagged and never assumed SUCCEEDED (ADD-002).
        return ClassifiedJournalEntry(
            operationId = operationId,
            taskId = resolvedTaskId,
            operationType = matchingIntent?.operationType?.wireName ?: inferOperationType(operationId),
            state = OperationOutcomeState.OUTCOME_UNKNOWN.wireName,
            disposition = MigrationJournalDisposition.UNRECOGNIZED_FLAGGED,
            operationDispositionWire = null,
            detail = detail,
            intentAtMillis = matchingIntent?.recordedAtMillis?.takeIf { it > 0L } ?: fileMtime,
            outcomeAtMillis = null,
            sourceFilePath = sourcePath,
            note = "Unrecognised .done format; preserved and flagged under ADD-002.",
        )
    }

    /**
     * Parses a `.intent` file written by `FileOperationJournal`, returning null on corrupt/unknown headers.
     */
    fun parseIntentFile(file: File): OperationIntent? {
        val lines = file.readLines(Charsets.UTF_8)
        val header = lines.firstOrNull() ?: return null
        if (!header.startsWith(INTENT_HEADER_PREFIX)) return null
        val values = lines.drop(1)
            .filter { it.contains('=') }
            .associate { line -> line.substringBefore('=') to unescape(line.substringAfter('=')) }
        val operationId = values["operationId"]?.takeIf { it.isNotBlank() } ?: return null
        val taskId = values["taskId"]?.takeIf { it.isNotBlank() } ?: return null
        val operationType = OperationType.fromWire(values["operationType"]) ?: return null
        val recordedAt = values["recordedAtMillis"]?.toLongOrNull() ?: return null
        return OperationIntent(
            operationId = operationId,
            taskId = taskId,
            operationType = operationType,
            repository = values["repository"].orEmpty(),
            branch = values["branch"].orEmpty(),
            baseSha = values["baseSha"].orEmpty(),
            recordedAtMillis = recordedAt,
        )
    }

    private fun matchKnownSuccessOperationType(trimmed: String): String? = when {
        trimmed.startsWith("the branch was created from ") -> OperationType.CREATE_BRANCH.wireName
        trimmed.startsWith("the branch was adopted at ") -> OperationType.CREATE_BRANCH.wireName
        trimmed.startsWith("the file was written at commit ") -> OperationType.WRITE_FILE.wireName
        trimmed == "the file was written" -> OperationType.WRITE_FILE.wireName
        trimmed.startsWith("the delivery was committed as ") -> OperationType.COMMIT.wireName
        trimmed.startsWith("the response branch ") && " was created from " in trimmed -> OperationType.CREATE_BRANCH.wireName
        else -> null
    }

    private fun inferOperationType(operationId: String): String = when {
        operationId.startsWith("create-task-") -> OperationType.CREATE_BRANCH.wireName
        operationId.endsWith("-branch") -> OperationType.CREATE_BRANCH.wireName
        operationId.contains("-write-") -> OperationType.WRITE_FILE.wireName
        operationId.startsWith("patch-commit-") ||
            operationId.startsWith("commit-") ||
            operationId.startsWith("dossier-") ||
            operationId.startsWith("response-") ||
            operationId.startsWith("transfer-") ||
            operationId.startsWith("delivery-") -> OperationType.COMMIT.wireName
        else -> "unknown"
    }

    private fun resolveTaskId(
        operationId: String,
        detail: String,
        intent: OperationIntent?,
        knownTaskIds: Set<String>,
        digestToTaskId: Map<String, String>,
        responseToTaskId: Map<String, String>,
    ): String? {
        intent?.taskId?.takeIf { it.isNotBlank() }?.let { return it }

        detail.lines()
            .firstOrNull { it.trimStart().startsWith("taskId=") }
            ?.substringAfter('=')
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { return unescape(it) }

        CREATED_BRANCH_FOR_TASK_REGEX.find(detail.trim())?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        // Check known task IDs longest-first so prefix-related IDs match unambiguously.
        val sortedTaskIds = knownTaskIds.sortedByDescending { it.length }
        for (candidate in sortedTaskIds) {
            if (operationId == "create-task-$candidate" ||
                operationId.startsWith("provision-$candidate-") ||
                operationId.startsWith("commit-$candidate-") ||
                operationId.startsWith("patch-commit-$candidate-") ||
                operationId.startsWith("issue-response-$candidate-") ||
                operationId.startsWith("transfer-$candidate-") ||
                operationId.startsWith("delivery-$candidate-")
            ) {
                return candidate
            }
        }

        if (operationId.startsWith("dossier-")) {
            val digest = operationId.removePrefix("dossier-")
            digestToTaskId[digest]?.let { return it }
        }
        if (operationId.startsWith("response-")) {
            val sortedResponses = responseToTaskId.keys.sortedByDescending { it.length }
            for (respId in sortedResponses) {
                if (operationId.startsWith("response-$respId-")) {
                    return responseToTaskId[respId]
                }
            }
        }

        // Structural regex fallback when task row wasn't present on disk.
        return when {
            operationId.startsWith("create-task-") -> operationId.removePrefix("create-task-").takeIf { it.isNotBlank() }
            operationId.startsWith("provision-") && operationId.endsWith("-branch") ->
                operationId.removePrefix("provision-").removeSuffix("-branch").takeIf { it.isNotBlank() }
            operationId.startsWith("provision-") && "-write-" in operationId ->
                operationId.removePrefix("provision-").substringBefore("-write-").takeIf { it.isNotBlank() }
            else -> null
        }
    }

    private fun unescape(value: String): String = value
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\\\", "\\")

    private companion object {
        const val DONE_SUFFIX = ".done"
        const val INTENT_SUFFIX = ".intent"
        const val INTENT_HEADER_PREFIX = "INTENT:"
        const val PREFIX_CANDIDATE = "CANDIDATE:"
        const val PREFIX_COMMITTED = "COMMITTED:"
        const val PREFIX_FAILED = "FAILED:"
        const val PREFIX_OUTCOME_UNKNOWN = "OUTCOME_UNKNOWN"
        val CREATED_BRANCH_FOR_TASK_REGEX = Regex("^COMMITTED:\\s+created branch \\S+ from \\S+ for (\\S+)$")
    }
}
