package com.inscopexlabs.gitana.bbranch.ui

import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.recovery.ParkedTaskReport
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.setup.DraftSummary
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.ui.dashboard.deriveAttentionReasons

internal data class LoadedHomeItems(
    val drafts: List<DraftSummary>,
    val homeTasks: List<HomeTaskItem>,
)

/**
 * Merges local drafts, provisioned tasks, the active legacy task, and transition-boundary
 * snapshots into a unified newest-first list for the Build Branch dashboard.
 */
internal class BuildBranchHomeItemsLoader(
    private val draftStore: TaskSetupDraftStore,
    private val provisionedTaskRepository: ProvisionedTaskRepository?,
    private val transitionBoundary: TaskTransitionBoundary?,
) {

    suspend fun load(
        legacyTask: BuildBranchTask?,
        parkedTasks: List<ParkedTaskReport>,
    ): LoadedHomeItems {
        val loadedDrafts = runCatching { draftStore.list() }.getOrDefault(emptyList())
        val loadedProvisioned = runCatching {
            provisionedTaskRepository?.listAll().orEmpty()
        }.getOrDefault(emptyList())
        val allSnapshots = runCatching {
            transitionBoundary?.listAllTasks().orEmpty()
        }.getOrDefault(emptyList())
        val snapshotById = allSnapshots.associateBy { it.taskId }
        val parkedByTaskId = parkedTasks.associateBy { it.taskId }
        val provisionedIds = loadedProvisioned.mapTo(mutableSetOf()) { it.taskId }

        val draftItems = loadedDrafts
            .filter { it.id !in provisionedIds }
            .map { summary ->
                val snapshot = snapshotById[summary.id]
                HomeTaskItem(
                    id = summary.id,
                    title = summary.title,
                    repository = summary.repository,
                    statusLabel = TaskStatusLabel.DRAFT,
                    kind = HomeTaskKind.DRAFT,
                    updatedAtMillis = summary.updatedAtMillis,
                    step = summary.step,
                    profile = snapshot?.profile ?: TaskProfile.SINGLE_BRANCH,
                    phase = TaskPhase.DRAFT,
                    attemptStates = snapshot?.attempts?.mapTo(mutableSetOf()) { it.state }.orEmpty(),
                    attentionReasons = deriveAttentionReasons(
                        snapshot = snapshot,
                        parked = parkedByTaskId[summary.id],
                    ),
                )
            }

        val provisionedItems = loadedProvisioned.map { record ->
            val snapshot = snapshotById[record.taskId]
            val phase = snapshot?.phase ?: TaskPhase.fromWire(record.phase) ?: TaskPhase.ACTIVE
            HomeTaskItem(
                id = record.taskId,
                title = record.provisioned.title,
                repository = record.provisioned.repository,
                statusLabel = record.statusLabel(),
                kind = HomeTaskKind.PROVISIONED,
                updatedAtMillis = maxOf(
                    record.updatedAtMillis,
                    record.createdAtMillis,
                    snapshot?.updatedAtMillis ?: 0L,
                ),
                profile = snapshot?.profile ?: TaskProfile.SINGLE_BRANCH,
                phase = phase,
                attemptStates = snapshot?.attempts?.mapTo(mutableSetOf()) { it.state }.orEmpty(),
                attentionReasons = deriveAttentionReasons(
                    snapshot = snapshot,
                    provisioned = record,
                    parked = parkedByTaskId[record.taskId],
                ),
                archived = snapshot?.archived == true,
                canToggleArchive = snapshot != null && phase.isTerminal,
            )
        }

        val activeLegacyId = legacyTask?.taskId?.takeIf { it.isNotBlank() && it !in provisionedIds }
        val legacyItems = legacyTask
            ?.takeIf { it.taskId == activeLegacyId }
            ?.let { task ->
                val snapshot = snapshotById[task.taskId]
                val phase = snapshot?.phase ?: legacyPhase(task)
                listOf(
                    HomeTaskItem(
                        id = task.taskId,
                        title = task.title,
                        repository = task.repository.fullName,
                        statusLabel = legacyStatusLabel(task),
                        kind = HomeTaskKind.LEGACY,
                        updatedAtMillis = maxOf(task.createdAtMillis, snapshot?.updatedAtMillis ?: 0L),
                        profile = snapshot?.profile ?: TaskProfile.SINGLE_BRANCH,
                        phase = phase,
                        attemptStates = snapshot?.attempts?.mapTo(mutableSetOf()) { it.state }.orEmpty(),
                        attentionReasons = deriveAttentionReasons(
                            snapshot = snapshot,
                            legacyTask = task,
                            parked = parkedByTaskId[task.taskId],
                        ),
                        archived = snapshot?.archived == true,
                        canToggleArchive = snapshot != null && phase.isTerminal,
                    ),
                )
            }
            .orEmpty()

        val draftIds = loadedDrafts.mapTo(mutableSetOf()) { it.id }
        val boundaryItems = allSnapshots
            .filter { snapshot ->
                snapshot.taskId !in provisionedIds &&
                    snapshot.taskId !in draftIds &&
                    snapshot.taskId != activeLegacyId
            }
            .map { snapshot ->
                HomeTaskItem(
                    id = snapshot.taskId,
                    title = snapshot.title,
                    repository = snapshot.repositorySlug,
                    statusLabel = phaseStatusLabel(snapshot.phase),
                    kind = if (snapshot.profile == TaskProfile.DOSSIER) HomeTaskKind.DOSSIER else HomeTaskKind.LEGACY,
                    updatedAtMillis = maxOf(snapshot.updatedAtMillis, snapshot.createdAtMillis),
                    profile = snapshot.profile,
                    phase = snapshot.phase,
                    attemptStates = snapshot.attempts.mapTo(mutableSetOf()) { it.state },
                    attentionReasons = deriveAttentionReasons(
                        snapshot = snapshot,
                        parked = parkedByTaskId[snapshot.taskId],
                    ),
                    archived = snapshot.archived,
                    canToggleArchive = snapshot.phase.isTerminal,
                )
            }

        return LoadedHomeItems(
            drafts = loadedDrafts,
            homeTasks = (draftItems + provisionedItems + legacyItems + boundaryItems)
                .sortedByDescending { it.updatedAtMillis },
        )
    }

    private fun phaseStatusLabel(phase: TaskPhase): TaskStatusLabel = when (phase) {
        TaskPhase.DRAFT -> TaskStatusLabel.DRAFT
        TaskPhase.FROZEN, TaskPhase.ACTIVE -> TaskStatusLabel.PROVISIONED
        TaskPhase.COLLECTING, TaskPhase.DELIVERING -> TaskStatusLabel.SUBMITTED
        TaskPhase.COMPLETE -> TaskStatusLabel.COMMITTED
        TaskPhase.ABORTED -> TaskStatusLabel.ABORTED
    }

    private fun legacyPhase(task: BuildBranchTask): TaskPhase = when {
        task.lifecycle == BuildBranchLifecycle.COMPLETE ||
            task.lifecycle == BuildBranchLifecycle.COLLECTED ||
            task.lifecycle == BuildBranchLifecycle.CLEANUP_PENDING ||
            task.deliveryState == DeliveryState.DELIVERED -> TaskPhase.COMPLETE
        task.lifecycle == BuildBranchLifecycle.OUTPUT_AVAILABLE ||
            task.lifecycle == BuildBranchLifecycle.WAITING_FOR_AGENT -> TaskPhase.COLLECTING
        task.lifecycle == BuildBranchLifecycle.FAILED -> TaskPhase.ABORTED
        else -> TaskPhase.ACTIVE
    }

    private fun legacyStatusLabel(task: BuildBranchTask): TaskStatusLabel = when {
        task.lifecycle == BuildBranchLifecycle.COMPLETE ||
            task.lifecycle == BuildBranchLifecycle.COLLECTED ||
            task.lifecycle == BuildBranchLifecycle.CLEANUP_PENDING ||
            task.deliveryState == DeliveryState.DELIVERED -> TaskStatusLabel.COMMITTED
        task.lifecycle == BuildBranchLifecycle.OUTPUT_AVAILABLE ||
            task.lifecycle == BuildBranchLifecycle.WAITING_FOR_AGENT -> TaskStatusLabel.SUBMITTED
        task.lifecycle == BuildBranchLifecycle.FAILED -> TaskStatusLabel.ABORTED
        else -> TaskStatusLabel.PROVISIONED
    }
}
