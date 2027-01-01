package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.RepositoryAccess
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.TaskUpdateRefusal

/**
 * What the last successful operation of the setup or task workspace did.
 */
enum class SetupNotice {

    /** The draft was saved. */
    DRAFT_SAVED,

    /** The connection to the repository was checked. */
    CONNECTION_CHECKED,

    /** The template was applied to the draft. */
    TEMPLATE_APPLIED,

    /** The template was saved by the operator. */
    TEMPLATE_SAVED,

    /** The contract was published and frozen. */
    CONTRACT_PUBLISHED,

    /** The task branch was provisioned from the frozen contract. */
    TASK_PROVISIONED,

    /** The provisioned task was updated with a new contract revision and voiding handoff. */
    TASK_UPDATED,

    /** The agent instructions were copied to the clipboard. */
    INSTRUCTIONS_COPIED,

    /** The agent instructions were handed to another application. */
    INSTRUCTIONS_SHARED,

    /** The agent confirmed that it started. */
    AGENT_STARTED,

    /** The delivery was committed to the branch. */
    DELIVERY_COMMITTED,

    /** The collected files were verified on the device. */
    ARCHIVE_VERIFIED,

    /** The collected files could not be verified. */
    ARCHIVE_NOT_VERIFIED,

    /** The task branch was deleted and the files stay on the device. */
    BRANCH_DELETED,

    /** The changes of a tier A agent passed the policy. */
    TIER_A_ACCEPTED,

    /** The changes of a tier A agent broke the policy. */
    TIER_A_REFUSED,

    /** A patch passed Phase A non-mutating admission and awaits operator confirmation. */
    PATCH_ADMITTED,

    /** An authorized patch was atomically committed and verified on the task branch. */
    PATCH_APPLIED,

    /** The GitHub token was encrypted and saved on the device. */
    TOKEN_SAVED,

    /** The saved GitHub token and its Keystore key were removed from the device. */
    TOKEN_REMOVED,

    /** The task was exported as a package JSON to the clipboard. */
    TASK_EXPORTED_COPIED,

    /** The task was exported as a package JSON via the share sheet. */
    TASK_EXPORTED_SHARED,
}

/**
 * The failure of an operation of the setup or task workspace.
 *
 * @property code the stable code of the failure.
 * @property message what went wrong, in plain language.
 * @property retryable true when repeating the operation is safe.
 */
data class SetupFailure(
    val code: String,
    val message: String,
    val retryable: Boolean = true,
)

/**
 * Everything the setup wizard draws.
 */
data class TaskSetupUiState(
    val step: SetupStep = SetupStep.REPOSITORY,
    val draft: TaskSetupDraft = TaskSetupDraft(id = ""),
    val issues: List<SetupIssue> = emptyList(),
    val drafts: List<DraftSummary> = emptyList(),
    val templates: List<TaskTemplate> = emptyList(),
    val repositoryHistory: List<RepositoryHistoryEntry> = emptyList(),
    val repositoryHistoryStatus: RepositoryHistoryStatus = RepositoryHistoryStatus.EMPTY,
    val repositoryHistoryErrorMessage: String? = null,
    val credentialStatus: CredentialStatus = CredentialStatus.NO_SAVED_TOKEN,
    val credentialStatusMessage: String? = null,
    val hasSavedToken: Boolean = false,
    val hasUnsavedTokenInput: Boolean = false,
    val access: RepositoryAccess? = null,
    val busy: Boolean = false,
    val notice: SetupNotice? = null,
    val failure: SetupFailure? = null,
    val contractPreview: String? = null,
    val published: PublishedContract? = null,
    val provisioned: ProvisionedTask? = null,
    val uploadedBy: String = "",
    val loaded: Boolean = false,
    val taskPhase: String = PilotTaskPhase.DRAFT,
    val taskStatusLabel: TaskStatusLabel = TaskStatusLabel.DRAFT,
    val provisionedTaskIdToOpen: String? = null,
    val editingTaskId: String? = null,
    val editingBaseSha: String = "",
    val editingBranch: String = "",
    val editingBranchHeadSha: String = "",
    val updateRefusal: TaskUpdateRefusal? = null,
) {
    val isEditingProvisioned: Boolean
        get() = editingTaskId != null
}

internal data class RepositoryHistorySnapshot(
    val entries: List<RepositoryHistoryEntry>,
    val status: RepositoryHistoryStatus,
    val errorMessage: String?,
)
