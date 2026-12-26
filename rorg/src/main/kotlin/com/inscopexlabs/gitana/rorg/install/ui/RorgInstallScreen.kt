package com.inscopexlabs.gitana.rorg.install.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.rorg.R
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.model.InstallationStep
import com.inscopexlabs.gitana.rorg.model.TransferGateDecision
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialAssociation

/**
 * Material 3 RORG Gateway Installation & Status Screen (Phase 4: `P4.1`, `P4.2`, `P4.5`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RorgInstallScreen(
    viewModel: RorgInstallViewModel,
    onOpenVault: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        if (state.loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.testTag("rorg_install_loading"))
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 16.dp)
                    .testTag("rorg_install_list"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.rorg_install_title),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.rorg_install_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Minimum Cloudflare token scopes guidance card (P1.4 §2.1)
                item {
                    ScopesGuidanceCard()
                }

                // Info banner
                state.infoBanner?.let { banner ->
                    item {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("rorg_install_info_banner"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = banner,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = viewModel::dismissBanner,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("rorg_install_dismiss_banner"),
                                ) {
                                    Text(stringResource(R.string.rorg_action_dismiss))
                                }
                            }
                        }
                    }
                }

                // Success card
                state.lastSucceeded?.let { succeeded ->
                    item {
                        SuccessSummaryCard(
                            registration = succeeded.registration,
                            patSkippedReason = succeeded.patProvisionSkippedReason,
                        )
                    }
                }

                // Error card
                state.lastError?.let { error ->
                    item {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("rorg_install_error_banner"),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stepLabel(error.step),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Text(
                                    text = error.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }
                }

                // Resumable attempt card
                state.failedAttempt?.let { attempt ->
                    item {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("rorg_install_resume_card"),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.rorg_install_resume_banner_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.rorg_install_resume_banner_body,
                                        attempt.installationAttemptId,
                                        stepLabel(attempt.failedStep ?: InstallationStep.CONNECT_ACCOUNT),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (state.canRetryDirectly) {
                                        Button(
                                            onClick = { viewModel.retryAttempt(rotateBootstrap = false) },
                                            enabled = !state.isDeploying,
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("rorg_install_retry_button"),
                                        ) {
                                            Text(
                                                if (attempt.registered) {
                                                    stringResource(R.string.rorg_install_action_retry_verify)
                                                } else {
                                                    stringResource(R.string.rorg_install_action_retry)
                                                },
                                            )
                                        }
                                    }
                                    if (attempt.secretsUploaded && !attempt.registered) {
                                        OutlinedButton(
                                            onClick = { viewModel.retryAttempt(rotateBootstrap = true) },
                                            enabled = !state.isDeploying,
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("rorg_install_rotate_bootstrap_button"),
                                        ) {
                                            Text(stringResource(R.string.rorg_install_action_rotate_bootstrap))
                                        }
                                    }
                                    TextButton(
                                        onClick = viewModel::discardFailedAttempt,
                                        enabled = !state.isDeploying,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("rorg_install_discard_attempt_button"),
                                    ) {
                                        Text(stringResource(R.string.rorg_install_action_discard_attempt))
                                    }
                                }
                            }
                        }
                    }
                }

                // Section 1: Configure Deployment
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.rorg_install_section_setup),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )

                            if (state.cloudflareCredentials.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.rorg_install_no_cf_tokens),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("rorg_install_no_cf_tokens_text"),
                                )
                                if (onOpenVault != null) {
                                    OutlinedButton(
                                        onClick = onOpenVault,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("rorg_install_open_vault_button"),
                                    ) {
                                        Text(stringResource(R.string.rorg_install_action_open_vault))
                                    }
                                }
                            } else {
                                Text(
                                    text = stringResource(R.string.rorg_install_token_label),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    state.cloudflareCredentials.forEach { cred ->
                                        FilterChip(
                                            selected = cred.id == state.selectedCredentialId,
                                            onClick = { viewModel.selectCredential(cred.id) },
                                            enabled = !state.isDeploying,
                                            label = { Text(cred.label) },
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("rorg_install_token_chip_${cred.id}"),
                                        )
                                    }
                                }

                                OutlinedButton(
                                    onClick = viewModel::loadAccounts,
                                    enabled = !state.isDeploying && !state.isLoadingAccounts && state.selectedCredentialId != null,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("rorg_install_load_accounts_button"),
                                ) {
                                    Text(
                                        if (state.isLoadingAccounts) {
                                            stringResource(R.string.rorg_install_loading_accounts)
                                        } else {
                                            stringResource(R.string.rorg_install_load_accounts)
                                        },
                                    )
                                }

                                AnimatedVisibility(visible = state.accounts.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = stringResource(R.string.rorg_install_account_label),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            state.accounts.forEach { account ->
                                                val subSuffix = account.workersSubdomain?.let { " ($it.workers.dev)" } ?: ""
                                                FilterChip(
                                                    selected = account.accountId == state.selectedAccountId,
                                                    onClick = { viewModel.selectAccount(account.accountId) },
                                                    enabled = !state.isDeploying,
                                                    label = { Text("${account.accountName}$subSuffix") },
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("rorg_install_account_chip_${account.accountId}"),
                                                )
                                            }
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = state.displayName,
                                    onValueChange = viewModel::updateDisplayName,
                                    label = { Text(stringResource(R.string.rorg_install_display_name_label)) },
                                    placeholder = { Text(stringResource(R.string.rorg_install_display_name_hint)) },
                                    singleLine = true,
                                    enabled = !state.isDeploying,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("rorg_install_display_name_input"),
                                )

                                OutlinedTextField(
                                    value = state.workerName,
                                    onValueChange = viewModel::updateWorkerName,
                                    label = { Text(stringResource(R.string.rorg_install_worker_name_label)) },
                                    placeholder = { Text(stringResource(R.string.rorg_install_worker_name_hint)) },
                                    singleLine = true,
                                    enabled = !state.isDeploying,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("rorg_install_worker_name_input"),
                                )

                                OutlinedTextField(
                                    value = state.d1DatabaseName,
                                    onValueChange = viewModel::updateD1DatabaseName,
                                    label = { Text(stringResource(R.string.rorg_install_d1_name_label)) },
                                    placeholder = { Text(stringResource(R.string.rorg_install_d1_name_hint)) },
                                    singleLine = true,
                                    enabled = !state.isDeploying,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("rorg_install_d1_name_input"),
                                )

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Checkbox(
                                        checked = state.allowUpdateExistingWorker,
                                        onCheckedChange = viewModel::setAllowUpdateExistingWorker,
                                        enabled = !state.isDeploying,
                                        modifier = Modifier.testTag("rorg_install_allow_update_checkbox"),
                                    )
                                    Text(
                                        text = stringResource(R.string.rorg_install_update_existing_label),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }

                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Text(
                                    text = stringResource(
                                        R.string.rorg_install_pat_picker_title,
                                        state.selectedInstallPatIds.size,
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = stringResource(R.string.rorg_install_pat_picker_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (state.githubCredentials.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.rorg_install_pat_picker_empty),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        state.githubCredentials.forEach { pat ->
                                            val checked = pat.id in state.selectedInstallPatIds
                                            val gate = pat.transferGateDecision()
                                            val repo = pat.canonicalRepoId.orEmpty()
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Checkbox(
                                                    checked = checked,
                                                    onCheckedChange = { viewModel.toggleInstallPatSelection(pat.id) },
                                                    enabled = !state.isDeploying,
                                                    modifier = Modifier.testTag("rorg_install_pat_checkbox_${pat.id}"),
                                                )
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = "${pat.label} ($repo)",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        fontWeight = FontWeight.Medium,
                                                    )
                                                    if (gate != TransferGateDecision.ELIGIBLE) {
                                                        Text(
                                                            text = stringResource(R.string.rorg_prov_rir006_blocked_note),
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.error,
                                                        )
                                                    }
                                                }
                                            }
                                            if (checked && repo.isNotBlank()) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(start = 32.dp),
                                                ) {
                                                    Checkbox(
                                                        checked = pat.id in state.confirmedInstallPatRepos,
                                                        onCheckedChange = { viewModel.toggleInstallPatRepoConfirmed(pat.id) },
                                                        enabled = !state.isDeploying,
                                                        modifier = Modifier.testTag("rorg_install_pat_confirm_${pat.id}"),
                                                    )
                                                    Text(
                                                        text = stringResource(R.string.rorg_prov_confirm_repo_label, repo),
                                                        style = MaterialTheme.typography.labelSmall,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                Button(
                                    onClick = viewModel::startDeploy,
                                    enabled = !state.isDeploying && state.selectedCredentialId != null,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("rorg_install_deploy_button"),
                                ) {
                                    Text(stringResource(R.string.rorg_install_action_deploy))
                                }
                            }
                        }
                    }
                }

                // Section 2: 8-step progress tracker
                item {
                    StepProgressCard(state = state)
                }

                // Section 3: Registered Gateways
                item {
                    Text(
                        text = stringResource(
                            R.string.rorg_install_section_gateways,
                            state.registeredGateways.size,
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }

                if (state.registeredGateways.isEmpty()) {
                    item {
                        Text(
                            text = stringResource(R.string.rorg_install_empty_gateways),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("rorg_install_empty_gateways"),
                        )
                    }
                } else {
                    items(state.registeredGateways, key = { it.gatewayId }) { gateway ->
                        RegisteredGatewayCard(
                            gateway = gateway,
                            associations = state.associationsByGateway[gateway.gatewayId].orEmpty(),
                            isVerifying = state.isVerifyingGatewayId == gateway.gatewayId,
                            isProvisioningBusy = state.provisioningBusyGatewayId == gateway.gatewayId,
                            onVerify = { viewModel.verifyGateway(gateway.gatewayId) },
                            onRequestRemove = { viewModel.requestRemoveGateway(gateway) },
                            onAddPat = { viewModel.openProvisionDialog(gateway.gatewayId) },
                            onSyncCredentials = { viewModel.syncGatewayCredentials(gateway.gatewayId) },
                            onRetryPendingRevocations = {
                                viewModel.retryPendingRevocations(gateway.gatewayId)
                            },
                            onValidateCredential = viewModel::validateGatewayCredential,
                            onReplaceCredential = { assoc ->
                                viewModel.openProvisionDialog(gateway.gatewayId, replaceTarget = assoc)
                            },
                            onRevokeCredential = viewModel::requestRevokeAssociation,
                        )
                    }
                }

                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }
    }

    state.removeConfirmGateway?.let { gateway ->
        val pendingWarning = state.removePendingWarning
        AlertDialog(
            onDismissRequest = viewModel::dismissRemoveDialog,
            title = { Text(stringResource(R.string.rorg_install_remove_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.rorg_install_remove_dialog_body))
                    Text(
                        text = stringResource(
                            R.string.rorg_install_remove_cf_steps,
                            gateway.workerName,
                            gateway.d1DatabaseName,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (pendingWarning != null) {
                        Text(
                            text = stringResource(
                                R.string.rorg_install_remove_pending_warning,
                                pendingWarning.pendingCount + pendingWarning.failedCount,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                if (pendingWarning != null) {
                    TextButton(
                        onClick = { viewModel.confirmRemoveGateway(forceLocalRemoval = true) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("rorg_install_force_remove_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.rorg_install_action_force_remove),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                } else {
                    TextButton(
                        onClick = { viewModel.confirmRemoveGateway(forceLocalRemoval = false) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("rorg_install_confirm_remove_button"),
                    ) {
                        Text(stringResource(R.string.rorg_install_action_remove_local))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissRemoveDialog,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.rorg_action_cancel))
                }
            },
        )
    }

    state.provisionDialog?.let { dialog ->
        ProvisionPatDialog(
            dialogState = dialog,
            githubCredentials = state.githubCredentials,
            onSelectCredential = viewModel::selectProvisionCredential,
            onConfirmRepoChanged = viewModel::setProvisionRepoConfirmed,
            onSubmit = viewModel::submitProvisionDialog,
            onDismiss = viewModel::dismissProvisionDialog,
        )
    }

    state.revokeConfirmAssociation?.let { assoc ->
        RevokeGatewayCredentialDialog(
            association = assoc,
            onConfirm = viewModel::confirmRevokeAssociation,
            onDismiss = viewModel::dismissRevokeAssociationDialog,
        )
    }
}

@Composable
private fun ScopesGuidanceCard() {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("rorg_install_scopes_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.rorg_install_scopes_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.rorg_install_scopes_required),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(R.string.rorg_install_scopes_optional),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.rorg_install_scopes_excluded),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun StepProgressCard(state: RorgInstallUiState) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("rorg_install_progress_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.rorg_install_section_progress),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            AnimatedVisibility(visible = state.isDeploying) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    state.activeStepMessage?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            InstallationStep.entries.forEach { step ->
                val isFailed = state.failedAttempt?.failedStep == step || state.lastError?.step == step
                val isDone = state.completedSteps.contains(step)
                val isActive = state.isDeploying && state.activeStep == step
                val statusText = when {
                    isFailed -> stringResource(R.string.rorg_install_step_status_failed)
                    isActive -> stringResource(R.string.rorg_install_step_status_active)
                    step == InstallationStep.OPTIONAL_PAT_PROVISION && isDone ->
                        stringResource(R.string.rorg_install_step_status_skipped)
                    isDone -> stringResource(R.string.rorg_install_step_status_done)
                    else -> stringResource(R.string.rorg_install_step_status_pending)
                }
                val statusColor = when {
                    isFailed -> MaterialTheme.colorScheme.error
                    isActive -> MaterialTheme.colorScheme.primary
                    step == InstallationStep.OPTIONAL_PAT_PROVISION && isDone ->
                        MaterialTheme.colorScheme.tertiary
                    isDone -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${step.order}. ${stepLabel(step)}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = statusColor,
                    )
                }
                if (step != InstallationStep.COMPLETE) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun SuccessSummaryCard(
    registration: GatewayRegistration,
    patSkippedReason: String,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("rorg_install_success_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.rorg_install_success_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = stringResource(R.string.rorg_install_gateway_id_prefix, registration.gatewayId),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = stringResource(R.string.rorg_install_gateway_url_prefix, registration.baseUrl),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = stringResource(R.string.rorg_install_success_ownership),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = stringResource(R.string.rorg_install_success_key_hygiene),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = patSkippedReason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun RegisteredGatewayCard(
    gateway: GatewayRegistration,
    associations: List<GatewayCredentialAssociation>,
    isVerifying: Boolean,
    isProvisioningBusy: Boolean,
    onVerify: () -> Unit,
    onRequestRemove: () -> Unit,
    onAddPat: () -> Unit,
    onSyncCredentials: () -> Unit,
    onRetryPendingRevocations: () -> Unit,
    onValidateCredential: (GatewayCredentialAssociation) -> Unit,
    onReplaceCredential: (GatewayCredentialAssociation) -> Unit,
    onRevokeCredential: (GatewayCredentialAssociation) -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("rorg_gateway_card_${gateway.gatewayId}"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = gateway.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = when (gateway.status) {
                        GatewayStatus.REGISTERED -> MaterialTheme.colorScheme.primaryContainer
                        GatewayStatus.UNREACHABLE, GatewayStatus.ERROR ->
                            MaterialTheme.colorScheme.errorContainer
                        GatewayStatus.DECOMMISSIONED -> MaterialTheme.colorScheme.surfaceVariant
                    },
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = gateway.status.name,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = stringResource(R.string.rorg_install_gateway_id_prefix, gateway.gatewayId),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = stringResource(R.string.rorg_install_gateway_url_prefix, gateway.baseUrl),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = stringResource(
                    R.string.rorg_install_gateway_worker_prefix,
                    gateway.workerName,
                    gateway.d1DatabaseName,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.rorg_install_gateway_status_prefix,
                    gateway.gatewayVersion,
                    if (gateway.ownershipVerified) {
                        stringResource(R.string.rorg_install_verified_yes)
                    } else {
                        stringResource(R.string.rorg_install_verified_no)
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                OutlinedButton(
                    onClick = onVerify,
                    enabled = !isVerifying,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("rorg_gateway_verify_${gateway.gatewayId}"),
                ) {
                    Text(stringResource(R.string.rorg_install_action_verify))
                }
                TextButton(
                    onClick = onRequestRemove,
                    enabled = !isVerifying,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("rorg_gateway_remove_${gateway.gatewayId}"),
                ) {
                    Text(stringResource(R.string.rorg_install_action_remove_local))
                }
            }
            GatewayCredentialsSection(
                gatewayId = gateway.gatewayId,
                associations = associations,
                isBusy = isVerifying || isProvisioningBusy,
                onAddPat = onAddPat,
                onSync = onSyncCredentials,
                onRetryPendingRevocations = onRetryPendingRevocations,
                onValidate = onValidateCredential,
                onReplace = onReplaceCredential,
                onRevoke = onRevokeCredential,
            )
        }
    }
}

@Composable
private fun stepLabel(step: InstallationStep): String = when (step) {
    InstallationStep.CONNECT_ACCOUNT -> stringResource(R.string.rorg_install_step_connect_account)
    InstallationStep.CHECK_PREREQUISITES -> stringResource(R.string.rorg_install_step_check_prerequisites)
    InstallationStep.GENERATE_SECRETS -> stringResource(R.string.rorg_install_step_generate_secrets)
    InstallationStep.DEPLOY_RESOURCES -> stringResource(R.string.rorg_install_step_deploy_resources)
    InstallationStep.REGISTER_GATEWAY -> stringResource(R.string.rorg_install_step_register_gateway)
    InstallationStep.VERIFY_INSTALLATION -> stringResource(R.string.rorg_install_step_verify_installation)
    InstallationStep.OPTIONAL_PAT_PROVISION -> stringResource(R.string.rorg_install_step_optional_pat)
    InstallationStep.COMPLETE -> stringResource(R.string.rorg_install_step_complete)
}
