package com.inscopexlabs.gitana.bbranch.workflow

import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask

/**
 * Reconciles the stored task record with the repository provider after a restart.
 *
 * The app may have been killed between two provider calls. The recovery reads the stored
 * record, asks the provider whether the task branch still exists and reports the result, so
 * that the operator is never shown a state that the provider contradicts
 * (spec v3, sections 11.2 and 12.3).
 */
class BuildBranchRecovery {

    /**
     * Returns the task as the provider and the local record agree on it.
     */
    suspend fun reconcile(task: BuildBranchTask): Result<BuildBranchTask> =
        TODO("Standard 1, Stage 1: reconcile the stored record with the provider state.")
}
