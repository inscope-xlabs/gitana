package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.StagedPatchFileSummary
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleSnapshot
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveResult
import com.inscopexlabs.gitana.bbranch.delivery.ArchiveVerification
import com.inscopexlabs.gitana.bbranch.delivery.Attestation
import com.inscopexlabs.gitana.bbranch.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.delivery.patch.AdmittedPatchSet
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAuditEvent
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchMetadata
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchRejection
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.rorg.HandoffAccessResult
import com.inscopexlabs.gitana.bbranch.setup.SetupFailure
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportPreparation
import com.inscopexlabs.gitana.bbranch.state.TaskState
import com.inscopexlabs.gitana.bbranch.ui.workspace.TokenWaitingBannerState
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceCommandMeta
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceSection

/**
 * The three tabs of [TaskScreen].
 */
enum class TaskTab {
    HANDOFF,
    DELIVERY,
    DETAILS,
}

/**
 * The single primary action highlighted in the [TaskScreen] header for the task's current state.
 */
enum class TaskPrimaryAction {
    COPY_HANDOFF,
    CHECK_DELIVERY,
    COMMIT,
    COLLECT_FILES,
}

/**
 * UI state of a single provisioned task on [TaskScreen].
 *
 * Driven strictly by [taskId] from [com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository]
 * and the stored frozen contract — never from any setup wizard draft.
 */
data class TaskUiState(
    val taskId: String = "",
    val loaded: Boolean = false,
    val notFound: Boolean = false,
    val busy: Boolean = false,
    val provisioned: ProvisionedTask? = null,
    val contract: BuildTaskContract? = null,
    val frozenContractJson: String? = null,
    val contractPreview: String? = null,
    val selectedTab: TaskTab = TaskTab.HANDOFF,
    val selectedSection: WorkspaceSection? = null,
    val lifecycleSnapshot: TaskLifecycleSnapshot? = null,
    val lastCommandMeta: WorkspaceCommandMeta? = null,
    val tokenWaiting: TokenWaitingBannerState? = null,
    val deliveryText: String = "",
    val deliveryOutcome: DeliveryOutcome? = null,
    val correctionPrompt: String? = null,
    val taskState: TaskState = TaskState(),
    val attestation: Attestation? = null,
    val archive: ArchiveResult? = null,
    val archiveVerification: ArchiveVerification? = null,
    val commitSha: String = "",
    val uploadedBy: String = "",
    val selectedTransport: String? = null,
    val patchText: String = "",
    val patchInputMethod: PatchInputMethod = PatchInputMethod.PASTE,
    val patchAttempt: Int = 0,
    val admittedPatch: AdmittedPatchSet? = null,
    val lastPatchMetadata: PatchMetadata? = null,
    val patchRejections: List<PatchRejection> = emptyList(),
    val patchAuditEvents: List<PatchAuditEvent> = emptyList(),
    val persistedStagedPatchFiles: List<StagedPatchFileSummary> = emptyList(),
    val recordVersion: Long? = null,
    val taskPhase: String = PilotTaskPhase.ACTIVE,
    val taskStatusLabel: TaskStatusLabel = TaskStatusLabel.PROVISIONED,
    val primaryAction: TaskPrimaryAction? = null,
    val pendingExport: TaskPackageExportPreparation? = null,
    /** Set when a delete was asked for and the work of the branch is not known to be merged. */
    val unmergedDelete: UnmergedDelete? = null,
    val notice: SetupNotice? = null,
    val failure: SetupFailure? = null,
    /** True when the host can add read-only repository access to the handoff. */
    val accessAvailable: Boolean = false,
    val includeAccess: Boolean = true,
    /** What happened to access at the last copy or share. */
    val accessResult: HandoffAccessResult? = null,
)

/** Why deleting the task branch needs a second confirmation. */
enum class UnmergedDelete {
    /** No merged pull request holds the latest commit of the branch. */
    NOT_MERGED,

    /** The provider could not say whether the work was merged. */
    NOT_CHECKED,
}
