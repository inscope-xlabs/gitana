package com.inscopexlabs.gitana.bbranch.setup

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R
import java.io.ByteArrayOutputStream

/**
 * Screen for authoring and importing a `bbranch-task-package` JSON document as local drafts.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskPackageImportScreen(
    viewModel: TaskPackageImportViewModel,
    onClose: () -> Unit,
    onImportedSingle: (String) -> Unit,
    onImportedMultiple: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var building by rememberSaveable { mutableStateOf(false) }

    BackHandler {
        viewModel.reset()
        onClose()
    }

    LaunchedEffect(state.importedOutcome) {
        val outcome = state.importedOutcome ?: return@LaunchedEffect
        viewModel.consumeImportedOutcome()
        when (outcome) {
            is ImportOutcome.Single -> onImportedSingle(outcome.draftId)
            is ImportOutcome.Multiple -> onImportedMultiple()
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val loaded = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                val cap = TaskPackage.MAX_PACKAGE_BYTES + 1
                while (total < cap) {
                    val read = stream.read(buffer, 0, minOf(buffer.size, cap - total))
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    total += read
                }
                out.toString(Charsets.UTF_8.name())
            }
        }.getOrNull()
        if (loaded != null) {
            viewModel.onFileTextLoaded(loaded)
        } else {
            viewModel.onFileReadFailed()
        }
    }

    if (building) {
        TaskTemplateBuilderScreen(
            viewModel = viewModel,
            onClose = {
                viewModel.reset()
                building = false
            },
            modifier = modifier,
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("bbranch_import_screen"),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            tonalElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.bbranch_import_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        viewModel.reset()
                        onClose()
                    },
                    enabled = !state.busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_import_close"),
                ) {
                    Text(stringResource(R.string.bbranch_close))
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.busy) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_import_busy"),
                )
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.bbranch_import_prompt_heading),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = stringResource(R.string.bbranch_import_prompt_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = viewModel::copyPackagePrompt,
                        enabled = !state.busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_import_copy_prompt"),
                    ) {
                        Text(stringResource(R.string.bbranch_import_copy_prompt))
                    }
                }
            }

            state.notice?.let { notice ->
                val text = when (notice) {
                    ImportNotice.PROMPT_COPIED -> stringResource(R.string.bbranch_import_notice_prompt_copied)
                    ImportNotice.PASTED -> stringResource(R.string.bbranch_import_notice_pasted)
                    ImportNotice.FILE_LOADED -> stringResource(R.string.bbranch_import_notice_file_loaded)
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("bbranch_import_notice"),
                )
            }

            val resolvedError = state.errorMessage ?: when (state.localError) {
                ImportLocalError.CLIPBOARD_EMPTY -> stringResource(R.string.bbranch_import_error_clipboard_empty)
                ImportLocalError.CLIPBOARD_COPY_FAILED -> stringResource(R.string.bbranch_import_error_clipboard_copy_failed)
                ImportLocalError.FILE_READ_FAILED -> stringResource(R.string.bbranch_import_error_file_read)
                null -> null
            }

            resolvedError?.let { errorText ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_import_error"),
                ) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            OutlinedTextField(
                value = state.inputText,
                onValueChange = viewModel::onInputChanged,
                label = { Text(stringResource(R.string.bbranch_import_input_label)) },
                placeholder = { Text(stringResource(R.string.bbranch_import_input_hint)) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                minLines = 6,
                maxLines = 14,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_import_input"),
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = viewModel::pasteFromClipboard,
                    enabled = !state.busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_import_paste"),
                ) {
                    Text(stringResource(R.string.bbranch_import_paste))
                }
                OutlinedButton(
                    onClick = { filePicker.launch("*/*") },
                    enabled = !state.busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_import_choose_file"),
                ) {
                    Text(stringResource(R.string.bbranch_import_choose_file))
                }
                if (state.inputText.isNotEmpty()) {
                    TextButton(
                        onClick = viewModel::clearInput,
                        enabled = !state.busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_import_clear"),
                    ) {
                        Text(stringResource(R.string.bbranch_import_clear))
                    }
                }
            }

            OutlinedButton(
                onClick = {
                    viewModel.reset()
                    building = true
                },
                enabled = !state.busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_import_open_builder"),
            ) {
                Text(stringResource(R.string.bbranch_builder_open))
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            tonalElevation = 3.dp,
        ) {
            Button(
                onClick = viewModel::importPackage,
                enabled = !state.busy && state.inputText.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_import_submit"),
            ) {
                Text(stringResource(R.string.bbranch_import_submit))
            }
        }
    }
}
