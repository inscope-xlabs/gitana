package com.inscopexlabs.gitana.bbranch.v31.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31ActionResult
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31ResponseView
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31TaskView
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31UiState
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31ViewModel

/**
 * Operator screens for POC v3.1 sign-off, conflict routing and stale-main rebuild.
 *
 * The screen is a pure projection of [V31ViewModel.state]. Every consequential action goes
 * through the workflow: accept/reject (sign-off), transfer after accept, reject on conflict,
 * deliver, and authorize a rebuild when delivery paused because `main` moved. Nothing is
 * decided in the UI; refusals from the gates stay on screen until dismissed.
 *
 * Addendum coverage:
 * - §6.1 / T1: authenticated operator sign-off bound to the exact response
 * - §6.3 / A17: conflict is recorded and never auto-resolved; operator rejects or routes
 * - §7.2 / V31-OI-12: strict-base pause requires explicit operator-authorized rebuild
 */
@Composable
fun V31OperatorScreen(
    viewModel: V31ViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    var operatorToken by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .testTag("v31_operator_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = stringResource(R.string.v31_operator_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            TextButton(onClick = onBack, modifier = Modifier.testTag("v31_operator_back")) {
                Text(stringResource(R.string.v31_operator_back))
            }
        }

        if (ui.busy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("v31_operator_busy"))
        }

        ui.lastResult?.let { result ->
            ActionResultCard(
                result = result,
                onDismiss = viewModel::dismissResult,
            )
        }

        TaskSummaryCard(task = ui.task, onRefresh = viewModel::refresh)

        OperatorCredentialField(
            token = operatorToken,
            onTokenChanged = { operatorToken = it },
        )

        OutlinedButton(
            onClick = { viewModel.registerOperator(operatorToken) },
            enabled = !ui.busy && operatorToken.isNotBlank(),
            modifier = Modifier.testTag("v31_register_operator_button"),
        ) {
            Text(stringResource(R.string.v31_operator_register))
        }
        Text(
            text = stringResource(R.string.v31_operator_register_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (ui.task.pausedForStaleMain) {
            StaleMainRebuildCard(
                task = ui.task,
                busy = ui.busy,
                operatorToken = operatorToken,
                onAuthorize = { newBaseSha, reason ->
                    viewModel.authorizeRebuild(newBaseSha, operatorToken, reason)
                },
            )
        }

        Text(
            text = stringResource(R.string.v31_operator_responses_heading),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        if (ui.task.responses.isEmpty()) {
            Text(
                text = stringResource(R.string.v31_operator_no_responses),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            ui.task.responses.forEach { response ->
                ResponseActionCard(
                    response = response,
                    busy = ui.busy,
                    operatorToken = operatorToken,
                    onAccept = { reason ->
                        viewModel.acceptResponse(response.responseId, operatorToken, reason.ifBlank { null })
                    },
                    onReject = { reason ->
                        viewModel.rejectResponse(response.responseId, operatorToken, reason)
                    },
                    onTransfer = { viewModel.transfer(response.responseId) },
                )
            }
        }

        DeliveryCard(
            task = ui.task,
            busy = ui.busy,
            onDeliver = { viewModel.deliver() },
        )

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun TaskSummaryCard(task: V31TaskView, onRefresh: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().testTag("v31_task_summary")) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = stringResource(R.string.v31_operator_task_heading, task.taskId),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(onClick = onRefresh, modifier = Modifier.testTag("v31_operator_refresh")) {
                    Text(stringResource(R.string.v31_operator_refresh))
                }
            }
            Label(stringResource(R.string.v31_operator_frozen_label), yesNo(task.frozen))
            Label(stringResource(R.string.v31_operator_base_sha_label), task.baseSha ?: "—")
            Label(stringResource(R.string.v31_operator_task_branch_label), task.taskBranch ?: "—")
            Label(stringResource(R.string.v31_operator_delivered_label), yesNo(task.delivered))
            if (task.pullRequestUrl != null) {
                Label(stringResource(R.string.v31_operator_pr_label), task.pullRequestUrl)
            }
            if (task.pausedForStaleMain) {
                Text(
                    text = stringResource(R.string.v31_operator_stale_main_banner),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.testTag("v31_stale_main_banner"),
                )
            }
            if (task.rebuildAuthorized) {
                Text(
                    text = stringResource(R.string.v31_operator_rebuild_authorized),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun OperatorCredentialField(token: String, onTokenChanged: (String) -> Unit) {
    OutlinedTextField(
        value = token,
        onValueChange = onTokenChanged,
        label = { Text(stringResource(R.string.v31_operator_token_label)) },
        supportingText = { Text(stringResource(R.string.v31_operator_token_help)) },
        visualTransformation = PasswordVisualTransformation(),
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("v31_operator_token_field"),
    )
}

@Composable
private fun StaleMainRebuildCard(
    task: V31TaskView,
    busy: Boolean,
    operatorToken: String,
    onAuthorize: (newBaseSha: String, reason: String) -> Unit,
) {
    var newBaseSha by rememberSaveable { mutableStateOf("") }
    var reason by rememberSaveable { mutableStateOf("") }

    Card(modifier = Modifier.fillMaxWidth().testTag("v31_stale_main_card")) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.v31_operator_rebuild_heading),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.v31_operator_rebuild_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (task.baseSha != null) {
                Label(stringResource(R.string.v31_operator_original_base_label), task.baseSha)
            }
            OutlinedTextField(
                value = newBaseSha,
                onValueChange = { newBaseSha = it.trim() },
                label = { Text(stringResource(R.string.v31_operator_new_base_sha_label)) },
                supportingText = { Text(stringResource(R.string.v31_operator_new_base_sha_help)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("v31_rebuild_base_sha_field"),
            )
            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it },
                label = { Text(stringResource(R.string.v31_operator_rebuild_reason_label)) },
                supportingText = { Text(stringResource(R.string.v31_operator_rebuild_reason_help)) },
                modifier = Modifier.fillMaxWidth().testTag("v31_rebuild_reason_field"),
            )
            Button(
                onClick = { onAuthorize(newBaseSha, reason) },
                enabled = !busy && operatorToken.isNotBlank() && newBaseSha.isNotBlank() && reason.isNotBlank(),
                modifier = Modifier.testTag("v31_authorize_rebuild_button"),
            ) {
                Text(stringResource(R.string.v31_operator_authorize_rebuild))
            }
        }
    }
}

@Composable
private fun ResponseActionCard(
    response: V31ResponseView,
    busy: Boolean,
    operatorToken: String,
    onAccept: (reason: String) -> Unit,
    onReject: (reason: String) -> Unit,
    onTransfer: () -> Unit,
) {
    var reason by remember(response.responseId) { mutableStateOf("") }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("v31_response_card_${response.responseId}"),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = response.responseId,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            )
            Label(stringResource(R.string.v31_operator_agent_label), response.agentId)
            Label(stringResource(R.string.v31_operator_state_label), response.state.name)
            Label(stringResource(R.string.v31_operator_revision_label), response.revision.toString())
            if (response.commitSha != null) {
                Label(stringResource(R.string.v31_operator_commit_label), response.commitSha)
            }
            if (response.signOffDecision != null) {
                Label(stringResource(R.string.v31_operator_signoff_decision_label), response.signOffDecision)
            }
            if (response.failedGates.isNotEmpty()) {
                Label(
                    stringResource(R.string.v31_operator_failed_gates_label),
                    response.failedGates.joinToString(", "),
                )
            }

            when (response.state) {
                ResponseState.VALIDATED -> {
                    Text(
                        text = stringResource(R.string.v31_operator_signoff_prompt),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it },
                        label = { Text(stringResource(R.string.v31_operator_decision_reason_label)) },
                        supportingText = { Text(stringResource(R.string.v31_operator_reject_reason_help)) },
                        modifier = Modifier.fillMaxWidth().testTag("v31_signoff_reason_${response.responseId}"),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onAccept(reason) },
                            enabled = !busy && operatorToken.isNotBlank(),
                            modifier = Modifier.testTag("v31_accept_${response.responseId}"),
                        ) {
                            Text(stringResource(R.string.v31_operator_accept))
                        }
                        OutlinedButton(
                            onClick = { onReject(reason) },
                            enabled = !busy && operatorToken.isNotBlank() && reason.isNotBlank(),
                            modifier = Modifier.testTag("v31_reject_${response.responseId}"),
                        ) {
                            Text(stringResource(R.string.v31_operator_reject))
                        }
                    }
                }

                ResponseState.CONFLICT -> {
                    Text(
                        text = stringResource(R.string.v31_operator_conflict_banner),
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.testTag("v31_conflict_banner_${response.responseId}"),
                    )
                    if (response.conflictReason != null) {
                        Label(stringResource(R.string.v31_operator_conflict_reason_label), response.conflictReason)
                    }
                    Text(
                        text = stringResource(R.string.v31_operator_conflict_guidance),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it },
                        label = { Text(stringResource(R.string.v31_operator_decision_reason_label)) },
                        supportingText = { Text(stringResource(R.string.v31_operator_conflict_reject_help)) },
                        modifier = Modifier.fillMaxWidth().testTag("v31_conflict_reason_${response.responseId}"),
                    )
                    OutlinedButton(
                        onClick = { onReject(reason) },
                        enabled = !busy && operatorToken.isNotBlank() && reason.isNotBlank(),
                        modifier = Modifier.testTag("v31_conflict_reject_${response.responseId}"),
                    ) {
                        Text(stringResource(R.string.v31_operator_reject_conflict))
                    }
                }

                ResponseState.SIGNED_OFF, ResponseState.QUEUED -> {
                    Button(
                        onClick = onTransfer,
                        enabled = !busy,
                        modifier = Modifier.testTag("v31_transfer_${response.responseId}"),
                    ) {
                        Text(stringResource(R.string.v31_operator_transfer))
                    }
                }

                else -> {
                    // ISSUED / IN_PROGRESS / SUBMITTED / REJECTED / TRANSFERRED / EXPIRED: informational only
                }
            }
        }
    }
}

