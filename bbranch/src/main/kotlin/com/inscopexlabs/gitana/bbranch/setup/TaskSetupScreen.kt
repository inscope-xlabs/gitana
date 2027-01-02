package com.inscopexlabs.gitana.bbranch.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.setup.steps.CapabilitiesStep
import com.inscopexlabs.gitana.bbranch.setup.steps.DeliverablesStep
import com.inscopexlabs.gitana.bbranch.setup.steps.RepositoryStep
import com.inscopexlabs.gitana.bbranch.setup.steps.ReviewStep
import com.inscopexlabs.gitana.bbranch.setup.steps.TaskStep

/**
 * The screen of the guided setup.
 *
 * The screen draws the five steps of the wizard and dispatches the operator actions. On step 5
 * (Review), the single primary action is Provision task, which freezes the contract, provisions
 * the branch, persists the provisioned task, and notifies [onProvisioned].
 */
@Composable
fun TaskSetupScreen(
    viewModel: TaskSetupViewModel,
    draftId: String? = null,
    editTaskId: String? = null,
    modifier: Modifier = Modifier,
    onClose: () -> Unit = {},
    onProvisioned: (String) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val token by viewModel.token.collectAsStateWithLifecycle()
    var discardDialogVisible by remember { mutableStateOf(false) }

    LaunchedEffect(draftId, editTaskId) {
        viewModel.start(draftId = draftId, editTaskId = editTaskId)
    }

    LaunchedEffect(state.provisionedTaskIdToOpen) {
        val taskId = state.provisionedTaskIdToOpen ?: return@LaunchedEffect
        viewModel.consumeProvisionedTaskToOpen()
        onProvisioned(taskId)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("bbranch_setup_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        if (state.isEditingProvisioned) {
                            R.string.bbranch_edit_task_title
                        } else {
                            R.string.bbranch_setup_title
                        },
                    ),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { viewModel.closeAndKeepDraft(onClose) },
                    enabled = !state.busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_setup_close"),
                ) {
                    Text(stringResource(R.string.bbranch_close))
                }
            }
            if (state.loaded && state.draft.id.isNotBlank() && state.provisioned == null && !state.isEditingProvisioned) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = { discardDialogVisible = true },
                        enabled = !state.busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_setup_discard"),
                    ) {
                        Text(
                            text = stringResource(R.string.bbranch_setup_discard),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
        Text(
            text = stringResource(
                R.string.bbranch_setup_progress,
                state.step.ordinal + 1,
                SetupStep.entries.size,
                stepName(state.step),
            ),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("bbranch_setup_progress"),
        )
        LinearProgressIndicator(
            progress = { (state.step.ordinal + 1).toFloat() / SetupStep.entries.size },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bbranch_setup_progress_bar"),
        )
        if (state.busy) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_busy"),
            )
        }

        state.notice?.let { notice ->
            Text(
                text = noticeText(notice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("bbranch_setup_notice"),
            )
        }
        state.failure?.let { failure ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_failure"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.bbranch_setup_failure_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    text = failure.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    text = failure.code,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.updateRefusal != null) {
                    OutlinedButton(
                        onClick = viewModel::copyAsNewTask,
                        enabled = !state.busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_setup_copy_as_new"),
                    ) {
                        Text(stringResource(R.string.bbranch_setup_copy_as_new))
                    }
                }
            }
        }

        when (state.step) {
            SetupStep.REPOSITORY -> RepositoryStep(
                draft = state.draft,
                token = token,
                access = state.access,
                busy = state.busy,
                issues = TaskSetupValidation.issuesIn(state.issues, SetupStep.REPOSITORY),
                history = state.repositoryHistory,
                historyStatus = state.repositoryHistoryStatus,
                historyErrorMessage = state.repositoryHistoryErrorMessage,
                credentialStatus = state.credentialStatus,
                credentialStatusMessage = state.credentialStatusMessage,
                hasSavedToken = state.hasSavedToken,
                hasUnsavedTokenInput = state.hasUnsavedTokenInput,
                onSelectHistory = viewModel::onRepositorySelected,
                onDeleteHistory = viewModel::onHistoryEntryDeleted,
                onReloadHistory = viewModel::reloadHistory,
                onRepositoryChanged = viewModel::onRepositoryChanged,
                onTokenChanged = viewModel::onTokenChanged,
                onSaveToken = viewModel::saveToken,
                onForgetSavedToken = viewModel::forgetSavedToken,
                onTestConnection = viewModel::testConnection,
                repositoryReadOnly = state.isEditingProvisioned,
            )

            SetupStep.TASK -> TaskStep(
                draft = state.draft,
                templates = state.templates + TaskTemplates.builtIn,
                drafts = state.drafts,
                issues = TaskSetupValidation.issuesIn(state.issues, SetupStep.TASK),
                onTitleChanged = viewModel::onTitleChanged,
                onObjectiveChanged = viewModel::onObjectiveChanged,
                onDescriptionChanged = viewModel::onDescriptionChanged,
                onTemplateApplied = viewModel::applyTemplate,
                onCopyFromDraft = viewModel::copyFromDraft,
                onCriterionAdded = viewModel::onSuccessCriterionAdded,
                onCriterionChanged = viewModel::onSuccessCriterionChanged,
                onCriterionRemoved = viewModel::onSuccessCriterionRemoved,
                onInputAdded = viewModel::onInputAdded,
                onInputRemoved = viewModel::onInputRemoved,
                onSaveAsTemplate = viewModel::saveAsTemplate,
                onSaveAsServiceType = viewModel::saveAsServiceType,
            )

            SetupStep.DELIVERABLES -> DeliverablesStep(
                deliverables = state.draft.deliverables,
                issues = TaskSetupValidation.issuesIn(state.issues, SetupStep.DELIVERABLES),
                onPathChanged = viewModel::onDeliverablePathChanged,
                onRequiredChanged = viewModel::onDeliverableRequiredChanged,
                onDescriptionChanged = viewModel::onDeliverableDescriptionChanged,
                onMediaTypeChanged = viewModel::onDeliverableMediaTypeChanged,
                onValidatorChanged = viewModel::onDeliverableValidatorChanged,
                onMaxBytesChanged = viewModel::onDeliverableMaxBytesChanged,
                onRemoved = viewModel::onDeliverableRemoved,
                onDuplicated = viewModel::onDeliverableDuplicated,
                onMoved = viewModel::onDeliverableMoved,
                onAdded = viewModel::onDeliverableAdded,
                onBulkAdded = viewModel::onDeliverablesBulkAdded,
            )

            SetupStep.CAPABILITIES -> CapabilitiesStep(
                draft = state.draft,
                issues = TaskSetupValidation.issuesIn(state.issues, SetupStep.CAPABILITIES),
                onCapabilityChanged = viewModel::onCapabilityChanged,
                onAdvancedToggled = viewModel::onAdvancedToggled,
                onDurationChanged = viewModel::onExecutionDurationChanged,
                onMaxAttemptsChanged = viewModel::onMaxAttemptsChanged,
                onTransportAllowedChanged = viewModel::onTransportAllowedChanged,
                onTransportPreferredChanged = viewModel::onTransportPreferredChanged,
                onTransportFallbackChanged = viewModel::onTransportFallbackChanged,
                onApprovedPathsChanged = viewModel::onApprovedWritePathsChanged,
                onDeniedPathsChanged = viewModel::onDeniedPathsChanged,
            )

            SetupStep.REVIEW -> {
                val contract = viewModel.currentContract()
                ReviewStep(
                    draft = state.draft,
                    contract = contract,
                    issues = TaskSetupValidation.issuesIn(state.issues, SetupStep.REVIEW),
                    contractPreview = state.contractPreview,
                    onViewContract = viewModel::viewContract,
                    onHideContract = viewModel::hideContract,
                    onCopyReview = viewModel::copyReviewSummary,
                    onCopyContract = viewModel::copyContract,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.step.previous() != null) {
                OutlinedButton(
                    onClick = viewModel::back,
                    enabled = !state.busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_setup_back"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_back))
                }
            }
            if (state.step.next() != null) {
                Button(
                    onClick = viewModel::next,
                    enabled = !state.busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_setup_next"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_next))
                }
            } else if (state.isEditingProvisioned) {
                Button(
                    onClick = viewModel::updateTask,
                    enabled = !state.busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_setup_update_button"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_update))
                }
            } else {
                Button(
                    onClick = viewModel::provision,
                    enabled = !state.busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_setup_provision_button"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_provision))
                }
            }
        }
    }

    if (discardDialogVisible) {
        val draftTitle = state.draft.title.trim().ifEmpty { stringResource(R.string.bbranch_home_untitled) }
        AlertDialog(
            onDismissRequest = { discardDialogVisible = false },
            modifier = Modifier.testTag("bbranch_discard_draft_dialog"),
            title = { Text(stringResource(R.string.bbranch_discard_draft_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.bbranch_discard_draft_body,
                        draftTitle,
                    ),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        discardDialogVisible = false
                        viewModel.discardDraftAndClose(onClose)
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_discard_draft_confirm"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_discard))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { discardDialogVisible = false },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_discard_draft_cancel"),
                ) {
                    Text(stringResource(R.string.bbranch_cancel))
                }
            },
        )
    }
}

