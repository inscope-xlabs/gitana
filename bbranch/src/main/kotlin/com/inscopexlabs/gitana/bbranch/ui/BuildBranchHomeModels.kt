package com.inscopexlabs.gitana.bbranch.ui

import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.setup.SetupStep

/** Feedback notice for explicit credential persistence actions on the Build Branch screen. */
enum class BuildBranchCredentialNotice {
    /** The active GitHub token was encrypted and persisted on the device. */
    TOKEN_SAVED,

    /** The saved GitHub token and its Keystore key were deleted from the device. */
    TOKEN_REMOVED,
}

/** Whether a home screen entry opens the setup wizard, a provisioned task workspace, a dossier operator screen, or a legacy task. */
enum class HomeTaskKind {
    DRAFT,
    PROVISIONED,
    LEGACY,
    DOSSIER,
}

/**
 * Unified home screen item representing a local setup draft (including a published draft
 * that was never provisioned) or a durable task across both profiles.
 */
data class HomeTaskItem(
    val id: String,
    val title: String,
    val repository: String,
    val statusLabel: TaskStatusLabel,
    val kind: HomeTaskKind,
    val updatedAtMillis: Long,
    val step: SetupStep? = null,
    val profile: TaskProfile = TaskProfile.SINGLE_BRANCH,
    val phase: TaskPhase = TaskPhase.DRAFT,
    val attemptStates: Set<AttemptState> = emptySet(),
    val attentionReasons: List<String> = emptyList(),
    val archived: Boolean = false,
    val canToggleArchive: Boolean = false,
)
