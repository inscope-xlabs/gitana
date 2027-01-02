package com.inscopexlabs.gitana.bbranch.setup.steps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.inscopexlabs.gitana.bbranch.setup.DraftSummary
import com.inscopexlabs.gitana.bbranch.setup.SetupIssue
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.setup.TaskTemplate

/**
 * The second step of the wizard: the title, the objective, the description, the template
 * and the checklist.
 */
@Composable
fun TaskStep(
    draft: TaskSetupDraft,
    templates: List<TaskTemplate>,
    drafts: List<DraftSummary>,
    issues: List<SetupIssue>,
    onTitleChanged: (String) -> Unit,
    onObjectiveChanged: (String) -> Unit,
    onDescriptionChanged: (String) -> Unit,
    onTemplateApplied: (String) -> Unit,
    onCopyFromDraft: (String) -> Unit,
    onCriterionAdded: (String) -> Unit,
    onCriterionChanged: (Int, String) -> Unit,
    onCriterionRemoved: (Int) -> Unit,
    onInputAdded: (String, String) -> Unit,
    onInputRemoved: (String) -> Unit,
    onSaveAsTemplate: (String) -> Unit,
    onSaveAsServiceType: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var criterion by remember { mutableStateOf("") }
    var inputPath by remember { mutableStateOf("") }
    var inputContent by remember { mutableStateOf("") }
    var templateName by remember { mutableStateOf("") }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SetupIssuesList(issues = issues)

        SetupSection(title = stringResource(R.string.bbranch_setup_step_task)) {
            OutlinedTextField(
                value = draft.title,
                onValueChange = onTitleChanged,
                label = { Text(stringResource(R.string.bbranch_setup_title_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_title_field"),
            )
            OutlinedTextField(
                value = draft.objective,
                onValueChange = onObjectiveChanged,
                label = { Text(stringResource(R.string.bbranch_setup_objective_label)) },
                minLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_objective_field"),
            )
            OutlinedTextField(
                value = draft.description,
                onValueChange = onDescriptionChanged,
                label = { Text(stringResource(R.string.bbranch_setup_task_description_label)) },
                supportingText = { Text(stringResource(R.string.bbranch_setup_task_description_help)) },
                minLines = 4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_task_description_field"),
            )
        }

        SetupSection(title = stringResource(R.string.bbranch_setup_template_heading)) {
            templates.forEach { template ->
                OutlinedButton(
                    onClick = { onTemplateApplied(template.id) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_template_" + template.id),
                ) {
                    Text(templateNameOf(template))
                }
            }
            val previous = drafts.filter { it.id != draft.id }
            if (previous.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.bbranch_setup_template_copy),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                previous.forEach { summary ->
                    OutlinedButton(
                        onClick = { onCopyFromDraft(summary.id) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bbranch_setup_copy_draft_" + summary.id),
                    ) {
                        Text(summary.title)
                    }
                }
            }
        }

        SetupSection(title = stringResource(R.string.bbranch_setup_criteria_heading)) {
            Text(
                text = stringResource(R.string.bbranch_setup_criteria_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            draft.successCriteria.forEachIndexed { index, criterion ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = criterion,
                        onValueChange = { value -> onCriterionChanged(index, value) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bbranch_setup_criterion_" + index),
                    )
                    TextButton(
                        onClick = { onCriterionRemoved(index) },
                        modifier = Modifier.testTag("bbranch_setup_criterion_remove_" + index),
                    ) {
                        Text(stringResource(R.string.bbranch_setup_criteria_remove))
                    }
                }
            }
            OutlinedTextField(
                value = criterion,
                onValueChange = { criterion = it },
                label = { Text(stringResource(R.string.bbranch_setup_criteria_add)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_criterion_field"),
            )
            OutlinedButton(
                onClick = {
                    onCriterionAdded(criterion)
                    criterion = ""
                },
                modifier = Modifier.testTag("bbranch_setup_criterion_add"),
            ) {
                Text(stringResource(R.string.bbranch_setup_criteria_add))
            }
        }

        SetupSection(title = stringResource(R.string.bbranch_setup_inputs_heading)) {
            Text(
                text = stringResource(R.string.bbranch_setup_inputs_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            draft.inputs.forEach { input ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_input_" + input.id),
                ) {
                    Text(
                        text = input.path,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = stringResource(R.string.bbranch_setup_inputs_help),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = { onInputRemoved(input.id) },
                        modifier = Modifier.testTag("bbranch_setup_input_remove_" + input.id),
                    ) {
                        Text(stringResource(R.string.bbranch_setup_input_remove))
                    }
                }
            }
            OutlinedTextField(
                value = inputPath,
                onValueChange = { inputPath = it },
                label = { Text(stringResource(R.string.bbranch_setup_input_path)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_input_path_field"),
            )
            OutlinedTextField(
                value = inputContent,
                onValueChange = { inputContent = it },
                label = { Text(stringResource(R.string.bbranch_setup_input_content)) },
                minLines = 2,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_input_content_field"),
            )
            OutlinedButton(
                onClick = {
                    onInputAdded(inputPath, inputContent)
                    inputPath = ""
                    inputContent = ""
                },
                modifier = Modifier.testTag("bbranch_setup_input_add"),
            ) {
                Text(stringResource(R.string.bbranch_setup_input_add))
            }
        }

        SetupSection(title = stringResource(R.string.bbranch_setup_save_template)) {
            OutlinedTextField(
                value = templateName,
                onValueChange = { templateName = it },
                label = { Text(stringResource(R.string.bbranch_setup_template_name)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_template_name_field"),
            )
            OutlinedButton(
                onClick = {
                    onSaveAsTemplate(templateName)
                    templateName = ""
                },
                modifier = Modifier.testTag("bbranch_setup_save_template_button"),
            ) {
                Text(stringResource(R.string.bbranch_setup_save_template))
            }
            Text(
                text = stringResource(R.string.bbranch_setup_service_type_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = {
                    onSaveAsServiceType(templateName)
                    templateName = ""
                },
                modifier = Modifier.testTag("bbranch_setup_save_service_type_button"),
            ) {
                Text(stringResource(R.string.bbranch_setup_save_service_type))
            }
        }
    }
}

/**
 * The name of the template, as the operator sees it.
 */
@Composable
private fun templateNameOf(template: TaskTemplate): String = when (template.id) {
    "single-document" -> stringResource(R.string.bbranch_setup_template_single_document)
    "source-file-and-config" -> stringResource(R.string.bbranch_setup_template_source_file_and_config)
    "multi-file-feature" -> stringResource(R.string.bbranch_setup_template_multi_file_feature)
    "data-or-config" -> stringResource(R.string.bbranch_setup_template_data_or_config)
    "blank" -> stringResource(R.string.bbranch_setup_template_blank)
    else -> if (template.serviceType) {
        stringResource(R.string.bbranch_setup_service_type_name, template.name)
    } else {
        template.name
    }
}
