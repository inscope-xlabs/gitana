package com.inscopexlabs.gitana.rorg.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.rorg.R
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.FormatErrorReason
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.RemoteErrorKind

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CredentialVaultScreen(
    viewModel: CredentialVaultViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    var showCfRevokeDialog by remember { mutableStateOf<CredentialMetadata?>(null) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(title = {
                Text(stringResource(R.string.rorg_vault_title))
            })
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { inner ->
        Column(modifier = Modifier.padding(inner).padding(16.dp)) {

            Text(
                text = stringResource(R.string.rorg_vault_subtitle),
                style = MaterialTheme.typography.bodyMedium
            )

            Spacer(Modifier.height(12.dp))

            state.banner?.let { banner ->
                BannerCard(banner)
                Spacer(Modifier.height(8.dp))
            }

            state.activeError?.let { err ->
                ErrorCard(err)
                Spacer(Modifier.height(8.dp))
            }

            GitHubPatForm(
                submitting = state.submitting,
                onSubmit = { token, repoId -> viewModel.saveGitHubPat(token, repoId) }
            )

            Spacer(Modifier.height(16.dp))

            CloudflareTokenForm(
                submitting = state.submitting,
                onSubmit = { token -> viewModel.saveCloudflareToken(token) }
            )

            Spacer(Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.rorg_vault_title),
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(8.dp))

            if (state.credentials.isEmpty() && !state.loading) {
                Text(stringResource(R.string.rorg_empty_credentials))
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.credentials, key = { it.id }) { meta ->
                        CredentialRow(
                            meta = meta,
                            onAcceptRir006 = { viewModel.acceptRir006(meta.id) },
                            onRevokeLocal = {
                                if (meta.kind == CredentialKind.CLOUDFLARE_API_TOKEN) {
                                    showCfRevokeDialog = meta
                                } else {
                                    viewModel.revokeLocal(meta.id)
                                }
                            },
                            onDelete = { viewModel.delete(meta.id) }
                        )
                    }
                }
            }
        }
    }

    showCfRevokeDialog?.let { meta ->
        AlertDialog(
            onDismissRequest = { showCfRevokeDialog = null },
            title = { Text(stringResource(R.string.rorg_cf_revoke_local_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.rorg_cf_revoke_local_body))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.rorg_cf_revoke_dashboard_guidance),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.revokeLocal(meta.id)
                    showCfRevokeDialog = null
                }) { Text(stringResource(R.string.rorg_action_revoke_local)) }
            },
            dismissButton = {
                TextButton(onClick = { showCfRevokeDialog = null }) {
                    Text(stringResource(R.string.rorg_action_cancel))
                }
            }
        )
    }
}

@Composable
private fun GitHubPatForm(
    submitting: Boolean,
    onSubmit: (String, String) -> Unit
) {
    var token by rememberSaveable { mutableStateOf("") }
    var repoId by rememberSaveable { mutableStateOf("") }

    Card(colors = CardDefaults.cardColors()) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                stringResource(R.string.rorg_section_github_pat),
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text(stringResource(R.string.rorg_pat_label)) },
                placeholder = { Text(stringResource(R.string.rorg_pat_hint)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = repoId,
                onValueChange = { repoId = it },
                label = { Text(stringResource(R.string.rorg_repo_label)) },
                placeholder = { Text(stringResource(R.string.rorg_repo_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { onSubmit(token, repoId) },
                enabled = !submitting && token.isNotBlank() && repoId.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.rorg_action_save)) }
        }
    }
}

@Composable
private fun CloudflareTokenForm(
    submitting: Boolean,
    onSubmit: (String) -> Unit
) {
    var token by rememberSaveable { mutableStateOf("") }

    Card(colors = CardDefaults.cardColors()) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                stringResource(R.string.rorg_section_cloudflare_token),
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.rorg_cf_scope_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text(stringResource(R.string.rorg_cf_token_label)) },
                placeholder = { Text(stringResource(R.string.rorg_cf_token_hint)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { onSubmit(token) },
                enabled = !submitting && token.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.rorg_action_save)) }
        }
    }
}

