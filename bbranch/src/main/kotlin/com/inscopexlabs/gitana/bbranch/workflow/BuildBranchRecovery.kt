package com.inscopexlabs.gitana.bbranch.workflow

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.model.BuildBranchFailure
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reconciles the stored task record with the repository provider after a restart.
 *
 * The app may have been killed between two provider calls. The recovery reads the stored
 * record, asks the provider whether the task branch still exists and reports the result, so
 * that the operator is never shown a state that the provider contradicts
 * (spec v3, sections 11.2 and 12.3).
 *
 * Standard 1, Stage 3: the reconciliation reports a typed failure instead of throwing, so
 * that the operator interface can show the reason and offer a retry.
 */
class BuildBranchRecovery(
    private val gitHub: BBranchGitHubPort,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    /**
     * Returns the task as the provider and the local record agree on it.
     *
     * A branch that still exists leaves the task as it is. A branch that is gone while the
     * output was collected means that the cleanup happened before the app was closed. A
     * branch that is gone while the output was not collected is a failure, because the work
     * of the agent is lost.
     */
    suspend fun reconcile(task: BuildBranchTask): Result<BuildBranchTask> =
        runCatchingCancellable {
            withContext(dispatcher) {
                val exists = gitHub.branchExists(task.repository, task.branch)
                when {
                    exists -> task
                    task.deliveryState == DeliveryState.DELIVERED -> task.copy(
                        lifecycle = BuildBranchLifecycle.COMPLETE,
                        repositoryState = RepositoryState.BRANCH_DELETED,
                    )
                    else -> throw BuildBranchException(
                        BuildBranchFailure.branchMissing(
                            "reconcile",
                            "The task branch does not exist any more and the output was not collected.",
                            "reconcile",
                        ),
                    )
                }
            }
        }.recoverCatching { throwable -> throw toFailure(throwable, "reconcile", "reconcile") }

    /**
     * Performs operation-aware read-only verification for [task] against the provider
     * (P4.1, RCV-1, RCV-2, RCV-4), distinguishing a matching branch from a foreign/divergent
     * branch and reporting uncollected loss explicitly.
     */
    suspend fun reconcileObservation(
        task: BuildBranchTask,
        recordedCommits: Set<String> = emptySet(),
    ): com.inscopexlabs.gitana.bbranch.application.recovery.ReconciliationObservation = withContext(dispatcher) {
        val reconciler = com.inscopexlabs.gitana.bbranch.application.recovery.OperationReconciler(gitHub)
        val target = if (task.deliveryState == DeliveryState.DELIVERED) {
            com.inscopexlabs.gitana.bbranch.application.recovery.ReconciliationTarget.DeleteBranch(
                operationId = "legacy-reconcile-${task.taskId}",
                taskId = task.taskId,
                repository = task.repository,
                branch = task.branch,
                expectedHeadSha = recordedCommits.lastOrNull() ?: task.baseCommitSha,
            )
        } else {
            com.inscopexlabs.gitana.bbranch.application.recovery.ReconciliationTarget.CreateBranch(
                operationId = "legacy-reconcile-${task.taskId}",
                taskId = task.taskId,
                repository = task.repository,
                branch = task.branch,
                baseSha = task.baseCommitSha,
                recordedCommits = recordedCommits,
            )
        }
        val obs = reconciler.reconcile(target)
        if (task.deliveryState != DeliveryState.DELIVERED &&
            obs.status == com.inscopexlabs.gitana.bbranch.application.recovery.ReconciliationStatus.CONFIRMED_ABSENT
        ) {
            obs.copy(
                status = com.inscopexlabs.gitana.bbranch.application.recovery.ReconciliationStatus.LOST_WORK,
                nextStep = com.inscopexlabs.gitana.bbranch.application.recovery.ReconciliationNextStep.INSPECT_LOSS,
                disposition = null,
                summary = "Task branch ${task.branch} is missing before collection",
                detail = "Uncollected work on ${task.branch} in ${task.repository.fullName} is reported as loss (RCV-4).",
            )
        } else {
            obs
        }
    }

    private fun toFailure(
        throwable: Throwable,
        operation: String,
        correlationId: String,
    ): BuildBranchException = when (throwable) {
        is BuildBranchException -> throwable
        is java.io.IOException -> BuildBranchException(
            BuildBranchFailure.networkError(operation, "The provider could not be reached.", correlationId),
        )
        else -> BuildBranchException(
            BuildBranchFailure.unexpectedResponse(operation, "The task could not be reconciled.", correlationId),
        )
    }
}
