package com.inscopexlabs.gitana.rorg.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.rorg.R
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.FormatErrorReason
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.RemoteErrorKind
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val CLOUDFLARE_API_TOKENS_URL = "https://dash.cloudflare.com/profile/api-tokens"
private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CredentialVaultScreen(
    viewModel: CredentialVaultViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    var showCfRevokeDialog by remember { mutableStateOf<CredentialMetadata?>(null) }
    var replaceTarget by remember { mutableStateOf<CredentialMetadata?>(null) }
    var deleteTarget by remember { mutableStateOf<CredentialMetadata?>(null) }
    var showGitHubForm by rememberSaveable { mutableStateOf(true) }
    var showCloudflareForm by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.rorg_vault_title)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { inner ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text(
                        text = stringResource(R.string.rorg_vault_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (state.submitting || state.loading) {
                    item {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                item {
                    AnimatedVisibility(visible = state.banner != null) {
                        state.banner?.let { banner ->
                            BannerCard(
                                banner = banner,
                                onDismiss = { viewModel.clearBanner() },
                            )
                        }
                    }
                }

                item {
                    AnimatedVisibility(visible = state.activeError != null) {
                        state.activeError?.let { err ->
                            ErrorCard(
                                err = err,
                                onDismiss = { viewModel.clearError() },
                            )
                        }
                    }
                }

                item {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                showGitHubForm = !showGitHubForm
                                if (showGitHubForm) showCloudflareForm = false
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("toggle_github_form_button"),
                        ) {
                            Text(stringResource(R.string.rorg_action_add_github))
                        }
                        OutlinedButton(
                            onClick = {
                                showCloudflareForm = !showCloudflareForm
                                if (showCloudflareForm) showGitHubForm = false
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("toggle_cloudflare_form_button"),
                        ) {
                            Text(stringResource(R.string.rorg_action_add_cloudflare))
                        }
                    }
                }

                item {
                    AnimatedVisibility(visible = showGitHubForm) {
                        GitHubPatForm(
                            submitting = state.submitting,
                            onSubmit = { token, repoId, label ->
                                viewModel.saveGitHubPat(token, repoId, label)
                            },
                        )
                    }
                }

                item {
                    AnimatedVisibility(visible = showCloudflareForm) {
                        CloudflareTokenForm(
                            submitting = state.submitting,
                            onSubmit = { token, label ->
                                viewModel.saveCloudflareToken(token, label)
                            },
                        )
                    }
                }

                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text(
                        text = stringResource(
                            R.string.rorg_section_saved_credentials,
                            state.credentials.size,
                        ),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = state.filter == CredentialFilter.ALL,
                            onClick = { viewModel.setFilter(CredentialFilter.ALL) },
                            label = { Text(stringResource(R.string.rorg_filter_all)) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("filter_all_chip"),
                        )
                        FilterChip(
                            selected = state.filter == CredentialFilter.GITHUB,
                            onClick = { viewModel.setFilter(CredentialFilter.GITHUB) },
                            label = { Text(stringResource(R.string.rorg_filter_github)) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("filter_github_chip"),
                        )
                        FilterChip(
                            selected = state.filter == CredentialFilter.CLOUDFLARE,
                            onClick = { viewModel.setFilter(CredentialFilter.CLOUDFLARE) },
                            label = { Text(stringResource(R.string.rorg_filter_cloudflare)) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("filter_cloudflare_chip"),
                        )
                    }
                }

                val visible = state.visibleCredentials
                if (visible.isEmpty() && !state.loading) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (state.credentials.isEmpty()) {
                                    stringResource(R.string.rorg_empty_credentials)
                                } else {
                                    stringResource(R.string.rorg_empty_filtered)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                } else {
                    items(visible, key = { it.id }) { meta ->
                        CredentialRow(
                            meta = meta,
                            submitting = state.submitting,
                            onAcceptRir006 = { viewModel.acceptRir006(meta.id) },
                            onCheckReadOnly = { viewModel.checkReadOnly(meta.id) },
                            onRevalidate = { viewModel.revalidate(meta.id) },
                            onReplace = { replaceTarget = meta },
                            onRevokeLocal = {
                                if (meta.kind == CredentialKind.CLOUDFLARE_API_TOKEN) {
                                    showCfRevokeDialog = meta
                                } else {
                                    viewModel.revokeLocal(meta.id)
                                }
                            },
                            onOpenCloudflareDashboard = {
                                try {
                                    val intent = Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse(CLOUDFLARE_API_TOKENS_URL),
                                    )
                                    context.startActivity(intent)
                                } catch (_: ActivityNotFoundException) {
                                    // Guidance text remains visible even if no browser is installed.
                                }
                            },
                            onDelete = { deleteTarget = meta },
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
                        fontWeight = FontWeight.Medium,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.revokeLocal(meta.id)
                        showCfRevokeDialog = null
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_cf_revoke_button"),
                ) { Text(stringResource(R.string.rorg_action_revoke_local)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { showCfRevokeDialog = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.rorg_action_cancel))
                }
            },
        )
    }

    replaceTarget?.let { meta ->
        ReplaceCredentialDialog(
            meta = meta,
            submitting = state.submitting,
            onDismiss = { replaceTarget = null },
            onConfirm = { newToken, newLabel ->
                viewModel.replaceCredential(meta, newToken, newLabel)
                replaceTarget = null
            },
        )
    }

    deleteTarget?.let { meta ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.rorg_delete_dialog_title)) },
            text = { Text(stringResource(R.string.rorg_delete_dialog_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.delete(meta.id)
                        deleteTarget = null
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_delete_button"),
                ) { Text(stringResource(R.string.rorg_action_delete)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteTarget = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.rorg_action_cancel)) }
            },
        )
    }
}

