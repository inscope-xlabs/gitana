package com.inscopexlabs.gitana.bbranch.data.migration

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.ContractRevisionEntity
import com.inscopexlabs.gitana.bbranch.data.database.DeliveryRecordEntity
import com.inscopexlabs.gitana.bbranch.data.database.ExecutionAttemptEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskBranchEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskOperationEntity
import com.inscopexlabs.gitana.bbranch.data.migration.MigrationConstants.PROFILE_SINGLE_BRANCH
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.provision.OperationOutcomeState
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import java.io.File

internal data class GuidedSetupImportResult(
    val tasksImported: Int,
    val tasksUpdated: Int,
    val contractRevisionsImported: Int,
    val legacyReadOnlyContracts: Int,
    val branchesImported: Int,
    val conflictsDetected: Int,
)

/**
 * Imports PoC (`task/task.txt`) and Guided Setup (`drafts/` and `contracts/`) tasks,
 * branches, attempts, and contract revisions into Room without modifying legacy files (`MIG-1`, `MIG-3`).
 */
internal class LegacyTaskAndContractImporter(
    private val database: BuildBranchDatabase,
    private val eventWriter: MigrationEventWriter,
    private val clock: () -> Long,
) {

    suspend fun importPocTask(
        task: BuildBranchTask,
        taskFile: File,
        archiveVerified: Boolean?,
        hasCollectedArtifacts: Boolean,
        journalEntries: List<ClassifiedJournalEntry>,
        issues: MutableList<MigrationIssue>,
        resultCounts: MutableTaskCounts,
    ) {
        val existing = database.taskDao().getById(task.taskId)
        if (existing != null && existing.profile != PROFILE_SINGLE_BRANCH) {
            resultCounts.conflictsDetected++
            issues += MigrationIssue(
                sourcePath = taskFile.absolutePath,
                taskId = task.taskId,
                severity = MigrationSeverity.COLLISION_ATTENTION,
                message = "Task ID '${task.taskId}' collides with existing '${existing.profile}' task; operator decision required (MIG-1).",
            )
            eventWriter.appendIfMissing(
                taskId = existing.taskId,
                migrationKey = "migration:collision:poc:${task.taskId}",
                eventKind = "migration_collision_attention",
                summary = "Task ID collision with legacy task/task.txt (${task.repository.fullName})",
                recordedAtMillis = clock(),
            )
            return
        }

        // A record version above the initial one means the task changed after it was stored in Room.
        // The legacy file is then the older evidence, so nothing is imported over the task (P3.5).
        if (existing != null && existing.recordVersion > 1L) return

        val phaseOutcome = derivePocPhase(task, archiveVerified, hasCollectedArtifacts, journalEntries)
        val mappedPhase = phaseOutcome.first
        phaseOutcome.second?.let { attentionMsg ->
            issues += MigrationIssue(
                sourcePath = taskFile.absolutePath,
                taskId = task.taskId,
                severity = MigrationSeverity.WARNING_ATTENTION,
                message = attentionMsg,
            )
        }

        val now = clock()
        val created = task.createdAtMillis.takeIf { it > 0L } ?: now
        if (existing == null) {
            database.taskDao().insert(
                TaskEntity(
                    taskId = task.taskId,
                    profile = PROFILE_SINGLE_BRANCH,
                    title = task.title.ifBlank { task.taskId },
                    repositoryId = null,
                    repositorySlug = task.repository.fullName,
                    baseSha = task.baseCommitSha,
                    phase = mappedPhase,
                    archived = false,
                    createdAtMillis = created,
                    updatedAtMillis = maxOf(created, now),
                ),
            )
            resultCounts.tasksImported++
        } else {
            val updated = existing.copy(
                title = existing.title.ifBlank { task.title },
                repositorySlug = existing.repositorySlug.ifBlank { task.repository.fullName },
                baseSha = existing.baseSha.ifBlank { task.baseCommitSha },
                phase = mappedPhase,
                updatedAtMillis = maxOf(existing.updatedAtMillis, now),
            )
            if (updated != existing) {
                database.taskDao().update(updated)
                resultCounts.tasksUpdated++
            }
        }

        if (task.branch.isNotBlank() && database.taskBranchDao().get(task.taskId, "task") == null) {
            database.taskBranchDao().upsert(
                TaskBranchEntity(
                    taskId = task.taskId,
                    role = "task",
                    repositoryId = null,
                    repositorySlug = task.repository.fullName,
                    fullName = task.branch,
                    baseSha = task.baseCommitSha,
                    observedHead = null,
                    observedAtMillis = created,
                    ownershipState = pocBranchOwnership(task, journalEntries),
                ),
            )
            resultCounts.branchesImported++
            if (pocBranchOwnership(task, journalEntries) == MigrationConstants.OWNERSHIP_UNVERIFIED) {
                issues += MigrationIssue(
                    sourcePath = taskFile.absolutePath,
                    taskId = task.taskId,
                    severity = MigrationSeverity.WARNING_ATTENTION,
                    message = "Branch of '${task.taskId}' registered as UNVERIFIED: nothing shows that the app created it (§14.2, MIG-2). Verify it with the provider.",
                )
            }
        }

        val attemptState = derivePocAttemptState(task)
        if (attemptState == null && task.lifecycle == BuildBranchLifecycle.WAITING_FOR_AGENT) {
            issues += MigrationIssue(
                sourcePath = taskFile.absolutePath,
                taskId = task.taskId,
                severity = MigrationSeverity.WARNING_ATTENTION,
                message = "No attempt imported for '${task.taskId}': the legacy store holds no handoff record (§14.2). Issue the handoff again to start an attempt.",
            )
        } else if (attemptState != null && task.lifecycle in setOf(
                BuildBranchLifecycle.COLLECTED,
                BuildBranchLifecycle.CLEANUP_PENDING,
                BuildBranchLifecycle.COMPLETE,
            )
        ) {
            issues += MigrationIssue(
                sourcePath = taskFile.absolutePath,
                taskId = task.taskId,
                severity = MigrationSeverity.INFO,
                message = "Attempt of '${task.taskId}' imported as SUBMITTED: the legacy store holds no validation or sign-off record (§14.2, ATT-5).",
            )
        }
        if (attemptState != null && task.executionId.isNotBlank() && database.executionAttemptDao().get(task.taskId, task.executionId) == null) {
            database.executionAttemptDao().insert(
                ExecutionAttemptEntity(
                    taskId = task.taskId,
                    attemptId = task.executionId,
                    attemptNumber = 1,
                    state = attemptState,
                    contractRevision = 1,
                    contractDigest = task.contractDigest,
                    issueBaseSha = task.baseCommitSha.ifBlank { null },
                    assuranceLevel = "W3",
                    createdAtMillis = created,
                    updatedAtMillis = created,
                ),
            )
            resultCounts.attemptsImported++
        }

        if (task.deliveryState != DeliveryState.NOT_REQUIRED) {
            val deliveryId = "legacy-poc-${task.taskId}"
            if (database.deliveryRecordDao().listByTask(task.taskId).none { it.deliveryId == deliveryId }) {
                val mappedDeliveryState = when (task.deliveryState) {
                    DeliveryState.DELIVERED -> if (archiveVerified == true || (archiveVerified == null && hasCollectedArtifacts)) "DELIVERED" else "FAILED"
                    DeliveryState.FAILED -> "FAILED"
                    else -> "NOT_STARTED"
                }
                database.deliveryRecordDao().insert(
                    DeliveryRecordEntity(
                        taskId = task.taskId,
                        deliveryId = deliveryId,
                        mode = "outputs_only",
                        target = task.branch.ifBlank { null },
                        deliveryBaseSha = task.baseCommitSha.ifBlank { null },
                        commitSha = null,
                        pullRequestNumber = null,
                        state = mappedDeliveryState,
                        createdAtMillis = created,
                        updatedAtMillis = created,
                    ),
                )
            }
        }

        if (task.lifecycle == BuildBranchLifecycle.CLEANUP_PENDING) {
            val cleanupOpId = "migration-cleanup-${task.taskId}"
            if (database.taskOperationDao().getByOperationId(cleanupOpId) == null) {
                database.taskOperationDao().insert(
                    TaskOperationEntity(
                        taskId = task.taskId,
                        operationId = cleanupOpId,
                        operationType = "delete_branch",
                        state = "PLANNED",
                        intentAtMillis = now,
                        outcomeAtMillis = null,
                        detail = "Pending cleanup imported from legacy lifecycle CLEANUP_PENDING",
                    ),
                )
            }
        }

        eventWriter.appendIfMissing(
            taskId = task.taskId,
            migrationKey = "migration:poc:${task.taskId}",
            eventKind = "migration_task_imported",
            summary = "Imported PoC task from task/task.txt as $mappedPhase",
            recordedAtMillis = now,
        )
    }

    suspend fun importGuidedSetupTasks(
        drafts: List<Pair<File, TaskSetupDraft>>,
        contractsByTaskId: Map<String, ParsedPublishedContract>,
        archivesVerifiedByTask: Map<String, Boolean?>,
        journalEntriesByTask: Map<String, List<ClassifiedJournalEntry>>,
        issues: MutableList<MigrationIssue>,
    ): GuidedSetupImportResult {
        var imported = 0
        var updated = 0
        var revisionsImported = 0
        var readOnlyLegacyCount = 0
        var branchesImported = 0
        var conflicts = 0

        val allTaskIds = (drafts.map { it.second.id } + contractsByTaskId.keys).toCollection(linkedSetOf())
        val draftsByTask = drafts.associate { it.second.id to it }
        val now = clock()

        for (taskId in allTaskIds) {
            val draftPair = draftsByTask[taskId]
            val draft = draftPair?.second
            val contract = contractsByTaskId[taskId]
            val sourcePath = contract?.sourceFile?.absolutePath ?: draftPair?.first?.absolutePath ?: taskId

            val existing = database.taskDao().getById(taskId)
            if (existing != null && existing.profile != PROFILE_SINGLE_BRANCH) {
                conflicts++
                issues += MigrationIssue(
                    sourcePath = sourcePath,
                    taskId = taskId,
                    severity = MigrationSeverity.COLLISION_ATTENTION,
                    message = "Guided setup task '$taskId' collides with existing '${existing.profile}' task (MIG-1).",
                )
                eventWriter.appendIfMissing(
                    taskId = existing.taskId,
                    migrationKey = "migration:collision:guided:$taskId",
                    eventKind = "migration_collision_attention",
                    summary = "Task ID collision with legacy draft/contract",
                    recordedAtMillis = now,
                )
                continue
            }

            val journalEntries = journalEntriesByTask[taskId].orEmpty()
            // A draft that was never published and has no recorded external step stays in its file
            // (ADD-016). A published contract is still imported, so MIG-2 applies to its branch.
            if (existing == null && contract == null && journalEntries.isEmpty()) continue

            val archiveVerified = archivesVerifiedByTask[taskId]
            val phaseOutcome = deriveGuidedPhase(draft, contract, archiveVerified, journalEntries)
            phaseOutcome.second?.let { attention ->
                issues += MigrationIssue(sourcePath, taskId, MigrationSeverity.WARNING_ATTENTION, attention)
            }

            val parsedContractObj = contract?.let { runCatching { Json.parse(it.published.contractJson).asObject() }.getOrNull() }
            val repoSlug = contract?.published?.repository?.takeIf { it.isNotBlank() }
                ?: draft?.repository?.takeIf { it.isNotBlank() }
                ?: parsedContractObj?.obj("repository")?.string("repository").orEmpty()
            val branchName = contract?.published?.branch?.takeIf { it.isNotBlank() }
                ?: parsedContractObj?.obj("repository")?.string("branch")?.takeIf { it.isNotBlank() }
                ?: "bbranch/$taskId"
            val baseSha = parsedContractObj?.obj("repository")?.string("base_revision").orEmpty()
            val title = contract?.published?.title?.takeIf { it.isNotBlank() }
                ?: draft?.title?.takeIf { it.isNotBlank() }
                ?: taskId
            val createdMillis = contract?.published?.publishedAtMillis?.takeIf { it > 0L }
                ?: draft?.updatedAtMillis?.takeIf { it > 0L }
                ?: now
            val updatedMillis = maxOf(draft?.updatedAtMillis ?: 0L, createdMillis)

            if (existing == null) {
                database.taskDao().insert(
                    TaskEntity(
                        taskId = taskId,
                        profile = PROFILE_SINGLE_BRANCH,
                        title = title,
                        repositoryId = null,
                        repositorySlug = repoSlug,
                        baseSha = baseSha,
                        phase = phaseOutcome.first,
                        archived = false,
                        createdAtMillis = createdMillis,
                        updatedAtMillis = updatedMillis,
                    ),
                )
                imported++
            } else {
                val updatedRow = existing.copy(
                    title = existing.title.ifBlank { title },
                    repositorySlug = existing.repositorySlug.ifBlank { repoSlug },
                    baseSha = existing.baseSha.ifBlank { baseSha },
                    updatedAtMillis = maxOf(existing.updatedAtMillis, updatedMillis),
                )
                if (updatedRow != existing) {
                    database.taskDao().update(updatedRow)
                    updated++
                }
            }

            if (contract != null) {
                if (!contract.digestMatches) {
                    issues += MigrationIssue(
                        sourcePath = contract.sourceFile.absolutePath,
                        taskId = taskId,
                        severity = MigrationSeverity.CORRUPT_PRESERVED,
                        message = "Contract digest mismatch in ${contract.sourceFile.name}; imported verbatim and flagged without re-serialising (CON-2, CON-3).",
                    )
                }
                if (contract.isLegacyReadOnly) {
                    readOnlyLegacyCount++
                    val reason = contract.validationMessages.firstOrNull() ?: "Legacy BTC ${contract.wireVersion} is read-only (CON-5)."
                    issues += MigrationIssue(
                        sourcePath = contract.sourceFile.absolutePath,
                        taskId = taskId,
                        severity = MigrationSeverity.INFO,
                        message = "Published contract for $taskId wrapped read-only ($reason)",
                    )
                }

                val existingRev = database.contractRevisionDao().get(taskId, 1)
                val existingByDigest = database.contractRevisionDao().getByDigest(contract.published.digest)
                if (existingRev == null && existingByDigest == null) {
                    database.contractRevisionDao().insert(
                        ContractRevisionEntity(
                            taskId = taskId,
                            revision = 1,
                            digest = contract.published.digest,
                            canonicalBytes = contract.canonicalBytes,
                            frozen = true,
                            wireVersion = contract.wireVersion,
                            createdAtMillis = createdMillis,
                        ),
                    )
                    revisionsImported++
                } else if (existingByDigest != null && existingByDigest.taskId != taskId) {
                    conflicts++
                    issues += MigrationIssue(
                        sourcePath = contract.sourceFile.absolutePath,
                        taskId = taskId,
                        severity = MigrationSeverity.COLLISION_ATTENTION,
                        message = "Contract digest ${contract.published.digest} already belongs to task ${existingByDigest.taskId}.",
                    )
                }

                if (branchName.isNotBlank() && database.taskBranchDao().get(taskId, "task") == null) {
                    database.taskBranchDao().upsert(
                        TaskBranchEntity(
                            taskId = taskId,
                            role = "task",
                            repositoryId = null,
                            repositorySlug = repoSlug,
                            fullName = branchName,
                            baseSha = baseSha,
                            observedHead = null,
                            observedAtMillis = createdMillis,
                            ownershipState = if (hasSucceededBranchCreation(journalEntries)) {
                                MigrationConstants.OWNERSHIP_OWNED
                            } else {
                                MigrationConstants.OWNERSHIP_UNVERIFIED
                            },
                        ),
                    )
                    branchesImported++
                    if (!hasSucceededBranchCreation(journalEntries)) {
                        issues += MigrationIssue(
                            sourcePath = sourcePath,
                            taskId = taskId,
                            severity = MigrationSeverity.WARNING_ATTENTION,
                            message = "Branch of '$taskId' registered as UNVERIFIED: no journal entry shows its creation (§14.2, MIG-2). Verify it with the provider.",
                        )
                    }
                }
            }

            eventWriter.appendIfMissing(
                taskId = taskId,
                migrationKey = "migration:guided:$taskId",
                eventKind = "migration_task_imported",
                summary = "Imported guided setup task (${if (contract != null) "published" else "draft"}) as ${phaseOutcome.first}",
                recordedAtMillis = now,
            )
        }

        return GuidedSetupImportResult(
            tasksImported = imported,
            tasksUpdated = updated,
            contractRevisionsImported = revisionsImported,
            legacyReadOnlyContracts = readOnlyLegacyCount,
            branchesImported = branchesImported,
            conflictsDetected = conflicts,
        )
    }

    private fun derivePocPhase(
        task: BuildBranchTask,
        archiveVerified: Boolean?,
        hasCollectedArtifacts: Boolean,
        journalEntries: List<ClassifiedJournalEntry>,
    ): Pair<String, String?> = when (task.lifecycle) {
        BuildBranchLifecycle.DRAFT -> "DRAFT" to null
        BuildBranchLifecycle.CREATING -> "FROZEN" to "PoC task '${task.taskId}' stopped in CREATING; needs reconciliation."
        BuildBranchLifecycle.READY_FOR_AGENT, BuildBranchLifecycle.WAITING_FOR_AGENT -> "ACTIVE" to null
        BuildBranchLifecycle.OUTPUT_AVAILABLE -> "COLLECTING" to null
        BuildBranchLifecycle.COLLECTED, BuildBranchLifecycle.CLEANUP_PENDING, BuildBranchLifecycle.COMPLETE -> {
            val archivedOk = archiveVerified == true || (archiveVerified == null && task.lifecycle != BuildBranchLifecycle.COMPLETE && hasCollectedArtifacts)
            if (archiveVerified == true) {
                "COMPLETE" to null
            } else {
                val msg = if (archivedOk) {
                    "Task '${task.taskId}' had legacy lifecycle ${task.lifecycle.name} without a verified archive manifest; held in COLLECTING until archived and verified (§14.2)."
                } else {
                    "Task '${task.taskId}' had legacy lifecycle ${task.lifecycle.name} with missing or unverified archive; held in COLLECTING with attention (§14.2)."
                }
                "COLLECTING" to msg
            }
        }
        BuildBranchLifecycle.FAILED -> {
            val proven = when {
                archiveVerified == true -> "COMPLETE"
                hasCollectedArtifacts || task.repositoryState == RepositoryState.BRANCH_UPDATED -> "COLLECTING"
                task.repositoryState == RepositoryState.BRANCH_CREATED -> "ACTIVE"
                journalEntries.any { it.disposition == MigrationJournalDisposition.SUCCEEDED && it.operationType == "create_branch" } -> "ACTIVE"
                else -> "FROZEN"
            }
            proven to "PoC task '${task.taskId}' had legacy lifecycle FAILED; imported conservatively as $proven with attention, not ABORTED (§14.2)."
        }
    }

    /**
     * The attempt state that the legacy record proves, and no more (§14.2).
     *
     * The legacy store holds no handoff, validation or sign-off record. `WAITING_FOR_AGENT` therefore
     * gives no attempt, and a collected or finished task gives `SUBMITTED`: output exists, nothing
     * shows it was validated or signed off.
     */
    private fun derivePocAttemptState(task: BuildBranchTask): String? = when (task.lifecycle) {
        BuildBranchLifecycle.OUTPUT_AVAILABLE,
        BuildBranchLifecycle.COLLECTED,
        BuildBranchLifecycle.CLEANUP_PENDING,
        BuildBranchLifecycle.COMPLETE,
        -> "SUBMITTED"
        BuildBranchLifecycle.FAILED -> "FAILED"
        else -> null
    }

    /**
     * Branch ownership of a PoC task, from what the app recorded. Deleted is the app's own record.
     * Owned needs the app's own record of creating or updating the branch, or a journal entry that
     * shows the creation. Anything else stays unverified until the provider confirms it.
     */
    private fun pocBranchOwnership(task: BuildBranchTask, journalEntries: List<ClassifiedJournalEntry>): String = when {
        task.repositoryState == RepositoryState.BRANCH_DELETED -> MigrationConstants.OWNERSHIP_DELETED
        task.repositoryState == RepositoryState.BRANCH_CREATED ||
            task.repositoryState == RepositoryState.BRANCH_UPDATED ||
            hasSucceededBranchCreation(journalEntries) -> MigrationConstants.OWNERSHIP_OWNED
        else -> MigrationConstants.OWNERSHIP_UNVERIFIED
    }

    private fun hasSucceededBranchCreation(journalEntries: List<ClassifiedJournalEntry>): Boolean =
        journalEntries.any {
            it.disposition == MigrationJournalDisposition.SUCCEEDED && it.operationType == "create_branch"
        }

    private fun deriveGuidedPhase(
        draft: TaskSetupDraft?,
        contract: ParsedPublishedContract?,
        archiveVerified: Boolean?,
        journalEntries: List<ClassifiedJournalEntry>,
    ): Pair<String, String?> {
        val isPublished = contract != null || !draft?.publishedDigest.isNullOrBlank()
        if (!isPublished) return "DRAFT" to null

        if (archiveVerified == true) return "COMPLETE" to null

        val hasUncertain = journalEntries.any {
            it.state == OperationOutcomeState.OUTCOME_UNKNOWN.wireName ||
                it.disposition == MigrationJournalDisposition.UNRECOGNIZED_FLAGGED
        }
        val hasBranchSucceeded = journalEntries.any {
            it.disposition == MigrationJournalDisposition.SUCCEEDED && it.operationType == "create_branch"
        }
        val hasCommitSucceeded = journalEntries.any {
            it.disposition == MigrationJournalDisposition.SUCCEEDED && it.operationType == "commit"
        }
        return when {
            hasCommitSucceeded && !hasUncertain ->
                "COLLECTING" to "Published task committed output offline without a verified archive; held in COLLECTING."
            hasUncertain ->
                "FROZEN" to "Published task has uncertain or unrecognised journal operations requiring reconciliation (§14.2)."
            hasBranchSucceeded ->
                "ACTIVE" to null
            journalEntries.isEmpty() ->
                "FROZEN" to null
            else ->
                "FROZEN" to "Published task has incomplete provisioning journal state; requires reconciliation (§14.2)."
        }
    }

    data class MutableTaskCounts(
        var tasksImported: Int = 0,
        var tasksUpdated: Int = 0,
        var branchesImported: Int = 0,
        var attemptsImported: Int = 0,
        var conflictsDetected: Int = 0,
    )
}
