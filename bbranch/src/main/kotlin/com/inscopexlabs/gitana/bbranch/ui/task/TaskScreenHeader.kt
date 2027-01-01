package com.inscopexlabs.gitana.bbranch.ui.task

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.rorg.HandoffAccessResult
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceRecordBadge
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskHeader(
    task: ProvisionedTask,
    statusDisplay: String,
    recordVersion: Long?,
    primaryAction: TaskPrimaryAction?,
    busy: Boolean,
    onPrimaryAction: () -> Unit,
    committed: Boolean,
    onEditTask: () -> Unit,
    onCopyTask: () -> Unit,
    onOpenLedger: () -> Unit,
    onClose: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bbranch_task_header"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = task.title.ifBlank { task.taskId },
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("bbranch_task_title"),
                )
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .semantics(mergeDescendants = true) {}
                        .testTag("bbranch_task_status_label"),
                ) {
                    Text(
                        text = statusDisplay,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                TaskOptionsMenu(onOpenLedger = onOpenLedger, onDuplicateTask = onCopyTask)
            }
            WorkspaceRecordBadge(
                taskId = task.taskId,
                recordVersion = recordVersion,
                profile = TaskProfile.SINGLE_BRANCH,
            )
            Text(
                text = task.repository,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("bbranch_task_repository"),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                primaryAction?.let { action ->
                    Button(
                        onClick = onPrimaryAction,
                        enabled = !busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bbranch_task_primary_action"),
                    ) {
                        Text(primaryActionLabel(action))
                    }
                }
                // A committed task cannot be updated, so it offers a copy instead of a refusal later.
                OutlinedButton(
                    onClick = if (committed) onCopyTask else onEditTask,
                    enabled = !busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(if (committed) "bbranch_task_copy" else "bbranch_task_edit"),
                ) {
                    Text(
                        stringResource(
                            if (committed) R.string.bbranch_setup_copy_as_new else R.string.bbranch_task_edit,
                        ),
                    )
                }
                OutlinedButton(
                    onClick = onClose,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("bbranch_task_close"),
                ) {
                    Text(stringResource(R.string.bbranch_close))
                }
            }
        }
    }
}

@Composable
private fun TaskOptionsMenu(
    onOpenLedger: () -> Unit,
    onDuplicateTask: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier
                .size(48.dp)
                .testTag("bbranch_task_options"),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.bbranch_task_options),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.bbranch_workspace_duplicate)) },
                onClick = {
                    expanded = false
                    onDuplicateTask()
                },
                modifier = Modifier.testTag("bbranch_task_menu_duplicate"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.bbranch_task_menu_ledger)) },
                onClick = {
                    expanded = false
                    onOpenLedger()
                },
                modifier = Modifier.testTag("bbranch_task_menu_ledger"),
            )
        }
    }
}

/** The switch for automatic read-only access, and what the last handoff got. */
@Composable
internal fun RepositoryAccessRow(
    enabled: Boolean,
    busy: Boolean,
    result: HandoffAccessResult?,
    onEnabledChange: (Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.bbranch_task_access_switch),
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
                enabled = !busy,
                modifier = Modifier.testTag("bbranch_task_access_switch"),
            )
        }
        val status = when {
            !enabled -> stringResource(R.string.bbranch_task_access_off)
            result is HandoffAccessResult.Attached -> stringResource(
                if (result.shortened) {
                    R.string.bbranch_task_access_shortened
                } else {
                    R.string.bbranch_task_access_added
                },
                localTime(result.expiresAtIso),
            )
            result is HandoffAccessResult.TimeOver -> stringResource(R.string.bbranch_task_access_time_over)
            result is HandoffAccessResult.Unavailable ->
                stringResource(R.string.bbranch_task_access_unavailable, result.message)
            else -> stringResource(R.string.bbranch_task_access_on)
        }
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("bbranch_task_access_status"),
        )
    }
}

@Composable
internal fun primaryActionLabel(action: TaskPrimaryAction): String = when (action) {
    TaskPrimaryAction.COPY_HANDOFF -> stringResource(R.string.bbranch_task_primary_copy_handoff)
    TaskPrimaryAction.CHECK_DELIVERY -> stringResource(R.string.bbranch_task_primary_check_delivery)
    TaskPrimaryAction.COMMIT -> stringResource(R.string.bbranch_task_primary_commit)
    TaskPrimaryAction.COLLECT_FILES -> stringResource(R.string.bbranch_task_primary_collect_files)
}

@Composable
internal fun noticeText(notice: SetupNotice): String = when (notice) {
    SetupNotice.DRAFT_SAVED -> stringResource(R.string.bbranch_setup_notice_draft_saved)
    SetupNotice.CONNECTION_CHECKED -> stringResource(R.string.bbranch_setup_notice_connection)
    SetupNotice.TEMPLATE_APPLIED -> stringResource(R.string.bbranch_setup_notice_template)
    SetupNotice.TEMPLATE_SAVED -> stringResource(R.string.bbranch_setup_notice_template_saved)
    SetupNotice.CONTRACT_PUBLISHED -> stringResource(R.string.bbranch_setup_notice_contract)
    SetupNotice.TASK_PROVISIONED -> stringResource(R.string.bbranch_setup_notice_task_provisioned)
    SetupNotice.TASK_UPDATED -> stringResource(R.string.bbranch_setup_notice_task_updated)
    SetupNotice.INSTRUCTIONS_COPIED -> stringResource(R.string.bbranch_setup_notice_instructions_copied)
    SetupNotice.INSTRUCTIONS_SHARED -> stringResource(R.string.bbranch_setup_notice_instructions_shared)
    SetupNotice.AGENT_STARTED -> stringResource(R.string.bbranch_setup_notice_agent_started)
    SetupNotice.DELIVERY_COMMITTED -> stringResource(R.string.bbranch_setup_notice_delivery_committed)
    SetupNotice.ARCHIVE_VERIFIED -> stringResource(R.string.bbranch_setup_notice_archive_verified)
    SetupNotice.ARCHIVE_NOT_VERIFIED -> stringResource(R.string.bbranch_setup_notice_archive_not_verified)
    SetupNotice.BRANCH_DELETED -> stringResource(R.string.bbranch_setup_notice_branch_deleted)
    SetupNotice.TIER_A_ACCEPTED -> stringResource(R.string.bbranch_setup_notice_tier_a_accepted)
    SetupNotice.TIER_A_REFUSED -> stringResource(R.string.bbranch_setup_notice_tier_a_refused)
    SetupNotice.PATCH_ADMITTED -> stringResource(R.string.bbranch_setup_notice_patch_admitted)
    SetupNotice.PATCH_APPLIED -> stringResource(R.string.bbranch_setup_notice_patch_applied)
    SetupNotice.TOKEN_SAVED -> stringResource(R.string.bbranch_credential_notice_saved)
    SetupNotice.TOKEN_REMOVED -> stringResource(R.string.bbranch_credential_notice_removed)
    SetupNotice.TASK_EXPORTED_COPIED -> stringResource(R.string.bbranch_export_notice_copied)
    SetupNotice.TASK_EXPORTED_SHARED -> stringResource(R.string.bbranch_export_notice_shared)
}

internal fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

private fun localTime(iso: String): String = runCatching {
    DateTimeFormatter.ofPattern("d MMM HH:mm").withZone(ZoneId.systemDefault()).format(Instant.parse(iso))
}.getOrDefault(iso)
