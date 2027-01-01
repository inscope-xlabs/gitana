package com.inscopexlabs.gitana.bbranch.ui

import com.inscopexlabs.gitana.bbranch.application.SetTaskArchivedCommand
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialAwareRecoveryCoordinator
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.TokenDeleteResult
import com.inscopexlabs.gitana.bbranch.github.TokenWriteResult
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportPreparation
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExportPrepareResult
import com.inscopexlabs.gitana.bbranch.setup.TaskPackageExporter
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraftStore

internal data class CredentialActionOutcome(
    val clearToken: Boolean = false,
    val notice: BuildBranchCredentialNotice? = null,
    val error: String? = null,
)

internal data class HomeFeedbackOutcome(
    val notice: String? = null,
    val error: String? = null,
    val pendingExport: TaskPackageExportPreparation? = null,
)

/**
 * Coordinates credential lifecycle persistence, draft discard/export, and task archiving
 * for [BuildBranchViewModel].
 */
internal class BuildBranchHomeActions(
    private val draftStore: TaskSetupDraftStore,
    private val credentialPersistence: CredentialPersistence,
    private val tokenSource: GitHubTokenSource,
    private val transitionBoundary: TaskTransitionBoundary?,
    private val credentialRecovery: CredentialAwareRecoveryCoordinator?,
    private val clipboard: BuildBranchClipboard,
    private val share: BuildBranchShare?,
) {

    suspend fun saveToken(): CredentialActionOutcome =
        when (val result = credentialPersistence.saveCurrent()) {
            is TokenWriteResult.Saved -> {
                credentialRecovery?.resumePendingWork()
                CredentialActionOutcome(
                    clearToken = true,
                    notice = BuildBranchCredentialNotice.TOKEN_SAVED,
                )
            }
            is TokenWriteResult.Failed -> CredentialActionOutcome(error = result.message)
        }

    suspend fun forgetSavedToken(): CredentialActionOutcome =
        when (val result = credentialPersistence.forget()) {
            is TokenDeleteResult.Deleted -> {
                tokenSource.setToken("")
                CredentialActionOutcome(
                    clearToken = true,
                    notice = BuildBranchCredentialNotice.TOKEN_REMOVED,
                )
            }
            is TokenDeleteResult.Failed -> CredentialActionOutcome(error = result.message)
        }

    suspend fun discardDraft(draftId: String): String? =
        runCatching { draftStore.delete(draftId) }
            .exceptionOrNull()
            ?.let { it.message ?: "The draft could not be discarded." }

    suspend fun setTaskArchived(taskId: String, archived: Boolean): HomeFeedbackOutcome {
        val boundary = transitionBoundary
            ?: return HomeFeedbackOutcome(error = "Archive is unavailable without a task transition boundary.")
        val snapshot = runCatching { boundary.getSnapshot(taskId) }.getOrNull()
            ?: return HomeFeedbackOutcome(error = "The task could not be found.")
        return when (
            val result = boundary.setArchived(
                SetTaskArchivedCommand(
                    taskId = taskId,
                    expectedRecordVersion = snapshot.recordVersion,
                    archived = archived,
                    actor = TransitionActor.OPERATOR,
                    reason = if (archived) "Archived from operator dashboard" else "Restored from operator dashboard",
                ),
            )
        ) {
            is TransitionResult.Applied -> HomeFeedbackOutcome(
                notice = if (archived) {
                    "Task archived. Nothing was deleted; view it under Archived."
                } else {
                    "Task restored from Archived."
                },
            )
            is TransitionResult.Rejected -> HomeFeedbackOutcome(error = result.error.message)
        }
    }

    suspend fun prepareDraftExport(draftId: String): HomeFeedbackOutcome {
        val draft = runCatching { draftStore.load(draftId) }.getOrNull()
            ?: return HomeFeedbackOutcome(error = "The draft could not be loaded for export.")
        return when (val prepared = TaskPackageExporter.fromDraft(draft)) {
            is TaskPackageExportPrepareResult.Refused -> HomeFeedbackOutcome(error = prepared.reason)
            is TaskPackageExportPrepareResult.Ready -> HomeFeedbackOutcome(pendingExport = prepared.preparation)
        }
    }

    fun copyDraftExport(pending: TaskPackageExportPreparation): HomeFeedbackOutcome =
        if (clipboard.copy(pending.renderedJson)) {
            HomeFeedbackOutcome(notice = "Task package copied to the clipboard.")
        } else {
            HomeFeedbackOutcome(error = "The task package could not be copied to the clipboard.")
        }

    fun shareDraftExport(pending: TaskPackageExportPreparation): HomeFeedbackOutcome =
        if (share != null && share.share(pending.title, pending.renderedJson)) {
            HomeFeedbackOutcome(notice = "Task package shared.")
        } else {
            HomeFeedbackOutcome(error = "The task package could not be shared.")
        }
}