@Composable
private fun GitHubPatForm(
    submitting: Boolean,
    onSubmit: (token: String, repoId: String, label: String) -> Unit,
) {
    // Never rememberSaveable: saved instance state would hold the plaintext token.
    var token by remember { mutableStateOf("") }
    var repoId by rememberSaveable { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                stringResource(R.string.rorg_section_github_pat),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.rorg_pat_guidance),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("github_pat_input"),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = repoId,
                onValueChange = { repoId = it },
                label = { Text(stringResource(R.string.rorg_repo_label)) },
                placeholder = { Text(stringResource(R.string.rorg_repo_hint)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("github_repo_input"),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = label,
                onValueChange = { label = it },
                label = { Text(stringResource(R.string.rorg_display_name_label)) },
                placeholder = { Text(stringResource(R.string.rorg_display_name_hint)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("github_label_input"),
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    val submittedToken = token
                    val submittedLabel = label.ifBlank { repoId }
                    token = ""
                    onSubmit(submittedToken, repoId, submittedLabel)
                },
                enabled = !submitting && token.isNotBlank() && repoId.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("save_github_pat_button"),
            ) { Text(stringResource(R.string.rorg_action_save)) }
        }
    }
}

@Composable
private fun CloudflareTokenForm(
    submitting: Boolean,
    onSubmit: (token: String, label: String) -> Unit,
) {
    // Never rememberSaveable: saved instance state would hold the plaintext token.
    var token by remember { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                stringResource(R.string.rorg_section_cloudflare_token),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.rorg_cf_scope_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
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
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloudflare_token_input"),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = label,
                onValueChange = { label = it },
                label = { Text(stringResource(R.string.rorg_display_name_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloudflare_label_input"),
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    val submittedToken = token
                    val submittedLabel = label.ifBlank { "Cloudflare API token" }
                    token = ""
                    onSubmit(submittedToken, submittedLabel)
                },
                enabled = !submitting && token.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("save_cloudflare_token_button"),
            ) { Text(stringResource(R.string.rorg_action_save)) }
        }
    }
}

