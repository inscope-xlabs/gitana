package com.inscopexlabs.gitana.bbranch.data.migration

import com.inscopexlabs.gitana.bbranch.data.repository.TrustedRecordProjectionReport

/**
 * Severity of one finding observed while migrating legacy on-device Build Branch storage (`MIG-4`).
 */
enum class MigrationSeverity {
    INFO,
    WARNING_ATTENTION,
    CORRUPT_PRESERVED,
    COLLISION_ATTENTION,
}

/**
 * Structured non-destructive finding surfaced to the operator during migration (`MIG-1`, `MIG-4`).
 */
data class MigrationIssue(
    val sourcePath: String,
    val taskId: String?,
    val severity: MigrationSeverity,
    val message: String,
)

/**
 * Result of classifying one legacy operation journal file per `ADD-002` and `migration-inventory.md` §4.
 */
enum class MigrationJournalDisposition {
    SUCCEEDED,
    FAILED,
    OUTCOME_UNKNOWN,
    UNRECOGNIZED_FLAGGED,
}

/**
 * Classified legacy `.intent` or `.done` operation journal entry prior to Room import (`ADD-002`, `PIR-009`).
 */
data class ClassifiedJournalEntry(
    val operationId: String,
    val taskId: String?,
    val operationType: String,
    val state: String,
    val disposition: MigrationJournalDisposition,
    val operationDispositionWire: String?,
    val detail: String?,
    val intentAtMillis: Long?,
    val outcomeAtMillis: Long?,
    val sourceFilePath: String,
    val note: String? = null,
)

/**
 * Full outcome of running [LegacyStorageMigrator.migrate] (`MIG-1`..`MIG-5`).
 */
data class MigrationReport(
    val skippedAlreadyMigrated: Boolean,
    val completionMarkerWritten: Boolean,
    val tasksImported: Int = 0,
    val tasksUpdated: Int = 0,
    val contractRevisionsImported: Int = 0,
    val legacyReadOnlyContracts: Int = 0,
    val attemptsImported: Int = 0,
    val branchesImported: Int = 0,
    val artifactsVerifiedAndImported: Int = 0,
    val artifactsFlagged: Int = 0,
    val archivesVerified: Int = 0,
    val archivesFlagged: Int = 0,
    val operationsSucceeded: Int = 0,
    val operationsFailed: Int = 0,
    val operationsOutcomeUnknown: Int = 0,
    val operationsFlaggedUnrecognized: Int = 0,
    val trustedRecordProjection: TrustedRecordProjectionReport? = null,
    val conflictsDetected: Int = 0,
    val issues: List<MigrationIssue> = emptyList(),
    val preservedCorruptFiles: List<String> = emptyList(),
    /**
     * Why the completion marker was not written, or null when it was (`MIG-3`, `PIR-024`). While a
     * source is preserved as unreadable or an ID collides, the next run imports again, so a repaired
     * source is not skipped.
     */
    val completionDeferredReason: String? = null,
) {
    /** True when any task or source file requires operator attention or repair (`MIG-4`). */
    val requiresOperatorAttention: Boolean
        get() = issues.any { it.severity != MigrationSeverity.INFO } ||
            preservedCorruptFiles.isNotEmpty() ||
            conflictsDetected > 0 ||
            (trustedRecordProjection?.requiresOperatorAttention == true)
}

internal object MigrationConstants {
    const val PROFILE_SINGLE_BRANCH = "single_branch"
    const val PROFILE_DOSSIER = "dossier"

    const val MIGRATION_DIR = "migration"
    const val MIGRATION_MARKER_FILE = "migration-v1.done"

    /** Branch ownership shown when the legacy record or the journal proves the app created the branch. */
    const val OWNERSHIP_OWNED = "OWNED"

    /** Branch ownership shown when the legacy record says the branch was deleted. */
    const val OWNERSHIP_DELETED = "DELETED"

    /**
     * Branch ownership shown when nothing proves who created the branch. It stays so until the
     * provider confirms it (`MIG-2`, spec §14.2).
     */
    const val OWNERSHIP_UNVERIFIED = "UNVERIFIED"

    /** The ledger subject that holds migration findings that belong to no task (`MIG-4`). */
    const val LEDGER_SUBJECT = "migration"

    /** Longest finding text kept in the ledger. */
    const val LEDGER_TEXT_LIMIT = 300

    /**
     * Fixed sibling directories under `<filesDir>/bbranch/` that MUST be excluded when scanning
     * `<filesDir>/bbranch/<taskId>/` legacy artifact payload directories (`migration-inventory.md` §1).
     */
    val KNOWN_SIBLING_DIRS: Set<String> = setOf(
        "task",
        "artifacts",
        "drafts",
        "contracts",
        "templates",
        "repositories",
        "operations",
        "archive",
        "v31",
        "migration",
    )
}

internal class MigrationEventWriter(
    private val database: com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase,
) {
    private val knownKeysByTask = mutableMapOf<String, MutableSet<String>>()

    suspend fun appendIfMissing(
        taskId: String,
        migrationKey: String,
        eventKind: String,
        summary: String,
        recordedAtMillis: Long,
    ): Boolean {
        val known = knownKeysByTask.getOrPut(taskId) {
            database.taskEventDao().listByTask(taskId)
                .mapNotNull { extractMigrationKey(it.payloadJson) }
                .toMutableSet()
        }
        if (!known.add(migrationKey)) return false
        val payload = com.inscopexlabs.gitana.bbranch.contract.Json.write(
            com.inscopexlabs.gitana.bbranch.contract.jsonObject(
                "migrationKey" to com.inscopexlabs.gitana.bbranch.contract.JsonValue.Text(migrationKey),
                "summary" to com.inscopexlabs.gitana.bbranch.contract.JsonValue.Text(summary),
            ),
        )
        database.taskEventDao().insert(
            com.inscopexlabs.gitana.bbranch.data.database.TaskEventEntity(
                taskId = taskId,
                kind = eventKind,
                payloadJson = payload,
                recordedAtMillis = recordedAtMillis,
            ),
        )
        return true
    }

    private fun extractMigrationKey(payloadJson: String): String? = runCatching {
        (com.inscopexlabs.gitana.bbranch.contract.Json.parse(payloadJson)
            as? com.inscopexlabs.gitana.bbranch.contract.JsonValue.Obj)?.let { obj ->
            (obj.fields["migrationKey"] as? com.inscopexlabs.gitana.bbranch.contract.JsonValue.Text)?.value
        }
    }.getOrNull()
}

