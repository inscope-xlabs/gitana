package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.application.GuidedSetupTransitionAdapter
import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.LedgerCategory
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.state.TaskState

internal data class ProvisionCallbacks(
    val currentState: () -> TaskSetupUiState,
    val updateState: (TaskSetupUiState) -> Unit,
    val updateDraftUnfrozen: (PublishedContract) -> Unit,
    val audit: (
        category: LedgerCategory,
        event: String,
        summary: String,
        actor: String,
        detail: String?,
        subjectId: String,
    ) -> Unit,
    val report: (SetupFailure) -> Unit,
    val reportProviderFailure: (fallbackCode: String, fallbackPrefix: String, failure: Throwable) -> Unit,
    val recompute: () -> Unit,
    val refreshLists: suspend () -> Unit,
)

/**
 * Coordinates freezing a contract to BTC 1.3, provisioning the task branch, and persisting
 * the newly provisioned task record.
 */
internal class TaskSetupProvisioningCoordinator(
    private val publishedStore: PublishedContractStore,
    private val provisioner: ContractProvisioner?,
    private val credentialPersistence: CredentialPersistence,
    private val provisionedTaskRepository: ProvisionedTaskRepository?,
    private val transitionAdapter: GuidedSetupTransitionAdapter?,
    private val freezer: TaskSetupContractFreezer,
    private val copyCoordinator: TaskSetupCopyCoordinator,
    private val clock: () -> Long,
) {

    suspend fun provision(
        contract: BuildTaskContract,
        callbacks: ProvisionCallbacks,
    ) {
        val worker = provisioner ?: return
        callbacks.updateState(
            callbacks.currentState().copy(busy = true, failure = null, provisionedTaskIdToOpen = null),
        )
        credentialPersistence.awaitLoaded()
        val initialDraft = callbacks.currentState().draft
        callbacks.audit(
            LedgerCategory.PROCESS,
            "provision_started",
            "Provisioning started",
            AuditEntry.ACTOR_USER,
            "repository=${initialDraft.repository.trim()}",
            initialDraft.id,
        )

        val published = freezeOrReuse(contract, callbacks) ?: return

        val frozenBaseSha = freezer.extractBaseSha(published.contractJson)
        val frozenContract = freezer.buildContractFor(
            draft = callbacks.currentState().draft,
            published = published,
            headSha = frozenBaseSha,
            frozenJsonOverride = published.contractJson,
        )
        val provisionOpId = "provision-${published.taskId}-${contract.task.executionId}"
        val creatorSubject = freezer.extractCreatedBy(published.contractJson)
            .ifBlank { callbacks.currentState().uploadedBy.ifBlank { "operator" } }
        runCatching {
            transitionAdapter?.beginProvisioning(
                taskId = published.taskId,
                title = published.title,
                repositorySlug = published.repository,
                baseSha = frozenBaseSha,
                operationId = provisionOpId,
                operatorSubject = creatorSubject,
            )
            transitionAdapter?.onContractFrozen(
                taskId = published.taskId,
                contractRevision = 1,
                contractDigest = published.digest,
                operatorSubject = creatorSubject,
            )
        }

        val inputs = callbacks.currentState().draft.inputs.associate { input -> input.path to input.content }
        runCatching { worker.provision(frozenContract, inputs) }
            .onSuccess { task ->
                handleProvisionSuccess(task, published, inputs, callbacks)
            }
            .onFailure { failure ->
                val detail = (failure::class.simpleName + ": " + failure.message).take(MAX_AUDIT_DETAIL)
                runCatching {
                    transitionAdapter?.onProvisionFailed(
                        taskId = published.taskId,
                        operationId = provisionOpId,
                        reason = detail,
                    )
                }
                callbacks.audit(
                    LedgerCategory.NOTIFICATION,
                    "provision_failed",
                    "The task branch could not be provisioned",
                    AuditEntry.ACTOR_SYSTEM,
                    detail,
                    callbacks.currentState().draft.id,
                )
                callbacks.updateState(callbacks.currentState().copy(busy = false))
                callbacks.reportProviderFailure(
                    "TASK_NOT_PROVISIONED",
                    "The task branch could not be provisioned: ",
                    failure,
                )
            }
    }

    fun isLegacyReadOnly(state: TaskSetupUiState): Boolean {
        val draft = state.draft
        val existingStoredLegacy = draft.publishedDigest?.let { state.published }
            ?.takeIf { it.taskId == draft.id && !freezer.isBtc13(it.contractJson) }
        return existingStoredLegacy != null ||
            state.published?.takeIf { it.taskId == draft.id && !freezer.isBtc13(it.contractJson) } != null
    }

    private suspend fun freezeOrReuse(
        contract: BuildTaskContract,
        callbacks: ProvisionCallbacks,
    ): PublishedContract? {
        val state = callbacks.currentState()
        val currentDraft = state.draft
        val alreadyFrozen = state.published?.takeIf {
            currentDraft.publishedDigest != null &&
                it.taskId == currentDraft.id &&
                it.digest == currentDraft.publishedDigest &&
                freezer.isBtc13(it.contractJson)
        }
        if (alreadyFrozen != null) return alreadyFrozen

        val frozenJson = when (val result = freezer.freezeAsBtc13(contract)) {
            is FreezeResult.Frozen -> result.json
            is FreezeResult.Failed -> {
                callbacks.updateState(callbacks.currentState().copy(busy = false))
                callbacks.report(result.failure)
                callbacks.recompute()
                return null
            }
        }
        val created = PublishedContract(
            taskId = currentDraft.id,
            repository = currentDraft.repository.trim(),
            branch = contract.repository.branch,
            title = currentDraft.title.trim(),
            contractJson = frozenJson,
            digest = BuildTaskContract.digestOf(frozenJson),
            publishedAtMillis = clock(),
        )
        val savedPublished = runCatching { publishedStore.save(created) }
        if (savedPublished.isFailure) {
            callbacks.updateState(callbacks.currentState().copy(busy = false))
            callbacks.report(
                SetupFailure(
                    "CONTRACT_NOT_PUBLISHED",
                    "The contract could not be published: " + savedPublished.exceptionOrNull()?.message,
                ),
            )
            callbacks.recompute()
            return null
        }
        callbacks.updateDraftUnfrozen(created)
        callbacks.audit(
            LedgerCategory.STATE_CHANGE,
            "contract_frozen",
            "Contract frozen",
            AuditEntry.ACTOR_SYSTEM,
            "digest=${created.digest}",
            created.taskId,
        )
        return created
    }

    private suspend fun handleProvisionSuccess(
        task: ProvisionedTask,
        published: PublishedContract,
        inputs: Map<String, String>,
        callbacks: ProvisionCallbacks,
    ) {
        copyCoordinator.keepInputs(task.taskId, inputs) { category, event, summary, detail, subjectId ->
            callbacks.audit(category, event, summary, AuditEntry.ACTOR_SYSTEM, detail, subjectId)
        }
        credentialPersistence.clearRejectedState()
        val provisionedState = TaskState(
            execution = ExecutionState.READY,
            repository = RepositoryState.BRANCH_CREATED,
        )
        val persistResult = persistNewlyProvisioned(
            task = task,
            taskState = provisionedState,
            frozenContractJson = published.contractJson,
            uploadedBy = callbacks.currentState().uploadedBy,
        )
        if (persistResult.isFailure) {
            callbacks.updateState(callbacks.currentState().copy(busy = false))
            callbacks.audit(
                LedgerCategory.NOTIFICATION,
                "task_not_saved",
                "The provisioned task could not be saved",
                AuditEntry.ACTOR_SYSTEM,
                persistResult.exceptionOrNull()?.message?.take(MAX_AUDIT_DETAIL),
                task.taskId,
            )
            callbacks.report(
                SetupFailure(
                    "TASK_PROGRESS_NOT_SAVED",
                    "The provisioned task progress could not be saved: " +
                        persistResult.exceptionOrNull()?.message,
                ),
            )
            callbacks.recompute()
            return
        }
        callbacks.audit(
            LedgerCategory.LIFECYCLE,
            "task_provisioned",
            "Task provisioned",
            AuditEntry.ACTOR_SYSTEM,
            "branch=${task.branch} base=${task.baseCommitSha} contractDigest=${task.contractDigest}",
            task.taskId,
        )
        callbacks.updateState(
            callbacks.currentState().copy(
                provisioned = task,
                published = published,
                notice = SetupNotice.TASK_PROVISIONED,
                busy = false,
                provisionedTaskIdToOpen = task.taskId,
            ),
        )
        callbacks.refreshLists()
        callbacks.recompute()
    }

    private suspend fun persistNewlyProvisioned(
        task: ProvisionedTask,
        taskState: TaskState,
        frozenContractJson: String,
        uploadedBy: String,
    ): Result<ProvisionedTaskRecord> {
        val repo = provisionedTaskRepository
            ?: return Result.success(
                ProvisionedTaskRecord(
                    taskId = task.taskId,
                    provisioned = task,
                    taskState = taskState,
                    frozenContractJson = frozenContractJson,
                ),
            )
        return runCatching {
            repo.create(
                record = ProvisionedTaskRecord(
                    taskId = task.taskId,
                    recordVersion = 1L,
                    phase = PilotTaskPhase.ACTIVE,
                    provisioned = task,
                    taskState = taskState,
                    frozenContractJson = frozenContractJson,
                    uploadedBy = uploadedBy,
                ),
                eventKind = "task_provisioned",
                eventDetail = "Provisioned branch ${task.branch}",
            )
        }
    }

    private companion object {
        const val MAX_AUDIT_DETAIL: Int = 300
    }
}
