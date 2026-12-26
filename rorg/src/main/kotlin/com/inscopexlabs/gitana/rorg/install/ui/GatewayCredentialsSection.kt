package com.inscopexlabs.gitana.rorg.install.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.rorg.R
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.TransferGateDecision
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialAssociation
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialStatus

/**
 * Compact Phase 5 credential provisioning section rendered inside each
 * registered gateway card, plus the Provision / Replace & Revoke dialogs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GatewayCredentialsSection(
    gatewayId: String,
    associations: List<GatewayCredentialAssociation>,
    isBusy: Boolean,
    onAddPat: () -> Unit,
    onSync: () -> Unit,
    onRetryPendingRevocations: () -> Unit,
    onValidate: (GatewayCredentialAssociation) -> Unit,
    onReplace: (GatewayCredentialAssociation) -> Unit,
    onRevoke: (GatewayCredentialAssociation) -> Unit,
) {
    val pendingRevokes = associations.count {
        it.status == GatewayCredentialStatus.REVOCATION_PENDING_SYNC
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            text = stringResource(R.string.rorg_prov_section_title, associations.size),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )

        if (pendingRevokes > 0) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rorg_prov_pending_revoke_banner_$gatewayId"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.rorg_prov_pending_revoke_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    OutlinedButton(
                        onClick = onRetryPendingRevocations,
                        enabled = !isBusy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("rorg_prov_retry_revocations_$gatewayId"),
                    ) {
                        Text(stringResource(R.string.rorg_prov_action_retry_revocations, pendingRevokes))
                    }
                }
            }
        }

        if (associations.isEmpty()) {
            Text(
                text = stringResource(R.string.rorg_prov_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            associations.forEach { assoc ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rorg_prov_assoc_${assoc.gatewayId}_${assoc.credentialId}"),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = assoc.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = stringResource(
                                    R.string.rorg_prov_version_prefix,
                                    assoc.credentialVersion,
                                    assoc.status.name,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = when (assoc.status) {
                                    GatewayCredentialStatus.ACTIVE -> MaterialTheme.colorScheme.primary
                                    GatewayCredentialStatus.REVOCATION_PENDING_SYNC,
                                    GatewayCredentialStatus.VALIDATION_FAILED,
                                    -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        Text(
                            text = stringResource(R.string.rorg_prov_repo_prefix, assoc.canonicalRepoId),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        assoc.lastError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (assoc.status != GatewayCredentialStatus.REVOKED) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (assoc.status != GatewayCredentialStatus.REVOCATION_PENDING_SYNC) {
                                    TextButton(
                                        onClick = { onValidate(assoc) },
                                        enabled = !isBusy,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("rorg_prov_validate_${assoc.credentialId}"),
                                    ) {
                                        Text(stringResource(R.string.rorg_prov_action_validate))
                                    }
                                    TextButton(
                                        onClick = { onReplace(assoc) },
                                        enabled = !isBusy,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("rorg_prov_replace_${assoc.credentialId}"),
                                    ) {
                                        Text(stringResource(R.string.rorg_prov_action_replace))
                                    }
                                }
                                TextButton(
                                    onClick = { onRevoke(assoc) },
                                    enabled = !isBusy,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("rorg_prov_revoke_${assoc.credentialId}"),
                                ) {
                                    Text(stringResource(R.string.rorg_prov_action_revoke))
                                }
                            }
                        }
                    }
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onAddPat,
                enabled = !isBusy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("rorg_prov_add_button_$gatewayId"),
            ) {
                Text(stringResource(R.string.rorg_prov_action_add))
            }
            TextButton(
                onClick = onSync,
                enabled = !isBusy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("rorg_prov_sync_button_$gatewayId"),
            ) {
                Text(stringResource(R.string.rorg_prov_action_sync))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProvisionPatDialog(
    dialogState: ProvisionDialogState,
    githubCredentials: List<CredentialMetadata>,
    onSelectCredential: (String) -> Unit,
    onConfirmRepoChanged: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val candidates = if (dialogState.replaceTarget != null) {
        githubCredentials.filter { it.canonicalRepoId == dialogState.replaceTarget.canonicalRepoId }
    } else {
        githubCredentials
    }
    val selectedMeta = candidates.firstOrNull { it.id == dialogState.selectedCredentialId }
    val gateDecision = selectedMeta?.transferGateDecision()
    val repoText = dialogState.replaceTarget?.canonicalRepoId
        ?: selectedMeta?.canonicalRepoId
        ?: ""
    val canSubmit = selectedMeta != null &&
        dialogState.repoConfirmed &&
        gateDecision == TransferGateDecision.ELIGIBLE

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("rorg_prov_dialog"),
        title = {
            Text(
                if (dialogState.replaceTarget != null) {
                    stringResource(R.string.rorg_prov_replace_dialog_title)
                } else {
                    stringResource(R.string.rorg_prov_dialog_title)
                },
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (candidates.isEmpty()) {
                    Text(
                        text = stringResource(R.string.rorg_prov_no_github_pats),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        candidates.forEach { cred ->
                            FilterChip(
                                selected = cred.id == dialogState.selectedCredentialId,
                                onClick = { onSelectCredential(cred.id) },
                                label = { Text("${cred.label} (${cred.canonicalRepoId ?: cred.repoId ?: ""})") },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("rorg_prov_pat_chip_${cred.id}"),
                            )
                        }
                    }

                    if (gateDecision == TransferGateDecision.BLOCKED_RIR006_UNVERIFIED) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                text = stringResource(R.string.rorg_prov_rir006_blocked_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    } else if (gateDecision == TransferGateDecision.BLOCKED_OWNER_ATTESTATION_REQUIRED) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                text = stringResource(R.string.rorg_prov_attestation_required_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }

                    if (repoText.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = dialogState.repoConfirmed,
                                onCheckedChange = onConfirmRepoChanged,
                                modifier = Modifier.testTag("rorg_prov_confirm_repo_checkbox"),
                            )
                            Text(
                                text = stringResource(R.string.rorg_prov_confirm_repo_label, repoText),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSubmit,
                enabled = canSubmit,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("rorg_prov_dialog_submit"),
            ) {
                Text(
                    if (dialogState.replaceTarget != null) {
                        stringResource(R.string.rorg_prov_action_replace)
                    } else {
                        stringResource(R.string.rorg_prov_action_add)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.rorg_action_cancel))
            }
        },
    )
}

@Composable
fun RevokeGatewayCredentialDialog(
    association: GatewayCredentialAssociation,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rorg_prov_revoke_dialog_title)) },
        text = { Text(stringResource(R.string.rorg_prov_revoke_dialog_body)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("rorg_prov_confirm_revoke_${association.credentialId}"),
            ) {
                Text(stringResource(R.string.rorg_prov_action_revoke))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.rorg_action_cancel))
            }
        },
    )
}
