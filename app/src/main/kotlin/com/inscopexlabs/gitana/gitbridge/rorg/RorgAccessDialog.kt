package com.inscopexlabs.gitana.gitbridge.rorg

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.inscopexlabs.gitana.gitbridge.ui.common.SensitiveClipboardCopier
import kotlinx.coroutines.launch

/**
 * Grants and revokes repository read access for one task or session.
 *
 * The instructions and the token are copied separately, so that the bearer token is never
 * part of the handoff text. Neither is kept once the dialog closes.
 */
@Composable
fun RorgAccessDialog(
    access: RorgTaskAccess,
    target: AccessTarget,
    clipboardCopier: SensitiveClipboardCopier,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var gateways by remember { mutableStateOf<List<AccessChoice>>(emptyList()) }
    var credentials by remember { mutableStateOf<List<AccessChoice>>(emptyList()) }
    var form by remember(target) { mutableStateOf(AccessForm(gatewayId = null, branch = target.branch)) }
    var issue by remember(target) { mutableStateOf<AccessIssue?>(null) }
    var status by remember(target) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(target) {
        gateways = runCatching { access.gateways() }.getOrDefault(emptyList())
        form = form.copy(gatewayId = gateways.singleOrNull()?.id)
    }
    LaunchedEffect(form.gatewayId, form.privateRepository) {
        val gatewayId = form.gatewayId
        credentials = if (gatewayId != null && form.privateRepository) {
            runCatching { access.credentials(gatewayId, target.repository) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Repository access") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(target.repository)
                if (gateways.isEmpty()) Text("No verified gateway. Install one in the RORG section first.")
                gateways.forEach { gateway ->
                    Choice(gateway.label, form.gatewayId == gateway.id) {
                        form = form.copy(gatewayId = gateway.id, credentialId = null)
                    }
                }
                OutlinedTextField(
                    value = form.branch,
                    onValueChange = { form = form.copy(branch = it) },
                    label = { Text("Branch") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = form.extraPaths,
                    onValueChange = { form = form.copy(extraPaths = it) },
                    label = {
                        Text(
                            when {
                                form.pasteMode -> "Files to paste (comma separated)"
                                target.defaultPaths.isEmpty() -> "Paths (comma separated)"
                                else -> "Extra paths"
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Toggle("Private repository", form.privateRepository) {
                    form = form.copy(privateRepository = it, credentialId = null)
                }
                if (form.privateRepository) {
                    Choice("Use the only eligible credential", form.credentialId == null) {
                        form = form.copy(credentialId = null)
                    }
                    credentials.forEach { credential ->
                        Choice(credential.label, form.credentialId == credential.id) {
                            form = form.copy(credentialId = credential.id)
                        }
                    }
                }
                Toggle("Link mode (agent cannot send headers, 15 minutes)", form.linkMode) {
                    form = form.copy(linkMode = it, pasteMode = false)
                    issue = null
                }
                Toggle("Paste mode (agent has no network access)", form.pasteMode) {
                    form = form.copy(pasteMode = it, linkMode = false)
                    issue = null
                }
                Button(
                    enabled = !busy && form.gatewayId != null,
                    onClick = {
                        busy = true
                        status = null
                        scope.launch {
                            issue = access.grant(target, form)
                            busy = false
                        }
                    },
                ) { Text(if (form.pasteMode) "Fetch files" else "Grant access") }
                when (val current = issue) {
                    is AccessIssue.Issued -> {
                        TextButton(onClick = {
                            val copied = clipboardCopier.copySensitive("RORG instructions", current.instructions)
                            status = if (copied) "Instructions copied." else "Copy failed."
                        }) { Text(if (form.pasteMode) "Copy file contents" else "Copy instructions") }
                        val token = current.token
                        if (token != null) {
                            TextButton(onClick = {
                                val copied = clipboardCopier.copySensitive("RORG token", token)
                                status = if (copied) "Token copied. Send it privately." else "Copy failed."
                            }) { Text("Copy access token") }
                        }
                    }
                    is AccessIssue.Refused -> Text(current.message)
                    null -> Unit
                }
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            val revoked = runCatching { access.revoke(target) }.isSuccess
                            issue = null
                            status = if (revoked) {
                                "Revocation requested. Unreachable gateways are retried."
                            } else {
                                "Revocation failed."
                            }
                        }
                    },
                ) { Text("Revoke access") }
                status?.let { Text(it) }
            }
        },
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(label)
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = checked, onCheckedChange = onChange)
        Text(label)
    }
}