@Composable
private fun CredentialRow(
    meta: CredentialMetadata,
    onAcceptRir006: () -> Unit,
    onRevokeLocal: () -> Unit,
    onDelete: () -> Unit
) {
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(meta.label, fontWeight = FontWeight.SemiBold)
                Text(
                    text = meta.status.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (meta.status) {
                        CredentialStatus.ACTIVE -> MaterialTheme.colorScheme.primary
                        CredentialStatus.INVALID -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            if (meta.kind == CredentialKind.GITHUB_FINE_GRAINED_PAT &&
                meta.probeStatus == ProbeStatus.PARTIAL &&
                !meta.rir006Accepted
            ) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.rorg_rir006_probe_limit_body),
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.rorg_rir006_transfer_blocked),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.height(4.dp))
                OutlinedButton(onClick = onAcceptRir006) {
                    Text(stringResource(R.string.rorg_rir006_attestation_label))
                }
            }

            if (meta.status == CredentialStatus.REVOKED_LOCAL &&
                meta.kind == CredentialKind.CLOUDFLARE_API_TOKEN
            ) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.rorg_cf_revoke_dashboard_guidance),
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (meta.status != CredentialStatus.REVOKED_LOCAL) {
                    OutlinedButton(onClick = onRevokeLocal) {
                        Text(stringResource(R.string.rorg_action_revoke_local))
                    }
                }
                TextButton(onClick = onDelete) {
                    Text(stringResource(R.string.rorg_action_delete))
                }
            }
        }
    }
}

@Composable
private fun BannerCard(banner: UiBanner) {
    val text = when (banner) {
        UiBanner.Saved -> stringResource(R.string.rorg_banner_saved)
        UiBanner.Deleted -> stringResource(R.string.rorg_banner_deleted)
        UiBanner.RevokedLocal -> stringResource(R.string.rorg_banner_revoked_local)
        is UiBanner.ValidationPassed ->
            stringResource(R.string.rorg_banner_validation_passed)
    }
    Card(colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.primaryContainer
    )) {
        Text(text, modifier = Modifier.padding(12.dp))
    }
}

@Composable
private fun ErrorCard(err: UiError) {
    val text = when (err) {
        is UiError.Format -> when (err.reason) {
            FormatErrorReason.EMPTY -> stringResource(R.string.rorg_error_pat_empty)
            FormatErrorReason.CLASSIC_PAT_REJECTED ->
                stringResource(R.string.rorg_error_pat_classic_rejected)
            FormatErrorReason.PAT_PREFIX_INVALID ->
                stringResource(R.string.rorg_error_pat_format_invalid)
            FormatErrorReason.PAT_TOO_SHORT ->
                stringResource(R.string.rorg_error_pat_format_invalid)
            FormatErrorReason.REPO_ID_MALFORMED ->
                stringResource(R.string.rorg_error_repo_id_invalid)
            FormatErrorReason.CLOUDFLARE_TOKEN_EMPTY ->
                stringResource(R.string.rorg_error_pat_empty)
        }
        is UiError.Remote -> when (err.kind) {
            RemoteErrorKind.NETWORK -> stringResource(R.string.rorg_error_network)
            RemoteErrorKind.UNAUTHORIZED -> stringResource(R.string.rorg_error_unauthorized)
            RemoteErrorKind.FORBIDDEN -> stringResource(R.string.rorg_error_forbidden)
            RemoteErrorKind.NOT_FOUND -> stringResource(R.string.rorg_error_not_found)
            RemoteErrorKind.RATE_LIMITED -> stringResource(R.string.rorg_error_rate_limited)
            RemoteErrorKind.UNEXPECTED -> stringResource(R.string.rorg_error_unexpected)
        }
    }
    Card(colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.errorContainer
    )) {
        Text(text, modifier = Modifier.padding(12.dp))
    }
}