package com.inscopexlabs.gitana.bbranch.setup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R

/**
 * Takes an assignment from a chat to a task: copy the first prompt, paste the three items it
 * returns, copy the merged second prompt, paste the task package and create the task. The task
 * is created as a draft that opens in the setup wizard; nothing is published from here.
 */
@Composable
internal fun TaskTemplateBuilderScreen(
    viewModel: TaskPackageImportViewModel,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var title by rememberSaveable { mutableStateOf("") }
    var objective by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }

    BackHandler(onBack = onClose)

    Column(modifier = modifier.fillMaxSize().testTag("bbranch_builder_screen")) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.bbranch_builder_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onClose,
                enabled = !state.busy,
                modifier = Modifier.heightIn(min = 48.dp).testTag("bbranch_builder_close"),
            ) {
                Text(stringResource(R.string.bbranch_close))
            }
        }

        val error = state.errorMessage ?: when (state.localError) {
            ImportLocalError.CLIPBOARD_EMPTY -> stringResource(R.string.bbranch_import_error_clipboard_empty)
            ImportLocalError.CLIPBOARD_COPY_FAILED ->
                stringResource(R.string.bbranch_import_error_clipboard_copy_failed)
            ImportLocalError.FILE_READ_FAILED -> stringResource(R.string.bbranch_import_error_file_read)
            null -> null
        }
        val notice = if (state.notice == ImportNotice.PROMPT_COPIED) {
            stringResource(R.string.bbranch_builder_copied)
        } else {
            null
        }
        // Outside the scrolling part, so that the result of a button is always in view.
        (error ?: notice)?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp).testTag("bbranch_builder_message"),
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Step(R.string.bbranch_builder_step_brief)
            OutlinedButton(
                onClick = { viewModel.copyPrompt(ChatTaskPrompts::brief) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("bbranch_builder_copy_brief"),
            ) {
                Text(stringResource(R.string.bbranch_builder_copy_brief))
            }

            Step(R.string.bbranch_builder_step_items)
            PasteField(viewModel, R.string.bbranch_builder_field_title, "title", title) { title = it }
            PasteField(viewModel, R.string.bbranch_builder_field_objective, "objective", objective) { objective = it }
            PasteField(viewModel, R.string.bbranch_builder_field_description, "description", description) {
                description = it
            }

            Step(R.string.bbranch_builder_step_template)
            OutlinedButton(
                onClick = { viewModel.copyPrompt { ChatTaskPrompts.template(title, objective, description) } },
                enabled = title.isNotBlank() && objective.isNotBlank() && description.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp).testTag("bbranch_builder_copy_template"),
            ) {
                Text(stringResource(R.string.bbranch_builder_copy_template))
            }

            Step(R.string.bbranch_builder_step_package)
            PasteField(
                viewModel,
                R.string.bbranch_builder_field_package,
                "package",
                state.inputText,
                viewModel::onInputChanged,
            )
        }

        Button(
            onClick = viewModel::createSingleTask,
            enabled = !state.busy && state.inputText.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .heightIn(min = 48.dp)
                .testTag("bbranch_builder_create"),
        ) {
            Text(stringResource(R.string.bbranch_builder_create))
        }
    }
}

@Composable
private fun Step(text: Int) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium,
    )
}

/** A text field with a button that replaces its content with the clipboard. */
@Composable
private fun PasteField(
    viewModel: TaskPackageImportViewModel,
    label: Int,
    tag: String,
    value: String,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        maxLines = 6,
        modifier = Modifier.fillMaxWidth().testTag("bbranch_builder_field_$tag"),
    )
    TextButton(
        onClick = { viewModel.clipboardText()?.let(onChange) },
        modifier = Modifier.heightIn(min = 48.dp).testTag("bbranch_builder_paste_$tag"),
    ) {
        Text(stringResource(R.string.bbranch_import_paste))
    }
}
