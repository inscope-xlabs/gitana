package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionAdapter
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.setup.SetupFailure
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.RepositoryState

internal data class TaskCallbacks(
    val currentState: () -> TaskUiState,
    val updateState: (TaskUiState) -> Unit,
    val setDerivedState: (TaskUiState) -> Unit,
    val persistSnapshot: suspend (eventKind: String, eventDetail: String) -> Unit,
    val report: (SetupFailure) -> Unit,
    val reportProviderFailure: (fallbackCode: String, fallbackPrefix: String, failure: Throwable) -> Unit,
)

/**
 * Commits accepted structured-text deliveries to the task branch via [GitDataCommitter].
 */
internal class TaskDeliveryCoordinator(
    private val committer: GitDataCommitter?,
    private val credentialPersistence: CredentialPersistence,
    private val transitionAdapter: GuidedSetupTransitionAdapter?,
) {

    suspend fun commitDelivery(
        task: ProvisionedTask,
        contract: BuildTaskContract,
        outcome: DeliveryOutcome,
        deliveryText: String,
        uploadedBy: String,
        callbacks: TaskCallbacks,
    ) {
        val worker = committer ?: return
        callbacks.updateState(callbacks.currentState().copy(busy = true, failure = null))
        val files = outcome.files.associate { file -> file.path to file.content.toByteArray(Charsets.UTF_8) }
        val attestation = TaskStateDeriver.buildAttestation(contract, deliveryText, uploadedBy)
        val message = attestation.commitMessage(
            "Build Branch delivery of " + contract.task.taskId + " (" + files.size + " files)",
        )
        val repository = contract.repository.repository.split("/")
        runCatching {
            worker.commit(
                repository = RepositoryRef(repository[0], repository[1]),
                branch = task.branch,
                files = files,
                message = message,
                parentSha = task.baseCommitSha,
                operationId = "commit-" + contract.task.taskId + "-" + TaskStateDeriver.deliveryDigest(deliveryText),
            )
        }.onSuccess { result ->
            credentialPersistence.clearRejectedState()
            val current = callbacks.currentState()
            callbacks.setDerivedState(
                current.copy(
                    provisioned = current.provisioned?.copy(branchHeadSha = result.sha),
                    commitSha = result.sha,
                    attestation = attestation,
                    taskState = current.taskState.copy(
                        execution = ExecutionState.COMPLETION_REPORTED,
                        delivery = DeliveryState.DELIVERED,
                        repository = RepositoryState.BRANCH_UPDATED,
                    ),
                    notice = SetupNotice.DELIVERY_COMMITTED,
                ),
            )
            callbacks.persistSnapshot(
                "delivery_committed",
                "Committed delivery ${result.sha.take(12)}",
            )
            callbacks.updateState(callbacks.currentState().copy(busy = false))
        }.onFailure { failure ->
            runCatching {
                transitionAdapter?.onDeliveryFailed(
                    taskId = task.taskId,
                    code = "DELIVERY_NOT_COMMITTED",
                    reason = failure.message ?: "The delivery could not be committed.",
                )
            }
            callbacks.updateState(callbacks.currentState().copy(busy = false))
            callbacks.reportProviderFailure(
                "DELIVERY_NOT_COMMITTED",
                "The delivery could not be committed: ",
                failure,
            )
        }
    }
}
