package com.inscopexlabs.gitana.bbranch.storage

import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleSnapshot
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.data.database.ArtifactEntity
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * The task record store after the cut-over (P3.5, MIG-6, ADD-016).
 *
 * The legacy files are read and never written. The task keeps its fixed fields from the legacy
 * record, its position is read through the transition boundary, and files collected from now on
 * are recorded in Room. [migrate] runs before the first read or write, and runs again on the
 * next call when it failed.
 *
 * Classification: Standard 1, Stage 3.
 */
class CutoverTaskRecordStore(
    private val legacy: TaskRecordStore,
    private val database: BuildBranchDatabase,
    private val boundary: TaskTransitionBoundary,
    private val migrate: suspend () -> Unit,
) : TaskRecordStore {

    private val migrationLock = Mutex()
    private var migrated = false

    private suspend fun ensureMigrated() = migrationLock.withLock {
        if (!migrated) {
            migrate()
            migrated = true
        }
    }

    /** Writes nothing: the transition boundary already holds the change (MIG-6). */
    override suspend fun saveTask(task: BuildBranchTask) = ensureMigrated()

    override suspend fun loadTask(): BuildBranchTask? {
        ensureMigrated()
        val stored = legacy.loadTask() ?: return null
        val snapshot = boundary.getSnapshot(stored.taskId) ?: return stored
        return stored.advancedBy(snapshot)
    }

    /** Writes nothing: legacy records are not deleted during the pilot (MIG-5). */
    override suspend fun clearTask() = ensureMigrated()

    override suspend fun saveArtifact(artifact: StoredArtifact) {
        ensureMigrated()
        checkNotNull(database.taskDao().getById(artifact.taskId)) {
            "The collected file cannot be recorded: task ${artifact.taskId} is not stored."
        }
        val artifactId = "collected:${artifact.attemptId}:${artifact.fileName}"
        if (database.artifactDao().listByTask(artifact.taskId).any { it.artifactId == artifactId }) return
        database.artifactDao().insert(
            ArtifactEntity(
                taskId = artifact.taskId,
                artifactId = artifactId,
                attemptId = artifact.attemptId,
                type = COLLECTED_TYPE,
                mediaType = null,
                storageRef = artifact.localPath,
                repositoryPath = null,
                digest = artifact.sha256,
                admissionStatus = VERIFIED,
                createdAtMillis = artifact.collectedAtMillis,
            ),
        )
    }

    override suspend fun listArtifacts(taskId: String): List<StoredArtifact> {
        ensureMigrated()
        val recorded = database.artifactDao().listByTask(taskId)
            .filter { it.type == COLLECTED_TYPE && it.admissionStatus == VERIFIED }
            .mapNotNull { row ->
                val path = row.storageRef ?: return@mapNotNull null
                StoredArtifact(
                    taskId = taskId,
                    attemptId = row.attemptId.orEmpty(),
                    fileName = File(path).name,
                    localPath = path,
                    sizeBytes = File(path).length(),
                    sha256 = row.digest,
                    collectedAtMillis = row.createdAtMillis,
                )
            }
        return (legacy.listArtifacts(taskId) + recorded)
            .distinctBy { it.attemptId to it.fileName }
            .sortedBy { it.fileName }
    }

    /** Moves the stored record forward to what the boundary proves, and never backwards. */
    private fun BuildBranchTask.advancedBy(snapshot: TaskLifecycleSnapshot): BuildBranchTask {
        val branchDeleted = snapshot.branch?.state == BranchState.DELETED
        val complete = snapshot.phase == TaskPhase.COMPLETE
        val submitted = snapshot.phase == TaskPhase.COLLECTING || snapshot.phase == TaskPhase.DELIVERING
        val position = when {
            complete && branchDeleted -> BuildBranchLifecycle.COMPLETE
            complete && lifecycle != BuildBranchLifecycle.COMPLETE &&
                lifecycle != BuildBranchLifecycle.CLEANUP_PENDING -> BuildBranchLifecycle.COLLECTED
            submitted && (
                lifecycle == BuildBranchLifecycle.CREATING ||
                    lifecycle == BuildBranchLifecycle.READY_FOR_AGENT ||
                    lifecycle == BuildBranchLifecycle.WAITING_FOR_AGENT
                ) -> BuildBranchLifecycle.OUTPUT_AVAILABLE
            else -> lifecycle
        }
        return copy(
            lifecycle = position,
            repositoryState = if (branchDeleted) RepositoryState.BRANCH_DELETED else repositoryState,
            deliveryState = if (snapshot.latestDelivery?.state == DeliveryLifecycleState.DELIVERED) {
                DeliveryState.DELIVERED
            } else {
                deliveryState
            },
        )
    }

    private companion object {
        const val COLLECTED_TYPE = "collected_output"
        const val VERIFIED = "VERIFIED"
    }
}
