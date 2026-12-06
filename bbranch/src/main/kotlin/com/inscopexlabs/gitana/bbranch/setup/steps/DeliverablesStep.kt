package com.inscopexlabs.gitana.bbranch.setup.steps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.setup.DraftDeliverable
import com.inscopexlabs.gitana.bbranch.setup.SetupIssue

/**
 * The third step of the wizard: the list of the files the task has to deliver.
 *
 * The step is the heart of the setup. Every row shows the path, the type, the validator
 * and the size cap of the file, and every problem of the path is shown next to it
 * (addendum, stage 2).
 */
@Composable
fun DeliverablesStep(
    deliverables: List<DraftDeliverable>,
    issues: List<SetupIssue>,
    onPathChanged: (Int, String) -> Unit,
    onRequiredChanged: (Int, Boolean) -> Unit,
    onDescriptionChanged: (Int, String) -> Unit,
    onMediaTypeChanged: (Int, String) -> Unit,
    onValidatorChanged: (Int, String) -> Unit,
    onMaxBytesChanged: (Int, String) -> Unit,
    onRemoved: (Int) -> Unit,
    onDuplicated: (Int) -> Unit,
    onMoved: (Int, Int) -> Unit,
    onAdded: (String) -> Unit,
    onBulkAdded: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var newPath by remember { mutableStateOf("") }
    var bulkPaths by remember { mutableStateOf("") }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SetupIssuesList(issues = issues)

        SetupSection(title = stringResource(R.string.bbranch_setup_deliverables_heading)) {
            Text(
                text = stringResource(R.string.bbranch_setup_deliverables_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            deliverables.forEachIndexed { index, deliverable ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_deliverable_" + index),
                ) {
                    OutlinedTextField(
                        value = deliverable.path,
                        onValueChange = { value -> onPathChanged(index, value) },
                        label = { Text(stringResource(R.string.bbranch_setup_add_file_hint)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bbranch_setup_deliverable_path_" + index),
                    )
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = deliverable.required,
                            onCheckedChange = { checked -> onRequiredChanged(index, checked) },
                            modifier = Modifier.testTag("bbranch_setup_deliverable_required_" + index),
                        )
                        Text(
                            text = stringResource(R.string.bbranch_setup_required),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    OutlinedTextField(
                        value = deliverable.description,
                        onValueChange = { value -> onDescriptionChanged(index, value) },
                        label = { Text(stringResource(R.string.bbranch_setup_description_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bbranch_setup_deliverable_description_" + index),
                    )
                    OutlinedTextField(
                        value = deliverable.mediaType.orEmpty(),
                        onValueChange = { value -> onMediaTypeChanged(index, value) },
                        label = { Text(stringResource(R.string.bbranch_setup_media_type_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bbranch_setup_deliverable_media_type_" + index),
                    )
                    OutlinedTextField(
                        value = deliverable.validator.orEmpty(),
                        onValueChange = { value -> onValidatorChanged(index, value) },
                        label = { Text(stringResource(R.string.bbranch_setup_validator_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bbranch_setup_deliverable_validator_" + index),
                    )
                    OutlinedTextField(
                        value = deliverable.maxBytes?.toString().orEmpty(),
                        onValueChange = { value -> onMaxBytesChanged(index, value) },
                        label = { Text(stringResource(R.string.bbranch_setup_max_bytes_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bbranch_setup_deliverable_max_bytes_" + index),
                    )
                    SetupButtonRow {
                        OutlinedButton(
                            onClick = { onMoved(index, -1) },
                            modifier = Modifier.testTag("bbranch_setup_deliverable_up_" + index),
                        ) {
                            Text(stringResource(R.string.bbranch_setup_move_up))
                        }
                        OutlinedButton(
                            onClick = { onMoved(index, 1) },
                            modifier = Modifier.testTag("bbranch_setup_deliverable_down_" + index),
                        ) {
                            Text(stringResource(R.string.bbranch_setup_move_down))
                        }
                        OutlinedButton(
                            onClick = { onDuplicated(index) },
                            modifier = Modifier.testTag("bbranch_setup_deliverable_duplicate_" + index),
                        ) {
                            Text(stringResource(R.string.bbranch_setup_duplicate))
                        }
                        OutlinedButton(
                            onClick = { onRemoved(index) },
                            modifier = Modifier.testTag("bbranch_setup_deliverable_remove_" + index),
                        ) {
                            Text(stringResource(R.string.bbranch_setup_remove))
                        }
                    }
                }
            }
            OutlinedTextField(
                value = newPath,
                onValueChange = { newPath = it },
                label = { Text(stringResource(R.string.bbranch_setup_add_file)) },
                supportingText = { Text(stringResource(R.string.bbranch_setup_add_file_hint)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_new_path_field"),
            )
            OutlinedButton(
                onClick = {
                    onAdded(newPath)
                    newPath = ""
                },
                modifier = Modifier.testTag("bbranch_setup_add_file_button"),
            ) {
                Text(stringResource(R.string.bbranch_setup_add_file))
            }
            OutlinedTextField(
                value = bulkPaths,
                onValueChange = { bulkPaths = it },
                label = { Text(stringResource(R.string.bbranch_setup_bulk_add)) },
                supportingText = { Text(stringResource(R.string.bbranch_setup_bulk_add_hint)) },
                minLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_bulk_field"),
            )
            OutlinedButton(
                onClick = {
                    onBulkAdded(bulkPaths)
                    bulkPaths = ""
                },
                modifier = Modifier.testTag("bbranch_setup_bulk_button"),
            ) {
                Text(stringResource(R.string.bbranch_setup_bulk_add))
            }
        }

        SetupPathTree(paths = deliverables.map { it.path }.filter { it.isNotBlank() })
    }
}
