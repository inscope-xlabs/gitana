package com.inscopexlabs.gitana.bbranch.ui.ledger

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.ledger.AuditEntry
import com.inscopexlabs.gitana.bbranch.ledger.LedgerFormat

/**
 * The audit ledger of one task, on a screen of its own.
 *
 * The operator can read the entries (newest first), select one, several or all of them by
 * tapping, copy the selected entries, and export the whole ledger.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LedgerScreen(
    viewModel: LedgerViewModel,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("bbranch_ledger_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.bbranch_ledger_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_ledger_close"),
            ) {
                Text(stringResource(R.string.bbranch_ledger_back))
            }
        }

        state.verification?.let { verification ->
            val broken = verification.brokenAtSequence
            Text(
                text = if (broken == null) {
                    stringResource(R.string.bbranch_ledger_chain_intact, verification.checked, verification.unchained)
                } else {
                    stringResource(R.string.bbranch_ledger_chain_broken, broken)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (broken == null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
                modifier = Modifier.testTag("bbranch_ledger_chain_status"),
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = viewModel::selectAll,
                enabled = state.entries.isNotEmpty(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_ledger_select_all"),
            ) { Text(stringResource(R.string.bbranch_ledger_select_all)) }
            OutlinedButton(
                onClick = viewModel::clearSelection,
                enabled = state.selected.isNotEmpty(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_ledger_clear"),
            ) { Text(stringResource(R.string.bbranch_ledger_clear)) }
            Button(
                onClick = viewModel::copySelected,
                enabled = state.selected.isNotEmpty(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_ledger_copy"),
            ) { Text(stringResource(R.string.bbranch_ledger_copy_selected, state.selected.size)) }
            OutlinedButton(
                onClick = viewModel::export,
                enabled = state.entries.isNotEmpty(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_ledger_export"),
            ) { Text(stringResource(R.string.bbranch_ledger_export)) }
        }

        state.notice?.let { notice ->
            Text(
                text = noticeText(notice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("bbranch_ledger_notice"),
            )
        }

        when {
            !state.loaded -> Text(
                text = stringResource(R.string.bbranch_ledger_loading),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("bbranch_ledger_loading"),
            )
            state.entries.isEmpty() -> Text(
                text = stringResource(R.string.bbranch_ledger_empty),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("bbranch_ledger_empty"),
            )
            else -> LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("bbranch_ledger_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.entries, key = { it.sequence }) { entry ->
                    LedgerEntryRow(
                        entry = entry,
                        selected = entry.sequence in state.selected,
                        onToggle = { viewModel.toggle(entry.sequence) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LedgerEntryRow(
    entry: AuditEntry,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .testTag("bbranch_ledger_entry_${entry.sequence}"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
                modifier = Modifier.testTag("bbranch_ledger_check_${entry.sequence}"),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "#${entry.sequence}  ${LedgerFormat.timestamp(entry.recordedAtMillis)}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${entry.category.wireName} · ${entry.event} · ${entry.actor}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = entry.summary,
                    style = MaterialTheme.typography.bodyMedium,
                )
                entry.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun noticeText(notice: LedgerNotice): String = when (notice) {
    is LedgerNotice.Copied -> stringResource(R.string.bbranch_ledger_notice_copied, notice.count)
    LedgerNotice.CopyFailed -> stringResource(R.string.bbranch_ledger_notice_copy_failed)
    LedgerNotice.Exported -> stringResource(R.string.bbranch_ledger_notice_exported)
    LedgerNotice.ExportFailed -> stringResource(R.string.bbranch_ledger_notice_export_failed)
}
