package com.inscopexlabs.gitana.gitbridge.ui.credentials

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.ui.setup.SetupUiState

@Composable
fun CredentialsScreen(
    uiState: SetupUiState,
    onSavePat: (String) -> Unit,
    onRevokePat: () -> Unit,
    onSaveRelayConfig: (enabled: Boolean, connectUrl: String, deviceId: String) -> Unit,
    onSaveManualRelaySecret: (String) -> Unit,
    onGenerateRelaySecret: () -> Unit,
    onRotateRelaySecret: () -> Unit,
    onRevokeRelaySecret: () -> Unit,
    onShowRelayVerifier: () -> Unit,
    onDismissRelayVerifier: () -> Unit,
    onCopySecret: (String) -> Unit,
    onDismissGeneratedSecret: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var patInput by remember { mutableStateOf("") }
    var relayEnabled by rememberSaveable(uiState.relayConfig.enabled) { mutableStateOf(uiState.relayConfig.enabled) }
    var relayUrl by rememberSaveable(uiState.relayConfig.connectUrl) { mutableStateOf(uiState.relayConfig.connectUrl) }
    var relayDeviceId by rememberSaveable(uiState.relayConfig.deviceId) { mutableStateOf(uiState.relayConfig.deviceId) }
    var relaySecretInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // GitHub PAT Section (P9)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "GitHub Fine-Grained PAT",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Surface(
                        color = if (uiState.patProvisioned) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .semantics(mergeDescendants = true) {}
                            .testTag("pat_status_badge"),
                    ) {
                        Text(
                            text = if (uiState.patProvisioned) "Provisioned" else "Missing",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                Text(
                    text = "Encrypted in Android Keystore AES-256-GCM vault. Plaintext is never written to logs, Room, or backups.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = patInput,
                    onValueChange = { patInput = it },
                    label = { Text("GitHub PAT (github_pat_...)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pat_input"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            val value = patInput
                            patInput = ""
                            onSavePat(value)
                        },
                        enabled = !uiState.isBusy,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("pat_save_button"),
                    ) {
                        Text(stringResource(R.string.setup_pat_save))
                    }
                    OutlinedButton(
                        onClick = onRevokePat,
                        enabled = !uiState.isBusy && uiState.patProvisioned,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("pat_revoke_button"),
                    ) {
                        Text(stringResource(R.string.setup_pat_revoke))
                    }
                }
            }
        }

        // Optional Relay Transport & Device Credential Section
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Optional Relay Transport",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Disabled by default. Local HTTP loopback never depends on relay health.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = relayEnabled,
                        onCheckedChange = { relayEnabled = it },
                        modifier = Modifier.testTag("relay_enabled_switch"),
                    )
                }

                OutlinedTextField(
                    value = relayUrl,
                    onValueChange = { relayUrl = it },
                    label = { Text("Relay WebSocket URL (wss://.../device/connect)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("relay_url_input"),
                )

                OutlinedTextField(
                    value = relayDeviceId,
                    onValueChange = { relayDeviceId = it },
                    label = { Text("Device ID (dev_<id>)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("relay_device_id_input"),
                )

                Button(
                    onClick = { onSaveRelayConfig(relayEnabled, relayUrl, relayDeviceId) },
                    enabled = !uiState.isBusy,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("relay_save_button"),
                ) {
                    Text(stringResource(R.string.setup_relay_save))
                }

                Spacer(modifier = Modifier.width(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Relay Device Credential",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = if (uiState.relaySecretProvisioned) "Provisioned" else "Not provisioned",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (uiState.relaySecretProvisioned) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.testTag("relay_secret_status"),
                    )
                }

                OutlinedTextField(
                    value = relaySecretInput,
                    onValueChange = { relaySecretInput = it },
                    label = { Text("Existing Relay Device Secret (optional)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("relay_secret_input"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val value = relaySecretInput
                            relaySecretInput = ""
                            onSaveManualRelaySecret(value)
                        },
                        enabled = !uiState.isBusy,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("relay_secret_save_button"),
                    ) {
                        Text("Store Secret")
                    }
                    Button(
                        onClick = onGenerateRelaySecret,
                        enabled = !uiState.isBusy,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("relay_secret_generate_button"),
                    ) {
                        Text(stringResource(R.string.setup_relay_generate_secret))
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onRotateRelaySecret,
                        enabled = !uiState.isBusy && uiState.relaySecretProvisioned,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("relay_secret_rotate_button"),
                    ) {
                        Text(stringResource(R.string.setup_relay_rotate_secret))
                    }
                    OutlinedButton(
                        onClick = onRevokeRelaySecret,
                        enabled = !uiState.isBusy && uiState.relaySecretProvisioned,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("relay_secret_revoke_button"),
                    ) {
                        Text(stringResource(R.string.setup_relay_revoke_secret))
                    }
                }

                OutlinedButton(
                    onClick = onShowRelayVerifier,
                    enabled = !uiState.isBusy && uiState.relaySecretProvisioned,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("relay_verifier_show_button"),
                ) {
                    Text("Show relay verifier")
                }

                uiState.relayVerifier?.let { verifier ->
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("relay_verifier_card"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Relay verifier (safe to copy; register this on the relay):",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Text(
                                text = verifier,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.testTag("relay_verifier_value"),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onCopySecret(verifier) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("relay_verifier_copy_button"),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_copy),
                                        contentDescription = "Copy relay verifier",
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Copy")
                                }
                                TextButton(
                                    onClick = onDismissRelayVerifier,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("relay_verifier_dismiss_button"),
                                ) {
                                    Text("Dismiss")
                                }
                            }
                        }
                    }
                }

                uiState.generatedRelaySecret?.let { generated ->
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("relay_generated_secret_card"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "One-Time Relay Device Secret — register with relay now:",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                            Text(
                                text = generated,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onCopySecret(generated) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("relay_secret_copy_button"),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_copy),
                                        contentDescription = "Copy relay secret",
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Copy")
                                }
                                TextButton(
                                    onClick = onDismissGeneratedSecret,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("relay_secret_dismiss_button"),
                                ) {
                                    Text("Dismiss")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
