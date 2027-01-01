package com.inscopexlabs.gitana.bbranch.ui.dashboard

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.ui.HomeTaskItem
import com.inscopexlabs.gitana.bbranch.ui.HomeTaskKind

/**
 * Search bar, sort selector, and scrollable §10.2 filter chips for the Build Branch dashboard.
 */
@Composable
fun DashboardControlsHeader(
    query: DashboardQueryState,
    counts: DashboardCounts,
    onSearchQueryChanged: (String) -> Unit,
    onFilterSelected: (DashboardFilter) -> Unit,
    onSortSelected: (DashboardSort) -> Unit,
    modifier: Modifier = Modifier,
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query.searchQuery,
                onValueChange = onSearchQueryChanged,
                placeholder = {
                    Text(
                        text = stringResource(R.string.bbranch_dashboard_search_placeholder),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                singleLine = true,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                    )
                },
                trailingIcon = if (query.searchQuery.isNotEmpty()) {
                    {
                        IconButton(
                            onClick = { onSearchQueryChanged("") },
                            modifier = Modifier.testTag("bbranch_dashboard_search_clear"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.bbranch_dashboard_search_clear),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_dashboard_search"),
            )

            Box {
                OutlinedButton(
                    onClick = { sortMenuExpanded = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_dashboard_sort_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Sort,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = sortLabel(query.sort),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                DropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { sortMenuExpanded = false },
                    modifier = Modifier.testTag("bbranch_dashboard_sort_menu"),
                ) {
                    DashboardSort.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(sortLabel(option)) },
                            leadingIcon = if (option == query.sort) {
                                {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                sortMenuExpanded = false
                                onSortSelected(option)
                            },
                            modifier = Modifier.testTag("bbranch_dashboard_sort_" + option.wireName),
                        )
                    }
                }
            }
        }

        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bbranch_dashboard_filters"),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(items = DashboardFilter.entries, key = { it.wireName }) { filter ->
                val count = counts[filter]
                FilterChip(
                    selected = query.filter == filter,
                    onClick = { onFilterSelected(filter) },
                    label = {
                        Text(
                            text = if (count > 0 || filter == query.filter) {
                                stringResource(
                                    R.string.bbranch_dashboard_filter_with_count,
                                    filterLabel(filter),
                                    count,
                                )
                            } else {
                                filterLabel(filter)
                            },
                            maxLines = 1,
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_filter_" + filter.wireName),
                )
            }
        }
    }
}

/**
 * Enriched dashboard task card displaying title, repository, profile, phase, status badge,
 * last activity, derived attention summary, and safe archive/unarchive or draft actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardTaskCard(
    item: HomeTaskItem,
    onOpen: () -> Unit,
    onRequestExport: () -> Unit,
    onRequestDiscard: () -> Unit,
    onRequestArchive: () -> Unit,
    onRequestUnarchive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayTitle = item.title.ifBlank { stringResource(R.string.bbranch_home_untitled) }
    val displayRepository = item.repository.ifBlank { stringResource(R.string.bbranch_home_repository_unset) }
    val (statusContainer, statusContent) = when (item.statusLabel) {
        TaskStatusLabel.DRAFT -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        TaskStatusLabel.PROVISIONED -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        TaskStatusLabel.SUBMITTED -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        TaskStatusLabel.COMMITTED -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        TaskStatusLabel.ABORTED -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }
    val hasAttention = item.attentionReasons.isNotEmpty()
    val relativeActivity = remember(item.updatedAtMillis) {
        formatLastActivity(item.updatedAtMillis)
    }

    Card(
        onClick = onOpen,
        colors = CardDefaults.cardColors(
            containerColor = if (item.archived) {
                MaterialTheme.colorScheme.surfaceContainerLowest
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_home_item_" + item.id),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("bbranch_home_title_" + item.id),
                    )
                    Text(
                        text = displayRepository,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("bbranch_home_repo_" + item.id),
                    )
                }
                Surface(
                    color = statusContainer,
                    contentColor = statusContent,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = item.statusLabel.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("bbranch_home_status_" + item.id),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.profile.dashboardLabel(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.testTag("bbranch_home_profile_" + item.id),
                )
                Text(
                    text = "·",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                )
                Text(
                    text = phaseLabel(item.phase),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.testTag("bbranch_home_phase_" + item.id),
                )
                if (item.archived) {
                    Text(
                        text = "·",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    Text(
                        text = stringResource(R.string.bbranch_dashboard_badge_archived),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        modifier = Modifier.testTag("bbranch_home_archived_" + item.id),
                    )
                }
                if (relativeActivity != null) {
                    Text(
                        text = "·",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    Text(
                        text = stringResource(R.string.bbranch_dashboard_last_activity, relativeActivity),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .testTag("bbranch_home_activity_" + item.id),
                    )
                }
            }

            if (hasAttention) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_home_attention_" + item.id),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = stringResource(R.string.bbranch_dashboard_attention_cd),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = item.attentionReasons.joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            val showDraftActions = item.kind == HomeTaskKind.DRAFT
            val showArchiveAction = item.canToggleArchive
            if (showDraftActions || showArchiveAction) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showDraftActions) {
                        TextButton(
                            onClick = onRequestExport,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("bbranch_draft_export_" + item.id),
                        ) {
                            Text(text = stringResource(R.string.bbranch_export_task))
                        }
                        TextButton(
                            onClick = onRequestDiscard,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("bbranch_draft_discard_" + item.id),
                        ) {
                            Text(
                                text = stringResource(R.string.bbranch_setup_discard),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    if (showArchiveAction) {
                        if (item.archived) {
                            TextButton(
                                onClick = onRequestUnarchive,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("bbranch_task_unarchive_" + item.id),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Unarchive,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(R.string.bbranch_dashboard_unarchive),
                                    modifier = Modifier.padding(start = 6.dp),
                                )
                            }
                        } else {
                            TextButton(
                                onClick = onRequestArchive,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("bbranch_task_archive_" + item.id),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Archive,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(R.string.bbranch_dashboard_archive),
                                    modifier = Modifier.padding(start = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Empty state shown when tasks exist, but none match the active filter or search query.
 */
