package com.inscopexlabs.gitana.bbranch.storage

import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact

/**
 * The durable record of the task, so that the operator finds the task again after the app
 * was killed or the device was restarted.
 *
 * Only non secret metadata is stored. The GitHub token is never written (POC plan, section 7;
 * spec v3, section 11.2).
 */
interface TaskRecordStore {

    /** Stores or replaces the record of [task]. */
    suspend fun saveTask(task: BuildBranchTask)

    /** Reads the last stored task, or null when no task was stored. */
    suspend fun loadTask(): BuildBranchTask?

    /** Removes the stored task record. */
    suspend fun clearTask()

    /** Records that [artifact] was collected for its task. */
    suspend fun saveArtifact(artifact: StoredArtifact)

    /** Lists the recorded artifacts of [taskId]. */
    suspend fun listArtifacts(taskId: String): List<StoredArtifact>
}