private fun stepString(step: SetupStep): Int = when (step) {
    SetupStep.REPOSITORY -> R.string.bbranch_setup_step_repository
    SetupStep.TASK -> R.string.bbranch_setup_step_task
    SetupStep.DELIVERABLES -> R.string.bbranch_setup_step_deliverables
    SetupStep.CAPABILITIES -> R.string.bbranch_setup_step_capabilities
    SetupStep.REVIEW -> R.string.bbranch_setup_step_review
}

@Composable
private fun stepName(step: SetupStep): String = stringResource(stepString(step))

@Composable
private fun noticeText(notice: SetupNotice): String = when (notice) {
    SetupNotice.DRAFT_SAVED -> stringResource(R.string.bbranch_setup_notice_draft_saved)
    SetupNotice.CONNECTION_CHECKED -> stringResource(R.string.bbranch_setup_notice_connection)
    SetupNotice.TEMPLATE_APPLIED -> stringResource(R.string.bbranch_setup_notice_template)
    SetupNotice.TEMPLATE_SAVED -> stringResource(R.string.bbranch_setup_notice_template_saved)
    SetupNotice.CONTRACT_PUBLISHED -> stringResource(R.string.bbranch_setup_notice_contract)
    SetupNotice.TASK_PROVISIONED -> stringResource(R.string.bbranch_setup_notice_task_provisioned)
    SetupNotice.TASK_UPDATED -> stringResource(R.string.bbranch_setup_notice_task_updated)
    SetupNotice.INSTRUCTIONS_COPIED -> stringResource(R.string.bbranch_setup_notice_instructions_copied)
    SetupNotice.INSTRUCTIONS_SHARED -> stringResource(R.string.bbranch_setup_notice_instructions_shared)
    SetupNotice.AGENT_STARTED -> stringResource(R.string.bbranch_setup_notice_agent_started)
    SetupNotice.DELIVERY_COMMITTED -> stringResource(R.string.bbranch_setup_notice_delivery_committed)
    SetupNotice.ARCHIVE_VERIFIED -> stringResource(R.string.bbranch_setup_notice_archive_verified)
    SetupNotice.ARCHIVE_NOT_VERIFIED -> stringResource(R.string.bbranch_setup_notice_archive_not_verified)
    SetupNotice.BRANCH_DELETED -> stringResource(R.string.bbranch_setup_notice_branch_deleted)
    SetupNotice.TIER_A_ACCEPTED -> stringResource(R.string.bbranch_setup_notice_tier_a_accepted)
    SetupNotice.TIER_A_REFUSED -> stringResource(R.string.bbranch_setup_notice_tier_a_refused)
    SetupNotice.PATCH_ADMITTED -> stringResource(R.string.bbranch_setup_notice_patch_admitted)
    SetupNotice.PATCH_APPLIED -> stringResource(R.string.bbranch_setup_notice_patch_applied)
    SetupNotice.TOKEN_SAVED -> stringResource(R.string.bbranch_credential_notice_saved)
    SetupNotice.TOKEN_REMOVED -> stringResource(R.string.bbranch_credential_notice_removed)
    SetupNotice.TASK_EXPORTED_COPIED -> stringResource(R.string.bbranch_export_notice_copied)
    SetupNotice.TASK_EXPORTED_SHARED -> stringResource(R.string.bbranch_export_notice_shared)
}