@Composable
private fun ReplaceCredentialDialog(
    meta: CredentialMetadata,
    submitting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (newToken: String, newLabel: String?) -> Unit,
) {
    var newToken by remember { mutableStateOf("") }
    var newLabel by remember { mutableStateOf(meta.label) }
    val isGitHub = meta.kind == CredentialKind.GITHUB_FINE_GRAINED_PAT

    AlertDialog(
        onDismissRequest = {
            newToken = ""
            onDismiss()
        },
        title = { Text(stringResource(R.string.rorg_replace_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (isGitHub) {
                        stringResource(
                            R.string.rorg_replace_dialog_body_github,
                            meta.canonicalRepoId ?: meta.repoId.orEmpty(),
                        )
                    } else {
                        stringResource(R.string.rorg_replace_dialog_body_cf)
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = newToken,
                    onValueChange = { newToken = it },
                    label = {
                        Text(
                            if (isGitHub) {
                                stringResource(R.string.rorg_pat_label)
                            } else {
                                stringResource(R.string.rorg_cf_token_label)
                            },
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("replace_token_input"),
                )
                OutlinedTextField(
                    value = newLabel,
                    onValueChange = { newLabel = it },
                    label = { Text(stringResource(R.string.rorg_display_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val submitted = newToken
                    newToken = ""
                    onConfirm(submitted, newLabel)
                },
                enabled = !submitting && newToken.isNotBlank(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_replace_button"),
            ) {
                Text(stringResource(R.string.rorg_action_replace))
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    newToken = ""
                    onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.rorg_action_cancel)) }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CredentialRow(
    meta: CredentialMetadata,
    submitting: Boolean,
    onAcceptRir006: () -> Unit,
    onCheckReadOnly: () -> Unit,
    onRevalidate: () -> Unit,
    onReplace: () -> Unit,
    onRevokeLocal: () -> Unit,
    onOpenCloudflareDashboard: () -> Unit,
    onDelete: () -> Unit,
) {
    val effectiveStatus = meta.effectiveStatus()
    val isTerminal = effectiveStatus == CredentialStatus.REVOKED_LOCAL ||
        effectiveStatus == CredentialStatus.REVOKED_UPSTREAM ||
        effectiveStatus == CredentialStatus.REPLACED

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("credential_card_${meta.id}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = meta.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(status = effectiveStatus)
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = when (meta.kind) {
                            CredentialKind.GITHUB_FINE_GRAINED_PAT ->
                                stringResource(R.string.rorg_credential_kind_github)
                            CredentialKind.CLOUDFLARE_API_TOKEN ->
                                stringResource(R.string.rorg_credential_kind_cloudflare)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = CredentialMetadata.MASKED_DISPLAY_VALUE,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            meta.canonicalRepoId?.let { repo ->
                Text(
                    text = stringResource(R.string.rorg_credential_repo_prefix, repo),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
            meta.githubAccountLogin?.let { login ->
                Text(
                    text = stringResource(R.string.rorg_credential_account_prefix, login),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (meta.permissionScope.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.rorg_credential_scope_prefix,
                        meta.permissionScope.joinToString(", "),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(R.string.rorg_credential_probe_prefix, meta.probeStatus.name),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.rorg_credential_created,
                    formatEpochMs(meta.createdAtEpochMs),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = meta.lastValidatedEpochMs?.let {
                    stringResource(R.string.rorg_credential_last_validated, formatEpochMs(it))
                } ?: stringResource(R.string.rorg_credential_never_validated),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            meta.expiresAtEpochMs?.let { exp ->
                Text(
                    text = stringResource(R.string.rorg_credential_expires, formatEpochMs(exp)),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (effectiveStatus == CredentialStatus.EXPIRED ||
                        effectiveStatus == CredentialStatus.EXPIRING_SOON
                    ) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            meta.replacesId?.let { oldId ->
                Text(
                    text = stringResource(R.string.rorg_credential_replaces, oldId),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            meta.replacedById?.let { newId ->
                Text(
                    text = stringResource(R.string.rorg_credential_replaced_by, newId),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (meta.kind == CredentialKind.GITHUB_FINE_GRAINED_PAT && !isTerminal) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (meta.rir006ProbesVerified && meta.rir006Accepted) {
                                    R.string.rorg_rir006_ready
                                } else {
                                    R.string.rorg_rir006_probe_limit_body
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        if (!meta.rir006ProbesVerified) {
                            OutlinedButton(
                                onClick = onCheckReadOnly,
                                enabled = !submitting,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("check_read_only_button_${meta.id}"),
                            ) {
                                Text(stringResource(R.string.rorg_rir006_check_button))
                            }
                        }
                        if (!meta.rir006Accepted) {
                            OutlinedButton(
                                onClick = onAcceptRir006,
                                enabled = !submitting,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("accept_rir006_button_${meta.id}"),
                            ) {
                                Text(stringResource(R.string.rorg_rir006_attestation_label))
                            }
                        }
                    }
                }
            }

            if (effectiveStatus == CredentialStatus.REVOKED_LOCAL &&
                meta.kind == CredentialKind.CLOUDFLARE_API_TOKEN
            ) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.rorg_cf_revoke_dashboard_guidance),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(
                    onClick = onOpenCloudflareDashboard,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.rorg_cf_revoke_dashboard_button))
                }
            }

            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!isTerminal) {
                    OutlinedButton(
                        onClick = onRevalidate,
                        enabled = !submitting,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("revalidate_button_${meta.id}"),
                    ) {
                        Text(stringResource(R.string.rorg_action_revalidate))
                    }
                    OutlinedButton(
                        onClick = onReplace,
                        enabled = !submitting,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("replace_button_${meta.id}"),
                    ) {
                        Text(stringResource(R.string.rorg_action_replace))
                    }
                    OutlinedButton(
                        onClick = onRevokeLocal,
                        enabled = !submitting,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("revoke_button_${meta.id}"),
                    ) {
                        Text(stringResource(R.string.rorg_action_revoke_local))
                    }
                }
                TextButton(
                    onClick = onDelete,
                    enabled = !submitting,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("delete_button_${meta.id}"),
                ) {
                    Text(stringResource(R.string.rorg_action_delete))
                }
            }
        }
    }
}

@Composable
private fun StatusPill(status: CredentialStatus) {
    val labelRes = when (status) {
        CredentialStatus.ACTIVE -> R.string.rorg_credential_status_active
        CredentialStatus.PENDING_VALIDATION -> R.string.rorg_credential_status_pending
        CredentialStatus.EXPIRING_SOON -> R.string.rorg_credential_status_expiring_soon
        CredentialStatus.EXPIRED -> R.string.rorg_credential_status_expired
        CredentialStatus.REPLACED -> R.string.rorg_credential_status_replaced
        CredentialStatus.INVALID -> R.string.rorg_credential_status_invalid
        CredentialStatus.REVOKED_LOCAL -> R.string.rorg_credential_status_revoked_local
        CredentialStatus.REVOKED_UPSTREAM -> R.string.rorg_credential_status_revoked
    }
    val container = when (status) {
        CredentialStatus.ACTIVE -> MaterialTheme.colorScheme.primaryContainer
        CredentialStatus.INVALID,
        CredentialStatus.EXPIRED -> MaterialTheme.colorScheme.errorContainer
        CredentialStatus.EXPIRING_SOON -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when (status) {
        CredentialStatus.ACTIVE -> MaterialTheme.colorScheme.onPrimaryContainer
        CredentialStatus.INVALID,
        CredentialStatus.EXPIRED -> MaterialTheme.colorScheme.onErrorContainer
        CredentialStatus.EXPIRING_SOON -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = container,
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun BannerCard(banner: UiBanner, onDismiss: () -> Unit) {
    val text = when (banner) {
        UiBanner.Saved -> stringResource(R.string.rorg_banner_saved)
        UiBanner.Replaced -> stringResource(R.string.rorg_banner_replaced)
        is UiBanner.ReadOnlyChecked -> banner.message
        UiBanner.Revalidated -> stringResource(R.string.rorg_banner_revalidated)
        UiBanner.Deleted -> stringResource(R.string.rorg_banner_deleted)
        is UiBanner.DeletedWithGateways -> stringResource(
            R.string.rorg_banner_deleted_with_gateways,
            banner.revokedCount,
            banner.pendingCount,
        )
        UiBanner.RevokedLocal -> stringResource(R.string.rorg_banner_revoked_local)
        is UiBanner.RevokedLocalWithGateways -> stringResource(
            R.string.rorg_banner_revoked_local_with_gateways,
            banner.revokedCount,
            banner.pendingCount,
        )
        is UiBanner.ValidationPassed ->
            stringResource(R.string.rorg_banner_validation_passed)
        UiBanner.ValidationFailed -> stringResource(R.string.rorg_banner_validation_failed)
    }
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.rorg_action_dismiss))
            }
        }
    }
}

@Composable
private fun ErrorCard(err: UiError, onDismiss: () -> Unit) {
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
            FormatErrorReason.DISPLAY_NAME_TOO_LONG ->
                stringResource(R.string.rorg_error_display_name_too_long)
            FormatErrorReason.REPO_MISMATCH_IMMUTABLE ->
                stringResource(R.string.rorg_error_repo_mismatch_immutable)
        }
        is UiError.Remote -> when (err.kind) {
            RemoteErrorKind.NETWORK -> stringResource(R.string.rorg_error_network)
            RemoteErrorKind.UNAUTHORIZED -> stringResource(R.string.rorg_error_unauthorized)
            RemoteErrorKind.FORBIDDEN -> stringResource(R.string.rorg_error_forbidden)
            RemoteErrorKind.NOT_FOUND -> stringResource(R.string.rorg_error_not_found)
            RemoteErrorKind.RATE_LIMITED -> stringResource(R.string.rorg_error_rate_limited)
            RemoteErrorKind.REPO_MISMATCH -> stringResource(R.string.rorg_error_repo_mismatch)
            RemoteErrorKind.WRITE_CAPABLE_DETECTED ->
                stringResource(R.string.rorg_error_write_capable)
            RemoteErrorKind.AMBIGUOUS_PROBE_RESPONSE ->
                stringResource(R.string.rorg_error_ambiguous_probe)
            RemoteErrorKind.UNEXPECTED -> stringResource(R.string.rorg_error_unexpected)
        }
    }
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.rorg_action_dismiss))
            }
        }
    }
}

private fun formatEpochMs(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs)
        .atZone(ZoneId.systemDefault())
        .format(DATE_FORMATTER)
