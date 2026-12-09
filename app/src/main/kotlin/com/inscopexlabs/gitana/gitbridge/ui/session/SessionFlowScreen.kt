package com.inscopexlabs.gitana.gitbridge.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.ui.common.SensitiveClipboardCopier
import kotlinx.coroutines.delay

/**
 * The session screens: task entry, plan review and approval, bootstrap status, the handover to
 * copy, pairing confirmation, pause, resume and revoke (plan task F5).
 */
@Composable
fun SessionFlowScreen(
    viewModel: SessionFlowViewModel,
    clipboardCopier: SensitiveClipboardCopier,
    modifier: Modifier = Modifier,
    pollIntervalMillis: Long = 5_000L,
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
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .padding(12.dp)
                        .testTag("session_error"),
                )
            }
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
                    draft = state.taskDraft,
                    collisionPendingEdit = state.collisionPendingEdit,
                    busy = state.isBusy,
                    availableChannels = state.availableChannels,
                    onDraftChange = viewModel::updateTaskDraft,
                    onSubmit = viewModel::submitTask,
                )
            }
            SessionStage.PLAN_REVIEW -> PlanReview(state, viewModel)
            SessionStage.SESSION -> SessionPanel(
                state = state,
                viewModel = viewModel,
                clipboardCopier = clipboardCopier,
                pollIntervalMillis = pollIntervalMillis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskEntryForm(
    draft: TaskEntry,
    collisionPendingEdit: Boolean,
    busy: Boolean,
    availableChannels: List<QualifiedChannelRef>,
    onDraftChange: (TaskEntry) -> Unit,
    onSubmit: (TaskEntry) -> Unit,
) {
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var lifetimeText by rememberSaveable(draft.lifetimeMinutes) {
        mutableStateOf(draft.lifetimeMinutes.toString())
    }
    val selectedChannel = availableChannels.firstOrNull { ch ->
        draft.channel != null &&
            ch.applicationId == draft.channel.applicationId &&
            ch.plan == draft.channel.plan &&
            ch.mode == draft.channel.mode
    }
    val complete = draft.taskId.isNotBlank() &&
        draft.repository.isNotBlank() &&
        draft.title.isNotBlank() &&
        draft.objective.isNotBlank()

    if (collisionPendingEdit) {
        Surface(
            color = MaterialTheme.colorScheme.tertiaryContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("session_collision_banner"),
        ) {
            Text(
                text = stringResource(R.string.session_collision_banner),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(12.dp),
            )
        }
    }

    Text(stringResource(R.string.session_task_entry_help))
    OutlinedTextField(
        value = draft.taskId,
        onValueChange = { onDraftChange(draft.copy(taskId = it)) },
        label = { Text(stringResource(R.string.session_task_id)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("task_id_field"),
    )
    OutlinedTextField(
        value = draft.repository,
        onValueChange = { onDraftChange(draft.copy(repository = it)) },
        label = { Text(stringResource(R.string.session_task_repository)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("task_repository_field"),
    )
    OutlinedTextField(
        value = draft.title,
        onValueChange = { onDraftChange(draft.copy(title = it)) },
        label = { Text(stringResource(R.string.session_task_title)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("task_title_field"),
    )
    OutlinedTextField(
        value = draft.objective,
        onValueChange = { onDraftChange(draft.copy(objective = it)) },
        label = { Text(stringResource(R.string.session_task_objective)) },
        minLines = 3,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("task_objective_field"),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .toggleable(
                value = draft.overRelay,
                role = Role.Switch,
                onValueChange = { checked ->
                    onDraftChange(
                        draft.copy(
                            overRelay = checked,
                            channel = if (checked) draft.channel else null,
                        ),
                    )
                },
            )
            .testTag("task_relay_switch"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.session_task_over_relay), modifier = Modifier.weight(1f))
        Switch(checked = draft.overRelay, onCheckedChange = null)
    }
    if (draft.overRelay) {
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
                            onClick = { onDraftChange(draft.copy(channel = null)) },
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
                    val isSelected = selectedChannel == ch
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onDraftChange(draft.copy(channel = ch)) },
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

    TextButton(
        onClick = { showAdvanced = !showAdvanced },
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("task_advanced_toggle"),
    ) {
        Text(
            text = stringResource(R.string.session_advanced_options) +
                if (showAdvanced) " ▲" else " ▼",
        )
    }

    if (showAdvanced) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = draft.baseBranch,
                    onValueChange = { onDraftChange(draft.copy(baseBranch = it)) },
                    label = { Text(stringResource(R.string.session_base_branch_optional)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("task_base_branch_field"),
                )
                OutlinedTextField(
                    value = draft.readablePathsRaw,
                    onValueChange = { onDraftChange(draft.copy(readablePathsRaw = it)) },
                    label = { Text(stringResource(R.string.session_readable_paths_optional)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("task_readable_paths_field"),
                )
                OutlinedTextField(
                    value = draft.deliverableTitle,
                    onValueChange = { onDraftChange(draft.copy(deliverableTitle = it)) },
                    label = { Text(stringResource(R.string.session_deliverable_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("task_deliverable_field"),
                )
                OutlinedTextField(
                    value = lifetimeText,
                    onValueChange = { value ->
                        lifetimeText = value
                        value.trim().toIntOrNull()?.let { mins ->
                            onDraftChange(draft.copy(lifetimeMinutes = mins.coerceIn(5, 120)))
                        }
                    },
                    label = { Text(stringResource(R.string.session_lifetime_minutes)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("task_lifetime_field"),
                )
                Text(
                    text = stringResource(R.string.session_allowed_ops),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TaskEntry.AGENT_SELECTABLE_OPERATIONS.forEach { op ->
                        val selected = op in draft.allowedOperations
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val nextOps = if (selected) {
                                    (draft.allowedOperations - op).ifEmpty { setOf(op) }
                                } else {
                                    draft.allowedOperations + op
                                }
                                onDraftChange(draft.copy(allowedOperations = nextOps))
                            },
                            label = { Text(op, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("task_op_$op"),
                        )
                    }
                }
            }
        }
    }

    Button(
        onClick = {
            val minutes = lifetimeText.trim().toIntOrNull()?.coerceIn(5, 120) ?: draft.lifetimeMinutes
            onSubmit(
                draft.copy(
                    channel = if (draft.overRelay) selectedChannel else null,
                    lifetimeMinutes = minutes,
                ),
            )
        },
        enabled = complete && !busy,
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag("task_submit_button"),
    ) { Text(stringResource(R.string.session_task_submit)) }
}

@Composable
private fun PlanReview(state: SessionFlowUiState, viewModel: SessionFlowViewModel) {
    val plan = state.plan ?: return
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("plan_card"),
    ) {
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
            Text(
                "${stringResource(R.string.session_plan_revision)}: ${plan.taskId} (rev ${plan.taskRevision})",
                modifier = Modifier.testTag("plan_revision"),
            )
            Text("Repository: ${plan.repository}")
            Text("Base branch: ${plan.baseBranch}")
            Text("Task branch: ${plan.taskBranch}")
            Text("Writes only under: ${plan.taskDirectory}/")
            Text("Operations: ${plan.operations.joinToString(", ")}")
            Text("Readable paths: ${plan.readablePaths.joinToString(", ")}")
            val stepSummary = if (plan.steps.isNotEmpty()) plan.steps.joinToString(" -> ") else plan.operations.joinToString(" -> ")
            Text(
                "${stringResource(R.string.session_plan_steps)}: $stepSummary",
                modifier = Modifier.testTag("plan_steps"),
            )
            Text(
                "${stringResource(R.string.session_plan_limits)}: max ${plan.maxMutations} writes, ${plan.maxCommands} cmds, ${plan.maxDraftBytes / 1024} KiB drafts",
                modifier = Modifier.testTag("plan_limits"),
            )
            Text("Lifetime: ${plan.lifetimeSeconds / 60} minutes")
            Text(
                "${stringResource(R.string.session_plan_digest)}: ${plan.digest}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("plan_digest"),
            )
        }
    }
    state.bootstrapStatus?.let { Text(it, modifier = Modifier.testTag("bootstrap_status")) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = viewModel::approvePlanAndStart,
            enabled = !state.isBusy,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("plan_approve_button"),
        ) { Text(stringResource(R.string.session_plan_approve)) }
        if (state.collisionPendingEdit) {
            OutlinedButton(
                onClick = viewModel::editTaskAfterCollision,
                enabled = !state.isBusy,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("plan_edit_collision_button"),
            ) { Text(stringResource(R.string.session_edit_task_new_id)) }
        }
        OutlinedButton(
            onClick = viewModel::rejectPlan,
            enabled = !state.isBusy,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("plan_reject_button"),
        ) {
            Text(
                stringResource(
                    if (state.collisionPendingEdit) R.string.session_abandon_task else R.string.session_plan_reject,
                ),
            )
        }
    }
}

@Composable
private fun SessionPanel(
    state: SessionFlowUiState,
    viewModel: SessionFlowViewModel,
    clipboardCopier: SensitiveClipboardCopier,
    pollIntervalMillis: Long,
) {
    val session = state.session ?: return
    val lifecycleOwner = LocalLifecycleOwner.current
    var pairingCodeInput by rememberSaveable(session.sessionId) { mutableStateOf("") }

    LaunchedEffect(session.sessionId, session.terminal, pollIntervalMillis, lifecycleOwner) {
        if (!session.terminal && pollIntervalMillis > 0L) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(pollIntervalMillis)
                    viewModel.refreshSessionQuietly()
                }
            }
        }
    }

    state.bootstrap?.let {
        Text("Task branch ${it.taskBranch} at ${it.taskCommitSha.take(12)}", modifier = Modifier.testTag("bootstrap_status"))
    }
    Text("Session: ${session.state}", modifier = Modifier.testTag("session_state"))
    if (session.taskId.isNotEmpty()) {
        Text("Task ${session.taskId} in ${session.repository}", modifier = Modifier.testTag("session_task"))
    }

    state.handover?.let { handover ->
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("handover_card"),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.session_handover_help))
                Button(
                    onClick = {
                        if (clipboardCopier.copySensitive("Session handover", handover.handover)) {
                            viewModel.handoverCopied()
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("handover_copy_button"),
                ) { Text(stringResource(R.string.session_handover_copy)) }
            }
        }
    }

    session.pairingChallenge?.let { code ->
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("pairing_card"),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.session_pairing_help))
                Text(code, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("pairing_code"))
                OutlinedTextField(
                    value = pairingCodeInput,
                    onValueChange = { pairingCodeInput = it },
                    label = { Text(stringResource(R.string.session_pairing_code_input_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pairing_code_input"),
                )
                Button(
                    onClick = { viewModel.confirmPairing(pairingCodeInput) },
                    enabled = !state.isBusy,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("pairing_confirm_button"),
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
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("session_resume_button"),
                ) { Text(stringResource(R.string.session_resume)) }
            } else {
                OutlinedButton(
                    onClick = viewModel::pause,
                    enabled = !state.isBusy,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("session_pause_button"),
                ) { Text(stringResource(R.string.session_pause)) }
            }
            Button(
                onClick = viewModel::revoke,
                enabled = !state.isBusy,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("session_revoke_button"),
            ) { Text(stringResource(R.string.session_revoke)) }
            OutlinedButton(
                onClick = viewModel::refreshSession,
                enabled = !state.isBusy,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("session_refresh_button"),
            ) { Text(stringResource(R.string.session_refresh)) }
        }
    } else {
        Button(
            onClick = viewModel::startOver,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("session_new_button"),
        ) { Text(stringResource(R.string.session_new_task)) }
    }
}
