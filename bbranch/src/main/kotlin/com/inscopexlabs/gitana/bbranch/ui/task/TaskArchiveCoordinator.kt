package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionAdapter
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.StagedPatchFileSummary
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.delivery.EffectiveDiffChecker
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchChangeKind
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.setup.SetupFailure
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.setup.TaskInputStore
import com.inscopexlabs.gitana.bbranch.setup.loadVerifiedInputs
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import kotlinx.coroutines.CancellationException

/**
 * Coordinates archive collection/verification, confirmed task branch deletion,
 * and Tier A effective diff checks.
 */
internal class TaskArchiveCoordinator(
    private val taskId: String,
    private val provisionedTaskRepository: ProvisionedTaskRepository,
    private val gitHub: BBranchGitHubPort,
    private val archive: VerifiedArchive?,
    private val diffChecker: EffectiveDiffChecker?,
    private val credentialPersistence: CredentialPersistence,
    private val identity: TaskIdentityGenerator,
    private val transitionAdapter: GuidedSetupTransitionAdapter?,
    private val inputStore: TaskInputStore,
) {

    suspend fun collectTextDelivery(
        task: ProvisionedTask,
        contract: BuildTaskContract,
        outcome: DeliveryOutcome,
        callbacks: TaskCallbacks,
    ) {
        val worker = archive ?: return
        callbacks.updateState(callbacks.currentState().copy(busy = true, failure = null))
        val files = outcome.files.associate { it.path to it.content.toByteArray(Charsets.UTF_8) }
        val mediaTypes = contract.delivery.requiredArtifacts.associate { it.path to it.mediaType.orEmpty() }
        val validation = outcome.files.associate { it.path to it.state.name.lowercase() }
        runCatching {
            worker.archive(task.taskId, task.executionId, task.executionId, files, mediaTypes, validation)
        }.onSuccess { result ->
            val verification = worker.verify(task.taskId, task.executionId)
            val latest = callbacks.currentState()
            callbacks.setDerivedState(
                latest.copy(
                    archive = result,
                    archiveVerification = verification,
                    taskState = latest.taskState.copy(
                        execution = if (verification.verified) ExecutionState.COMPLETED else ExecutionState.VALIDATING,
                    ),
                    notice = if (verification.verified) SetupNotice.ARCHIVE_VERIFIED else SetupNotice.ARCHIVE_NOT_VERIFIED,
                ),
            )
            callbacks.persistSnapshot(
                "delivery_collected",
                if (verification.verified) "Collected and verified archive (${result.manifest.size} files)"
                else "Collected archive but verification reported problems",
            )
            if (!verification.verified) {
                runCatching {
                    transitionAdapter?.onArchiveVerificationFailed(task.taskId, "Collected archive failed verification.")
                }
            }
            callbacks.updateState(callbacks.currentState().copy(busy = false))
        }.onFailure { failure ->
            callbacks.updateState(callbacks.currentState().copy(busy = false))
            callbacks.report(SetupFailure("ARCHIVE_NOT_WRITTEN", "The files could not be collected: " + failure.message))
        }
    }

    suspend fun collectPatchDelivery(
        task: ProvisionedTask,
        contract: BuildTaskContract,
        patchFilesForCollection: List<StagedPatchFileSummary>,
        callbacks: TaskCallbacks,
    ) {
        val worker = archive ?: return
        callbacks.updateState(callbacks.currentState().copy(busy = true, failure = null))
        val repoParts = task.repository.split("/")
        val repoRef = RepositoryRef(repoParts[0], repoParts[1])
        runCatching {
            val filesToArchive = linkedMapOf<String, ByteArray>()
            patchFilesForCollection.filter { it.kind != PatchChangeKind.DELETE }.forEach { file ->
                filesToArchive[file.path] = gitHub.downloadFile(repoRef, task.branch, file.path)
            }
            if (filesToArchive.isEmpty()) {
                contract.delivery.requiredArtifacts.forEach { artifact ->
                    gitHub.readFileAtCommit(repoRef, callbacks.currentState().commitSha, artifact.path)?.let { bytes ->
                        filesToArchive[artifact.path] = bytes
                    }
                }
            }
            val mediaTypes = contract.delivery.requiredArtifacts.associate { it.path to it.mediaType.orEmpty() }
            val validation = patchFilesForCollection.associate { it.path to it.validationState }
            worker.archive(task.taskId, task.executionId, task.executionId, filesToArchive, mediaTypes, validation)
        }.onSuccess { result ->
            val verification = worker.verify(task.taskId, task.executionId)
            val latest = callbacks.currentState()
            callbacks.setDerivedState(
                latest.copy(
                    archive = result,
                    archiveVerification = verification,
                    taskState = latest.taskState.copy(
                        execution = if (verification.verified) ExecutionState.COMPLETED else ExecutionState.VALIDATING,
                        patchStatus = if (verification.verified) PatchDeliveryStatus.ARTIFACTS_VERIFIED else latest.taskState.patchStatus,
                    ),
                    notice = if (verification.verified) SetupNotice.ARCHIVE_VERIFIED else SetupNotice.ARCHIVE_NOT_VERIFIED,
                ),
            )
            callbacks.persistSnapshot(
                "patch_collected",
                if (verification.verified) "Collected and verified patched archive (${result.manifest.size} files)"
                else "Collected patched archive but verification reported problems",
            )
            if (!verification.verified) {
                runCatching {
                    transitionAdapter?.onArchiveVerificationFailed(task.taskId, "Collected patched archive failed verification.")
                }
            }
            callbacks.updateState(callbacks.currentState().copy(busy = false))
        }.onFailure { failure ->
            callbacks.updateState(callbacks.currentState().copy(busy = false))
            callbacks.report(SetupFailure("ARCHIVE_NOT_WRITTEN", "The patched files could not be collected: " + failure.message))
        }
    }

    suspend fun deleteTaskBranch(
        task: ProvisionedTask,
        confirmedUnmerged: Boolean,
        callbacks: TaskCallbacks,
    ) {
        callbacks.updateState(callbacks.currentState().copy(busy = true, failure = null, unmergedDelete = null))
        val repository = task.repository.split("/")
        val repoRef = RepositoryRef(repository[0], repository[1])
        if (!confirmedUnmerged) {
            val blocked = unmergedReason(repoRef, task.branch)
            if (blocked != null) {
                callbacks.updateState(callbacks.currentState().copy(busy = false, unmergedDelete = blocked))
                return
            }
        }
        // Tasks provisioned before inputs were kept get them now, while the branch still exists.
        runCatching {
            provisionedTaskRepository.load(taskId)?.let { record ->
                loadVerifiedInputs(record, inputStore, gitHub, identity)
            }
        }
        runCatching { gitHub.deleteBranch(repoRef, task.branch) }
            .onSuccess {
                credentialPersistence.clearRejectedState()
                val latest = callbacks.currentState()
                callbacks.setDerivedState(
                    latest.copy(
                        taskState = latest.taskState.copy(repository = RepositoryState.BRANCH_DELETED),
                        notice = SetupNotice.BRANCH_DELETED,
                    ),
                )
                callbacks.persistSnapshot("branch_deleted", "Deleted remote branch ${task.branch}")
                callbacks.updateState(callbacks.currentState().copy(busy = false))
            }
            .onFailure { failure ->
                runCatching {
                    transitionAdapter?.onBranchDeleteFailed(
                        task.taskId,
                        failure.message ?: "The task branch could not be deleted.",
                    )
                }
                callbacks.updateState(callbacks.currentState().copy(busy = false))
                callbacks.reportProviderFailure("BRANCH_NOT_DELETED", "The task branch could not be deleted: ", failure)
            }
    }

    suspend fun refreshTierA(
        task: ProvisionedTask,
        contract: BuildTaskContract,
        callbacks: TaskCallbacks,
    ) {
        val checker = diffChecker ?: return
        callbacks.updateState(callbacks.currentState().copy(busy = true, failure = null))
        val repository = task.repository.split("/")
        val repositoryRef = RepositoryRef(repository[0], repository[1])
        val checkedFrom = task.branchHeadSha.ifBlank { task.baseCommitSha }
        runCatching {
            val head = checkNotNull(gitHub.readBranchHead(repositoryRef, task.branch)) {
                "The task branch no longer exists."
            }
            if (head == checkedFrom) null
            else checker.check(repositoryRef, task.branch, checkedFrom, head, contract)
        }.onSuccess { result ->
            if (result == null) {
                callbacks.updateState(callbacks.currentState().copy(busy = false, notice = null))
                callbacks.report(SetupFailure("TIER_A_NO_CHANGES", "The agent has not pushed anything to the task branch yet."))
                return@onSuccess
            }
            val latest = callbacks.currentState()
            callbacks.setDerivedState(
                latest.copy(
                    taskState = latest.taskState.copy(
                        delivery = if (result.accepted) DeliveryState.CHECKS_PASSED else DeliveryState.CHECKS_FAILED,
                    ),
                    notice = if (result.accepted) SetupNotice.TIER_A_ACCEPTED else SetupNotice.TIER_A_REFUSED,
                ),
            )
            callbacks.persistSnapshot(
                "tier_a_checked",
                if (result.accepted) "Tier A branch check accepted" else "Tier A branch check refused",
            )
            callbacks.updateState(callbacks.currentState().copy(busy = false))
            if (!result.accepted) {
                callbacks.report(SetupFailure("TIER_A_VIOLATION", result.violations.joinToString(" ") { it.message }))
            }
        }.onFailure { failure ->
            callbacks.updateState(callbacks.currentState().copy(busy = false))
            callbacks.reportProviderFailure("TIER_A_NOT_CHECKED", "The changes of the agent could not be checked: ", failure)
        }
    }

    private suspend fun unmergedReason(repository: RepositoryRef, branch: String): UnmergedDelete? =
        try {
            val head = gitHub.readBranchHead(repository, branch)
            when {
                head == null -> null
                gitHub.listPullRequests(repository, head = branch, base = null, state = "closed")
                    .any { it.merged && it.headSha == head } -> null
                else -> UnmergedDelete.NOT_MERGED
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            UnmergedDelete.NOT_CHECKED
        }
}
