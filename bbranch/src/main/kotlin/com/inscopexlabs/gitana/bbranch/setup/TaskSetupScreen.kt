package com.inscopexlabs.gitana.bbranch.setup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchInputMethod
import com.inscopexlabs.gitana.bbranch.setup.steps.CapabilitiesStep
import com.inscopexlabs.gitana.bbranch.setup.steps.DeliverablesStep
import com.inscopexlabs.gitana.bbranch.setup.steps.RepositoryStep
import com.inscopexlabs.gitana.bbranch.setup.steps.ReviewStep
import com.inscopexlabs.gitana.bbranch.setup.steps.TaskStep

/**
 * The screen of the guided setup.
 *
 * The screen draws the five steps of the wizard and dispatches the operator actions. It
 * holds no state of its own; the ViewModel owns the draft and the problems of the draft.
 *
 * Standard 1, Stage 2: the state is collected with [collectAsStateWithLifecycle], the
 * loading, empty, error and success states are all rendered, and every operator action is
 * dispatched as a call on the ViewModel.
 * Standard 1, Stage 3: the problems of the contract are shown on the step that owns them,
 * and every failure is shown with its plain message.
 */
@Composable
fun TaskSetupScreen(
    viewModel: TaskSetupViewModel,
    draftId: String? = null,
    modifier: Modifier = Modifier,
    onFinished: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val token by viewModel.token.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) {
            return@rememberLauncherForActivityResult
        }
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (text != null) {
            viewModel.onDeliveryTextChanged(text)
        }
    }
    val patchFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) {
            return@rememberLauncherForActivityResult
        }
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (text != null) {
            viewModel.onPatchTextChanged(text, PatchInputMethod.FILE_PICKER)
        }
    }

    LaunchedEffect(draftId) {
        viewModel.start(draftId)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("bbranch_setup_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.bbranch_setup_title),
            style = MaterialTheme.typography.headlineSmall,
        )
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
                    published = state.published,
                    contractPreview = state.contractPreview,
                    busy = state.busy,
                    provisioned = state.provisioned,
                    taskState = state.taskState,
                    attestation = state.attestation,
                    commitSha = state.commitSha,
                    archiveVerification = state.archiveVerification,
                    deliveryText = state.deliveryText,
                    deliveryOutcome = state.deliveryOutcome,
                    correctionPrompt = state.correctionPrompt,
                    onViewContract = viewModel::viewContract,
                    onHideContract = viewModel::hideContract,
                    onPublish = viewModel::publish,
                    onProvision = viewModel::provision,
                    onCopyInstructions = viewModel::copyInstructions,
                    onShareInstructions = viewModel::shareInstructions,
                    onMarkAgentStarted = viewModel::markAgentStarted,
                    onOpenBranch = { url -> openUrl(context, url) },
                    onDeliveryTextChanged = viewModel::onDeliveryTextChanged,
                    onPasteFromClipboard = viewModel::pasteFromClipboard,
                    onChooseFile = { filePicker.launch("text/*") },
                    onValidateDelivery = viewModel::validateDelivery,
                    onBuildCorrectionPrompt = viewModel::buildCorrectionPrompt,
                    onClearDelivery = viewModel::clearDelivery,
                    onCommitDelivery = viewModel::commitDelivery,
                    onCollectDelivery = viewModel::collectDelivery,
                    onDeleteBranch = viewModel::deleteTaskBranch,
                    onRefreshTierA = viewModel::refreshTierA,
                    activeTransport = viewModel.activeDeliveryTransport(contract),
                    patchText = state.patchText,
                    patchInputMethod = state.patchInputMethod,
                    admittedPatch = state.admittedPatch,
                    patchRejections = state.patchRejections,
                    patchAuditEvents = state.patchAuditEvents,
                    onTransportSelected = viewModel::onTransportSelected,
                    onPatchTextChanged = viewModel::onPatchTextChanged,
                    onPastePatch = viewModel::pastePatchFromClipboard,
                    onChoosePatchFile = { patchFilePicker.launch("*/*") },
                    onValidatePatch = viewModel::validatePatch,
                    onClearPatch = viewModel::clearPatch,
                    onApplyPatch = viewModel::applyPatch,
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
                    modifier = Modifier.testTag("bbranch_setup_back"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_back))
                }
            }
            if (state.step.next() != null) {
                Button(
                    onClick = viewModel::next,
                    modifier = Modifier.testTag("bbranch_setup_next"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_next))
                }
            } else {
                Button(
                    onClick = onFinished,
                    modifier = Modifier.testTag("bbranch_setup_finish"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_finish))
                }
            }
        }
    }
}

/**
 * The string resource of the name of the step.
 */
private fun stepString(step: SetupStep): Int = when (step) {
    SetupStep.REPOSITORY -> R.string.bbranch_setup_step_repository
    SetupStep.TASK -> R.string.bbranch_setup_step_task
    SetupStep.DELIVERABLES -> R.string.bbranch_setup_step_deliverables
    SetupStep.CAPABILITIES -> R.string.bbranch_setup_step_capabilities
    SetupStep.REVIEW -> R.string.bbranch_setup_step_review
}

/**
 * The name of the step, as the operator sees it.
 */
@Composable
private fun stepName(step: SetupStep): String = stringResource(stepString(step))

/**
 * The message of the last successful operation.
 */
@Composable
private fun noticeText(notice: SetupNotice): String = when (notice) {
    SetupNotice.DRAFT_SAVED -> stringResource(R.string.bbranch_setup_notice_draft_saved)
    SetupNotice.CONNECTION_CHECKED -> stringResource(R.string.bbranch_setup_notice_connection)
    SetupNotice.TEMPLATE_APPLIED -> stringResource(R.string.bbranch_setup_notice_template)
    SetupNotice.TEMPLATE_SAVED -> stringResource(R.string.bbranch_setup_notice_template_saved)
    SetupNotice.CONTRACT_PUBLISHED -> stringResource(R.string.bbranch_setup_notice_contract)
    SetupNotice.TASK_PROVISIONED -> stringResource(R.string.bbranch_setup_notice_task_provisioned)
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
}

/** Opens the address of the branch on the provider. */
private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