@Composable
private fun DeliveryCard(
    task: V31TaskView,
    busy: Boolean,
    onDeliver: () -> Unit,
) {
    val canDeliver = task.frozen &&
        !task.delivered &&
        task.responses.isNotEmpty() &&
        task.responses.all { it.state == ResponseState.TRANSFERRED || it.state == ResponseState.REJECTED }

    Card(modifier = Modifier.fillMaxWidth().testTag("v31_delivery_card")) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.v31_operator_delivery_heading),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            when {
                task.delivered -> Text(stringResource(R.string.v31_operator_delivery_done))
                task.pausedForStaleMain -> Text(
                    text = stringResource(R.string.v31_operator_delivery_paused),
                    color = MaterialTheme.colorScheme.error,
                )
                canDeliver -> Button(
                    onClick = onDeliver,
                    enabled = !busy,
                    modifier = Modifier.testTag("v31_deliver_button"),
                ) {
                    Text(stringResource(R.string.v31_operator_deliver))
                }
                else -> Text(
                    text = stringResource(R.string.v31_operator_delivery_waiting),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ActionResultCard(result: V31ActionResult, onDismiss: () -> Unit) {
    val color = if (result.ok) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.error
    }
    Card(modifier = Modifier.fillMaxWidth().testTag("v31_action_result")) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = if (result.ok) {
                    stringResource(R.string.v31_operator_result_ok)
                } else {
                    stringResource(R.string.v31_operator_result_refused)
                },
                color = color,
                fontWeight = FontWeight.SemiBold,
            )
            result.messages.forEach { message ->
                Text(text = message, style = MaterialTheme.typography.bodyMedium)
            }
            if (result.data.isNotEmpty()) {
                result.data.forEach { (key, value) ->
                    Label(key, value)
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("v31_dismiss_result")) {
                Text(stringResource(R.string.v31_operator_dismiss_result))
            }
        }
    }
}

@Composable
private fun Label(name: String, value: String) {
    Column {
        Text(text = name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text = value, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun yesNo(value: Boolean): String =
    if (value) stringResource(R.string.v31_operator_yes) else stringResource(R.string.v31_operator_no)