@Composable
fun DashboardFilteredEmptyCard(
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_home_filtered_empty"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.bbranch_dashboard_filtered_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onClearFilters,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_dashboard_clear_filters"),
            ) {
                Text(stringResource(R.string.bbranch_dashboard_clear_filters))
            }
        }
    }
}

/**
 * Confirmation dialog explaining that archiving only hides a terminal task and deletes nothing (UI-5, Q16 A).
 */
@Composable
fun ArchiveTaskDialog(
    taskTitle: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("bbranch_archive_task_dialog"),
        title = { Text(stringResource(R.string.bbranch_dashboard_archive_title)) },
        text = { Text(stringResource(R.string.bbranch_dashboard_archive_body, taskTitle)) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_archive_task_confirm"),
            ) {
                Text(stringResource(R.string.bbranch_dashboard_archive))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_archive_task_cancel"),
            ) {
                Text(stringResource(R.string.bbranch_cancel))
            }
        },
    )
}


@Composable
private fun filterLabel(filter: DashboardFilter): String = when (filter) {
    DashboardFilter.ALL -> stringResource(R.string.bbranch_dashboard_filter_all)
    DashboardFilter.DRAFTS -> stringResource(R.string.bbranch_dashboard_filter_drafts)
    DashboardFilter.ACTIVE -> stringResource(R.string.bbranch_dashboard_filter_active)
    DashboardFilter.AWAITING_WORKER -> stringResource(R.string.bbranch_dashboard_filter_awaiting_worker)
    DashboardFilter.AWAITING_REVIEW -> stringResource(R.string.bbranch_dashboard_filter_awaiting_review)
    DashboardFilter.NEEDS_ATTENTION -> stringResource(R.string.bbranch_dashboard_filter_needs_attention)
    DashboardFilter.COMPLETED -> stringResource(R.string.bbranch_dashboard_filter_completed)
    DashboardFilter.ABORTED -> stringResource(R.string.bbranch_dashboard_filter_aborted)
    DashboardFilter.ARCHIVED -> stringResource(R.string.bbranch_dashboard_filter_archived)
}

@Composable
private fun sortLabel(sort: DashboardSort): String = when (sort) {
    DashboardSort.LAST_ACTIVITY -> stringResource(R.string.bbranch_dashboard_sort_last_activity)
    DashboardSort.TITLE -> stringResource(R.string.bbranch_dashboard_sort_title)
    DashboardSort.REPOSITORY -> stringResource(R.string.bbranch_dashboard_sort_repository)
}

@Composable
private fun phaseLabel(phase: TaskPhase): String = when (phase) {
    TaskPhase.DRAFT -> stringResource(R.string.bbranch_dashboard_phase_draft)
    TaskPhase.FROZEN -> stringResource(R.string.bbranch_dashboard_phase_frozen)
    TaskPhase.ACTIVE -> stringResource(R.string.bbranch_dashboard_phase_active)
    TaskPhase.COLLECTING -> stringResource(R.string.bbranch_dashboard_phase_collecting)
    TaskPhase.DELIVERING -> stringResource(R.string.bbranch_dashboard_phase_delivering)
    TaskPhase.COMPLETE -> stringResource(R.string.bbranch_dashboard_phase_complete)
    TaskPhase.ABORTED -> stringResource(R.string.bbranch_dashboard_phase_aborted)
}

private fun formatLastActivity(updatedAtMillis: Long): String? {
    if (updatedAtMillis <= 0L) return null
    val now = System.currentTimeMillis()
    return runCatching {
        DateUtils.getRelativeTimeSpanString(
            updatedAtMillis,
            now,
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE,
        ).toString()
    }.getOrNull()
}
