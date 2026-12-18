package com.inscopexlabs.gitana.bbranch.setup.steps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.ui.CopyTextIconButton
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.setup.SetupIssue
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft

/**
 * The fifth step of the wizard: problems list, summary, and View contract.
 *
 * Step navigation provides Back and a single primary action: Provision task, which freezes
 * the contract as BTC 1.3, provisions the branch, persists the task, and opens TaskScreen.
 */
@Composable
fun ReviewStep(
    draft: TaskSetupDraft,
    contract: BuildTaskContract,
    issues: List<SetupIssue>,
    contractPreview: String?,
    onViewContract: () -> Unit,
    onHideContract: () -> Unit,
    onCopyReview: () -> Unit = {},
    onCopyContract: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SetupIssuesList(issues = issues)

        SetupSection(title = stringResource(R.string.bbranch_setup_step_review)) {
            val title = draft.title.ifBlank { contract.task.title }
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_title),
                value = title.ifBlank { "—" },
                modifier = Modifier.testTag("bbranch_setup_review_title"),
            )
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_repository),
                value = draft.repository,
                modifier = Modifier.testTag("bbranch_setup_review_repository"),
            )
            if (draft.description.isNotBlank()) {
                SetupLabelledValue(
                    label = stringResource(R.string.bbranch_setup_review_description),
                    value = draft.description,
                    modifier = Modifier.testTag("bbranch_setup_review_description"),
                )
            }
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_branch),
                value = contract.repository.branch,
                modifier = Modifier.testTag("bbranch_setup_review_branch"),
            )
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_files),
                value = contract.delivery.requiredArtifacts.joinToString("\n") { it.path },
                modifier = Modifier.testTag("bbranch_setup_review_files"),
            )
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_transport),
                value = contract.delivery.transport.preferred +
                    " (" + contract.delivery.transport.allowed.joinToString(", ") + ")",
                modifier = Modifier.testTag("bbranch_setup_review_transport"),
            )
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_criteria),
                value = contract.task.successCriteria.joinToString("\n"),
                modifier = Modifier.testTag("bbranch_setup_review_criteria"),
            )
            SetupLabelledValue(
                label = stringResource(R.string.bbranch_setup_review_inputs),
                value = contract.inputs.joinToString("\n") { it.path },
                modifier = Modifier.testTag("bbranch_setup_review_inputs"),
            )
            Text(
                text = if (contract.policy.protectedActions.isEmpty()) {
                    stringResource(R.string.bbranch_setup_review_protected_none)
                } else {
                    stringResource(
                        R.string.bbranch_setup_review_protected,
                        contract.policy.protectedActions.joinToString(", "),
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("bbranch_setup_review_protected"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = onViewContract,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_setup_view_contract"),
                ) {
                    Text(stringResource(R.string.bbranch_setup_view_contract))
                }
                CopyTextIconButton(
                    onClick = onCopyReview,
                    contentDescription = stringResource(R.string.bbranch_copy_review),
                    testTag = "bbranch_setup_review_copy_icon",
                )
            }
        }
    }

    contractPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = onHideContract,
            modifier = Modifier.testTag("bbranch_setup_contract_dialog"),
            title = { Text(stringResource(R.string.bbranch_setup_contract_preview)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onHideContract) {
                    Text(stringResource(R.string.bbranch_setup_hide_contract))
                }
            },
            dismissButton = {
                CopyTextIconButton(
                    onClick = onCopyContract,
                    contentDescription = stringResource(R.string.bbranch_copy_contract),
                    testTag = "bbranch_setup_contract_copy_icon",
                )
            },
        )
    }
}
