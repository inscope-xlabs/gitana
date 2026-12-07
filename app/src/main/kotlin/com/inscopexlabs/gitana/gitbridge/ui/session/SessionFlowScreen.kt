package com.inscopexlabs.gitana.gitbridge.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.ui.common.SensitiveClipboardCopier

/**
 * The session screens: task entry, plan review and approval, bootstrap status, the handover to
 * copy, pairing confirmation, pause, resume and revoke (plan task F5).
 */
@Composable
fun SessionFlowScreen(
    viewModel: SessionFlowViewModel,
    clipboardCopier: SensitiveClipboardCopier,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.session_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        state.errorMessage?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("session_error"))
        }
        state.statusMessage?.let {
            Text(it, modifier = Modifier.testTag("session_status"))
        }
        when (state.stage) {
            SessionStage.ENTRY -> {
                LaunchedEffect(Unit) {
                    viewModel.refreshChannels()
                }
                TaskEntryForm(
                    busy = state.isBusy,
                    availableChannels = state.availableChannels,
                    onSubmit = viewModel::submitTask,
                )
            }
            SessionStage.PLAN_REVIEW -> PlanReview(state, viewModel)
            SessionStage.SESSION -> SessionPanel(state, viewModel, clipboardCopier)
        }
    }
}

@Composable
private fun TaskEntryForm(
    busy: Boolean,
    availableChannels: List<QualifiedChannelRef>,
    onSubmit: (TaskEntry) -> Unit,
) {
    var taskId by rememberSaveable { mutableStateOf("") }
    var repository by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var objective by rememberSaveable { mutableStateOf("") }
    var overRelay by rememberSaveable { mutableStateOf(false) }
    var selectedChannelKey by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedChannel = availableChannels.firstOrNull {
        "${it.applicationId}|${it.plan}|${it.mode}" == selectedChannelKey
    }
    val complete = taskId.isNotBlank() && repository.isNotBlank() && title.isNotBlank() && objective.isNotBlank()

    Text(stringResource(R.string.session_task_entry_help))
    OutlinedTextField(
        value = taskId,
        onValueChange = { taskId = it },
        label = { Text(stringResource(R.string.session_task_id)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("task_id_field"),
    )
    OutlinedTextField(
        value = repository,
        onValueChange = { repository = it },
        label = { Text(stringResource(R.string.session_task_repository)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("task_repository_field"),
    )
    OutlinedTextField(
        value = title,
        onValueChange = { title = it },
        label = { Text(stringResource(R.string.session_task_title)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("task_title_field"),
    )
    OutlinedTextField(
        value = objective,
        onValueChange = { objective = it },
        label = { Text(stringResource(R.string.session_task_objective)) },
        minLines = 3,
        modifier = Modifier.fillMaxWidth().testTag("task_objective_field"),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = overRelay, role = Role.Switch, onValueChange = { overRelay = it })
            .testTag("task_relay_switch"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.session_task_over_relay), modifier = Modifier.weight(1f))
        Switch(checked = overRelay, onCheckedChange = null)
    }
    if (overRelay) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("session_channel_selector"),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.session_channel_heading),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .selectable(
                            selected = selectedChannel == null,
                            role = Role.RadioButton,
                            onClick = { selectedChannelKey = null },
                        )
                        .testTag("session_channel_none"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selectedChannel == null, onClick = null)
                    Text(
                        text = stringResource(R.string.session_channel_none),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                availableChannels.forEach { ch ->
                    val key = "${ch.applicationId}|${ch.plan}|${ch.mode}"
                    val isSelected = selectedChannel == ch
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { selectedChannelKey = key },
                            )
                            .testTag("session_channel_option_${ch.applicationId}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = isSelected, onClick = null)
                        Text(
                            text = "${ch.applicationId} (${ch.plan.ifBlank { "default" }} / ${ch.mode.ifBlank { "default" }}) · Tier ${ch.tier} · " +
                                if (ch.agentContentEnabled) "Writes Allowed" else "Read-Only",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
    Button(
        onClick = {
            onSubmit(
                TaskEntry(
                    taskId = taskId,
                    repository = repository,
                    title = title,
                    objective = objective,
                    overRelay = overRelay,
                    channel = if (overRelay) selectedChannel else null,
                ),
            )
        },
        enabled = complete && !busy,
        modifier = Modifier.fillMaxWidth().testTag("task_submit_button"),
    ) { Text(stringResource(R.string.session_task_submit)) }
}

@Composable
private fun PlanReview(state: SessionFlowUiState, viewModel: SessionFlowViewModel) {
    val plan = state.plan ?: return
    Card(modifier = Modifier.fillMaxWidth().testTag("plan_card")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.session_plan_heading), fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(if (plan.overRelay) R.string.session_plan_over_relay else R.string.session_plan_on_device),
                modifier = Modifier.testTag("plan_channel"),
            )
            if (plan.overRelay) {
                val boundSummary = plan.channel?.let { ch ->
                    "Relay channel: ${ch.applicationId} (Tier ${ch.tier}, write_file ${if (ch.agentContentEnabled) "enabled" else "disabled"})"
                } ?: "Relay channel: Unbound (read-only; write_file disabled)"
                Text(boundSummary, modifier = Modifier.testTag("plan_bound_channel"))
            }
            Text("Repository: ${plan.repository}")
            Text("Base branch: ${plan.baseBranch}")
            Text("Task branch: ${plan.taskBranch}")
            Text("Writes only under: ${plan.taskDirectory}/")
            Text("Operations: ${plan.operations.joinToString(", ")}")
            Text("Readable paths: ${plan.readablePaths.joinToString(", ")}")
            Text("Lifetime: ${plan.lifetimeSeconds / 60} minutes")
        }
    }
    state.bootstrapStatus?.let { Text(it, modifier = Modifier.testTag("bootstrap_status")) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = viewModel::approvePlanAndStart,
            enabled = !state.isBusy,
            modifier = Modifier.testTag("plan_approve_button"),
        ) { Text(stringResource(R.string.session_plan_approve)) }
        OutlinedButton(
            onClick = viewModel::rejectPlan,
            enabled = !state.isBusy,
            modifier = Modifier.testTag("plan_reject_button"),
        ) { Text(stringResource(R.string.session_plan_reject)) }
    }
}

@Composable
private fun SessionPanel(
    state: SessionFlowUiState,
    viewModel: SessionFlowViewModel,
    clipboardCopier: SensitiveClipboardCopier,
) {
    val session = state.session ?: return
    state.bootstrap?.let {
        Text("Task branch ${it.taskBranch} at ${it.taskCommitSha.take(12)}", modifier = Modifier.testTag("bootstrap_status"))
    }
    Text("Session: ${session.state}", modifier = Modifier.testTag("session_state"))
    if (session.taskId.isNotEmpty()) {
        Text("Task ${session.taskId} in ${session.repository}", modifier = Modifier.testTag("session_task"))
    }

    state.handover?.let { handover ->
        Card(modifier = Modifier.fillMaxWidth().testTag("handover_card")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.session_handover_help))
                Button(
                    onClick = {
                        if (clipboardCopier.copySensitive("Session handover", handover.handover)) {
                            viewModel.handoverCopied()
                        }
                    },
                    modifier = Modifier.testTag("handover_copy_button"),
                ) { Text(stringResource(R.string.session_handover_copy)) }
            }
        }
    }

    session.pairingChallenge?.let { code ->
        Card(modifier = Modifier.fillMaxWidth().testTag("pairing_card")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.session_pairing_help))
                Text(code, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("pairing_code"))
                Button(
                    onClick = viewModel::confirmPairing,
                    enabled = !state.isBusy,
                    modifier = Modifier.testTag("pairing_confirm_button"),
                ) { Text(stringResource(R.string.session_pairing_confirm)) }
            }
        }
    }

    if (!session.terminal) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (session.state == "SUSPENDED") {
                OutlinedButton(
                    onClick = viewModel::resume,
                    enabled = !state.isBusy,
                    modifier = Modifier.testTag("session_resume_button"),
                ) { Text(stringResource(R.string.session_resume)) }
            } else {
                OutlinedButton(
                    onClick = viewModel::pause,
                    enabled = !state.isBusy,
                    modifier = Modifier.testTag("session_pause_button"),
                ) { Text(stringResource(R.string.session_pause)) }
            }
            Button(
                onClick = viewModel::revoke,
                enabled = !state.isBusy,
                modifier = Modifier.testTag("session_revoke_button"),
            ) { Text(stringResource(R.string.session_revoke)) }
            OutlinedButton(
                onClick = viewModel::refreshSession,
                enabled = !state.isBusy,
                modifier = Modifier.testTag("session_refresh_button"),
            ) { Text(stringResource(R.string.session_refresh)) }
        }
    } else {
        Button(
            onClick = viewModel::startOver,
            modifier = Modifier.testTag("session_new_button"),
        ) { Text(stringResource(R.string.session_new_task)) }
    }
}
