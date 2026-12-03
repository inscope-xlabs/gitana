package com.inscopexlabs.gitana.gitbridge.ui.policy

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig

/**
 * Policy & Repository Allow-List editor.
 *
 * Owner default P6: the Repository Allow-List may ONLY be modified here on Setup,
 * never from Session Plan review.
 */
@Composable
fun PolicyScreen(
    policyConfig: PolicyConfig,
    isBusy: Boolean,
    onAddRepository: (pattern: String, note: String) -> Unit,
    onRemoveRepository: (canonicalName: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var repoInput by remember { mutableStateOf("") }
    var noteInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Repository Allow-List Editor (fail-closed when empty)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Repository Allow-List (v${policyConfig.version})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Only canonical owner/repo identifiers listed here can be planned or accessed. Empty means fail-closed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = repoInput,
                    onValueChange = { repoInput = it },
                    label = { Text("Repository (owner/repo)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("allowlist_repo_input"),
                )
                OutlinedTextField(
                    value = noteInput,
                    onValueChange = { noteInput = it },
                    label = { Text("Optional Note") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("allowlist_note_input"),
                )
                Button(
                    onClick = {
                        val pattern = repoInput
                        val note = noteInput
                        repoInput = ""
                        noteInput = ""
                        onAddRepository(pattern, note)
                    },
                    enabled = !isBusy,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("allowlist_add_button"),
                ) {
                    Text(stringResource(R.string.setup_repo_add))
                }

                if (policyConfig.repositoryAllowList.entries.isEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("allowlist_empty_state"),
                    ) {
                        Text(
                            text = "No repositories allow-listed. All requests and session plans fail closed.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        policyConfig.repositoryAllowList.entries.forEach { entry ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("allowlist_item_${entry.canonicalName}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.canonicalName,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        if (entry.note.isNotBlank()) {
                                            Text(
                                                text = entry.note,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { onRemoveRepository(entry.canonicalName) },
                                        enabled = !isBusy,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("allowlist_remove_${entry.canonicalName}"),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_delete),
                                            contentDescription = "Remove ${entry.canonicalName}",
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Branch Rules Summary
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Branch Protection Rules",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "Default for unmatched branches: ${policyConfig.branchRules.defaultLevel.name}",
                    style = MaterialTheme.typography.bodySmall,
                )
                policyConfig.branchRules.rules.forEach { rule ->
                    Text(
                        text = "• ${rule.pattern} -> ${rule.level.name} (${rule.reason})",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }

        // Protected Paths Summary
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Protected Path Rules",
                    style = MaterialTheme.typography.titleMedium,
                )
                policyConfig.protectedPaths.rules.forEach { rule ->
                    Text(
                        text = "• ${rule.pattern} -> ${rule.mode.name} (${rule.reason})",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }

        // Confirmation Rules Summary
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Operation Confirmation Rules",
                    style = MaterialTheme.typography.titleMedium,
                )
                policyConfig.confirmationRules.rules.forEach { rule ->
                    Text(
                        text = "• ${rule.operation} -> ${rule.level.name}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}
