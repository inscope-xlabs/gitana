package com.inscopexlabs.gitana.bbranch.ui.workspace

import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialRecoveryState
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialResumeReport
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile

/**
 * The nine workspace sections defined by specification §10.3.
 *
 * Sections that do not apply to a given [TaskProfile] are hidden via [visibleWorkspaceSections].
 */
enum class WorkspaceSection(val wireName: String) {
    OVERVIEW("overview"),
    CONTRACT("contract"),
    EXECUTION("execution"),
    BRANCHES("branches"),
    ARTIFACTS("artifacts"),
    VALIDATION("validation"),
    DELIVERY("delivery"),
    HISTORY("history"),
    ACTIONS("actions"),
}

/**
 * Returns the §10.3 workspace sections applicable to [profile].
 *
 * `ARTIFACTS` is local verified-archive collection for `single_branch` tasks and is hidden for
 * `dossier` tasks, whose work lives on response/task branches and delivery PRs.
 */
fun visibleWorkspaceSections(profile: TaskProfile): List<WorkspaceSection> = when (profile) {
    TaskProfile.SINGLE_BRANCH -> WorkspaceSection.entries
    TaskProfile.DOSSIER -> WorkspaceSection.entries.filter { it != WorkspaceSection.ARTIFACTS }
}

/**
 * Distinguishes the initiator/kind of every action surfaced in the workspace (UI-4).
 */
enum class ActionOrigin(val wireName: String) {
    AUTOMATIC("automatic"),
    OPERATOR("operator"),
    WORKER("worker"),
    RECOVERY("recovery"),
}

/**
 * Command identity envelope attached to every workspace action (UI-1, UI-2).
 *
 * @property taskId stable task identifier this command targets.
 * @property expectedRecordVersion optimistic-concurrency `record_version` when loaded from the boundary.
 * @property attemptId optional attempt/response identifier targeted by the command.
 */
data class WorkspaceCommandMeta(
    val taskId: String,
    val expectedRecordVersion: Long? = null,
    val attemptId: String? = null,
)

/**
 * Token-readiness banner state listing every task waiting on a credential (UI-7).
 */
data class TokenWaitingBannerState(
    val state: CredentialRecoveryState,
    val waitingTaskIds: List<String>,
) {
    val isVisible: Boolean
        get() = waitingTaskIds.isNotEmpty() && state in TOKEN_BLOCKED_STATES

    companion object {
        private val TOKEN_BLOCKED_STATES: Set<CredentialRecoveryState> = setOf(
            CredentialRecoveryState.NO_TOKEN,
            CredentialRecoveryState.TOKEN_UNREADABLE,
            CredentialRecoveryState.TOKEN_REJECTED,
            CredentialRecoveryState.MISSING_REPOSITORY_ACCESS,
        )

        /**
         * Derives a [TokenWaitingBannerState] from a [CredentialResumeReport].
         *
         * When [taskIdFilter] is supplied, the banner stays visible only if that task is waiting
         * (while still naming all waiting tasks so the operator sees full scope).
         */
        fun fromReport(
            report: CredentialResumeReport?,
            taskIdFilter: String? = null,
        ): TokenWaitingBannerState? {
            if (report == null) return null
            val tokenParked = report.parkedTasks.filter { it.state in TOKEN_BLOCKED_STATES }
            if (tokenParked.isEmpty()) return null
            if (taskIdFilter != null && tokenParked.none { it.taskId == taskIdFilter }) return null
            val primaryState = if (taskIdFilter != null) {
                tokenParked.firstOrNull { it.taskId == taskIdFilter }?.state ?: report.credentialState
            } else {
                tokenParked.first().state
            }
            return TokenWaitingBannerState(
                state = primaryState,
                waitingTaskIds = tokenParked.map { it.taskId }.distinct().sorted(),
            )
        }
    }
}
