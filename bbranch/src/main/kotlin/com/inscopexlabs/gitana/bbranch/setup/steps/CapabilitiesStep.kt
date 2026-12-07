package com.inscopexlabs.gitana.bbranch.setup.steps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.setup.AgentCapability
import com.inscopexlabs.gitana.bbranch.setup.SetupIssue
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft

/**
 * The fourth step of the wizard: what the agent of the operator is able to do.
 *
 * The question is asked in plain language, and the answer decides how the output may
 * arrive. The raw settings sit behind the advanced disclosure, so that the operator does
 * not have to know them to set a task up (addendum, stage 2).
 */
@Composable
fun CapabilitiesStep(
    draft: TaskSetupDraft,
    issues: List<SetupIssue>,
    onCapabilityChanged: (AgentCapability) -> Unit,
    onAdvancedToggled: () -> Unit,
    onDurationChanged: (String) -> Unit,
    onMaxAttemptsChanged: (String) -> Unit,
    onTransportAllowedChanged: (String) -> Unit,
    onTransportPreferredChanged: (String) -> Unit,
    onTransportFallbackChanged: (String) -> Unit,
    onApprovedPathsChanged: (String) -> Unit,
    onDeniedPathsChanged: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SetupIssuesList(issues = issues)

        SetupSection(title = stringResource(R.string.bbranch_setup_capability_question)) {
            CapabilityChoice(
                label = stringResource(R.string.bbranch_setup_capability_runs_git),
                tier = stringResource(R.string.bbranch_setup_capability_tier, "A"),
                selected = draft.capability == AgentCapability.RUNS_GIT,
                enabled = true,
                testTag = "bbranch_setup_capability_runs_git",
                onSelected = { onCapabilityChanged(AgentCapability.RUNS_GIT) },
            )
            CapabilityChoice(
                label = stringResource(R.string.bbranch_setup_capability_text_only),
                tier = stringResource(R.string.bbranch_setup_capability_tier, "C"),
                selected = draft.capability == AgentCapability.TEXT_ONLY,
                enabled = true,
                testTag = "bbranch_setup_capability_text_only",
                onSelected = { onCapabilityChanged(AgentCapability.TEXT_ONLY) },
            )
            CapabilityChoice(
                label = stringResource(R.string.bbranch_setup_capability_patch_only),
                tier = stringResource(R.string.bbranch_setup_capability_tier, "C"),
                selected = draft.capability == AgentCapability.PATCH_ONLY,
                enabled = true,
                testTag = "bbranch_setup_capability_patch_only",
                onSelected = { onCapabilityChanged(AgentCapability.PATCH_ONLY) },
            )
            Text(
                text = stringResource(R.string.bbranch_setup_capability_patch_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("bbranch_setup_capability_patch_hint"),
            )
            CapabilityChoice(
                label = stringResource(R.string.bbranch_setup_capability_writes_files),
                tier = stringResource(R.string.bbranch_setup_capability_tier, "B"),
                selected = false,
                enabled = false,
                testTag = "bbranch_setup_capability_writes_files",
                onSelected = {},
            )
            Text(
                text = stringResource(R.string.bbranch_setup_capability_tier_b_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("bbranch_setup_capability_tier_b_hint"),
            )
            CapabilityChoice(
                label = stringResource(R.string.bbranch_setup_capability_unsure),
                tier = stringResource(R.string.bbranch_setup_capability_tier, "A or C"),
                selected = draft.capability == AgentCapability.UNSURE,
                enabled = true,
                testTag = "bbranch_setup_capability_unsure",
                onSelected = { onCapabilityChanged(AgentCapability.UNSURE) },
            )
            Text(
                text = stringResource(R.string.bbranch_setup_capability_unsure_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SetupSection(title = stringResource(R.string.bbranch_setup_delivery_mode)) {
            Text(
                text = stringResource(R.string.bbranch_setup_delivery_outputs_only),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("bbranch_setup_delivery_outputs_only"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = false,
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.testTag("bbranch_setup_delivery_pull_request"),
                )
                Text(
                    text = stringResource(R.string.bbranch_setup_delivery_pull_request) +
                        " — " + stringResource(R.string.bbranch_setup_capability_coming_later),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SetupSection(title = stringResource(R.string.bbranch_setup_advanced)) {
            OutlinedButton(
                onClick = onAdvancedToggled,
                modifier = Modifier.testTag("bbranch_setup_advanced_button"),
            ) {
                Text(stringResource(R.string.bbranch_setup_advanced))
            }
            if (draft.advancedOpen) {
                OutlinedTextField(
                    value = draft.transportAllowed.joinToString("\n"),
                    onValueChange = onTransportAllowedChanged,
                    label = { Text(stringResource(R.string.bbranch_setup_transport_allowed)) },
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_transport_allowed_field"),
                )
                OutlinedTextField(
                    value = draft.transportPreferred,
                    onValueChange = onTransportPreferredChanged,
                    label = { Text(stringResource(R.string.bbranch_setup_transport_preferred)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_transport_preferred_field"),
                )
                OutlinedTextField(
                    value = draft.transportFallbackOrder.joinToString("\n"),
                    onValueChange = onTransportFallbackChanged,
                    label = { Text(stringResource(R.string.bbranch_setup_transport_fallback)) },
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_transport_fallback_field"),
                )
                OutlinedTextField(
                    value = draft.executionMaxDurationSeconds.toString(),
                    onValueChange = onDurationChanged,
                    label = { Text(stringResource(R.string.bbranch_setup_execution_duration)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_duration_field"),
                )
                OutlinedTextField(
                    value = draft.executionMaxAttempts.toString(),
                    onValueChange = onMaxAttemptsChanged,
                    label = { Text(stringResource(R.string.bbranch_setup_execution_attempts)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_attempts_field"),
                )
                OutlinedTextField(
                    value = draft.approvedWritePaths.joinToString("\n"),
                    onValueChange = onApprovedPathsChanged,
                    label = { Text(stringResource(R.string.bbranch_setup_approved_paths)) },
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_approved_paths_field"),
                )
                OutlinedTextField(
                    value = draft.deniedPaths.joinToString("\n"),
                    onValueChange = onDeniedPathsChanged,
                    label = { Text(stringResource(R.string.bbranch_setup_denied_paths)) },
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_denied_paths_field"),
                )
            }
        }
    }
}

/**
 * One answer of the question what the agent can do.
 */
@Composable
private fun CapabilityChoice(
    label: String,
    tier: String,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
    onSelected: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onSelected,
            enabled = enabled,
            modifier = Modifier.testTag(testTag + "_radio"),
        )
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Text(
                text = tier,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
