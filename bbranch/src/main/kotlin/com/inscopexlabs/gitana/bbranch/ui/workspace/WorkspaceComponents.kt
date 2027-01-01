package com.inscopexlabs.gitana.bbranch.ui.workspace

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.application.AttemptSnapshot
import com.inscopexlabs.gitana.bbranch.application.BranchSnapshot
import com.inscopexlabs.gitana.bbranch.application.OperationSnapshot
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialRecoveryState
import com.inscopexlabs.gitana.bbranch.domain.TaskProfile
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * Editable file entry used by dossier create/freeze and response submission forms (UI-8, ADD-007).
 */
data class DossierDraftFile(
    val id: Int,
    val path: String,
    val content: String,
)

/**
 * Compact badge distinguishing `Automatic`, `Operator`, `Worker`, and `Recovery` actions (UI-4).
 */
@Composable
fun ActionOriginBadge(
    origin: ActionOrigin,
    modifier: Modifier = Modifier,
) {
    val (labelRes, containerColor, contentColor) = when (origin) {
        ActionOrigin.AUTOMATIC -> Triple(
            R.string.bbranch_workspace_origin_automatic,
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ActionOrigin.OPERATOR -> Triple(
            R.string.bbranch_workspace_origin_operator,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        ActionOrigin.WORKER -> Triple(
            R.string.bbranch_workspace_origin_worker,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        ActionOrigin.RECOVERY -> Triple(
            R.string.bbranch_workspace_origin_recovery,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.extraSmall,
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .testTag("bbranch_origin_badge_${origin.wireName}"),
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/**
 * Displays the workspace identity (`taskId`), optimistic-concurrency `record_version`, and profile (UI-1, UI-2).
 */
@Composable
fun WorkspaceRecordBadge(
    taskId: String,
    recordVersion: Long?,
    profile: TaskProfile,
    modifier: Modifier = Modifier,
) {
    val profileLabel = when (profile) {
        TaskProfile.SINGLE_BRANCH -> stringResource(R.string.bbranch_workspace_profile_single)
        TaskProfile.DOSSIER -> stringResource(R.string.bbranch_workspace_profile_dossier)
    }
    val text = if (recordVersion != null) {
        stringResource(R.string.bbranch_workspace_record_badge, taskId, recordVersion, profileLabel)
    } else {
        stringResource(R.string.bbranch_workspace_record_badge_no_version, taskId, profileLabel)
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = MaterialTheme.shapes.small,
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .testTag("bbranch_workspace_record_badge"),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/**
 * Scrollable §10.3 section chip bar hiding sections inapplicable to [profile] (`ARTIFACTS` hidden for `DOSSIER`).
 */
@Composable
fun WorkspaceSectionChipBar(
    profile: TaskProfile,
    selectedSection: WorkspaceSection?,
    onSectionSelected: (WorkspaceSection?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sections = remember(profile) { visibleWorkspaceSections(profile) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .testTag("bbranch_workspace_section_bar"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = selectedSection == null,
            onClick = { onSectionSelected(null) },
            label = { Text(stringResource(R.string.bbranch_workspace_section_all)) },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("bbranch_workspace_section_chip_all"),
        )
        sections.forEach { section ->
            FilterChip(
                selected = selectedSection == section,
                onClick = { onSectionSelected(section) },
                label = { Text(workspaceSectionLabel(section)) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("bbranch_workspace_section_chip_${section.wireName}"),
            )
        }
    }
}

/**
 * Section card container displaying an optional [ActionOriginBadge] alongside its §10.3 heading.
 */
@Composable
fun WorkspaceSectionCard(
    title: String,
    testTag: String,
    modifier: Modifier = Modifier,
    origin: ActionOrigin? = null,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag),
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
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                origin?.let { ActionOriginBadge(origin = it) }
            }
            content()
        }
    }
}

/**
 * Token-needed banner stating why work is paused and naming every waiting task (UI-7).
 */
@Composable
fun TokenWaitingBanner(
    waitingState: TokenWaitingBannerState,
    modifier: Modifier = Modifier,
) {
    if (!waitingState.isVisible) return
    val titleRes = when (waitingState.state) {
        CredentialRecoveryState.TOKEN_REJECTED -> R.string.bbranch_workspace_token_rejected_title
        CredentialRecoveryState.TOKEN_UNREADABLE -> R.string.bbranch_workspace_token_unreadable_title
        CredentialRecoveryState.MISSING_REPOSITORY_ACCESS -> R.string.bbranch_workspace_token_access_title
        else -> R.string.bbranch_workspace_token_needed_title
    }
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_token_waiting_banner"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(titleRes),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                ActionOriginBadge(origin = ActionOrigin.RECOVERY)
            }
            Text(
                text = stringResource(
                    R.string.bbranch_workspace_token_waiting_tasks,
                    waitingState.waitingTaskIds.joinToString(", "),
                ),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.testTag("bbranch_token_waiting_tasks"),
            )
        }
    }
}

/**
 * Renders branch snapshot facts inside a §10.3 `Branches` section.
 */
@Composable
fun BranchSnapshotSummary(
    branch: BranchSnapshot?,
    fallbackBranchName: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (branch == null && fallbackBranchName.isNullOrBlank()) {
            Text(
                text = stringResource(R.string.bbranch_workspace_empty_branches),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            WorkspaceMonoLine(
                label = stringResource(R.string.bbranch_workspace_branch_label),
                value = branch?.fullName ?: fallbackBranchName.orEmpty(),
            )
            if (branch != null) {
                WorkspaceMonoLine(
                    label = stringResource(R.string.bbranch_workspace_branch_state_label),
                    value = branch.state.name,
                )
                WorkspaceMonoLine(
                    label = stringResource(R.string.bbranch_workspace_branch_head_label),
                    value = branch.observedHead ?: branch.baseSha,
                )
            }
        }
    }
}

/**
 * Renders execution attempt rows inside a §10.3 `Execution` section.
 */
@Composable
fun AttemptsSnapshotList(
    attempts: List<AttemptSnapshot>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (attempts.isEmpty()) {
            Text(
                text = stringResource(R.string.bbranch_workspace_empty_attempts),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            attempts.forEach { attempt ->
                Text(
                    text = stringResource(
                        R.string.bbranch_workspace_attempt_summary,
                        attempt.attemptId,
                        attempt.state.name,
                        attempt.contractRevision,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("bbranch_workspace_attempt_${attempt.attemptId}"),
                )
            }
        }
    }
}

/**
 * Renders recent operation rows inside a §10.3 `History` section.
 */
@Composable
fun OperationsSnapshotList(
    operations: List<OperationSnapshot>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (operations.isEmpty()) {
            Text(
                text = stringResource(R.string.bbranch_workspace_empty_operations),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            operations.forEach { op ->
                Text(
                    text = stringResource(
                        R.string.bbranch_workspace_operation_summary,
                        op.operationType,
                        op.state.name,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("bbranch_workspace_operation_${op.operationId}"),
                )
            }
        }
    }
}

/**
 * Inline command envelope echo displaying the latest `taskId` / `expectedRecordVersion` / `attemptId` (UI-2).
 */
@Composable
fun LastCommandMetaLine(
    meta: WorkspaceCommandMeta,
    modifier: Modifier = Modifier,
) {
    val parts = buildList {
        add(meta.taskId)
        meta.expectedRecordVersion?.let { add("v$it") }
        meta.attemptId?.let { add("attempt=$it") }
    }
    Text(
        text = stringResource(R.string.bbranch_workspace_last_command, parts.joinToString(" · ")),
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.testTag("bbranch_workspace_last_command_meta"),
    )
}

/**
 * In-app dossier task creation & freeze card (UI-8, ADD-007, PIR-015).
 *
 * The operator token is passed straight through to `workflow.freeze(...)` and is never stored.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DossierCreateFreezeCard(
    initialRepositorySlug: String,
    operatorToken: String,
    busy: Boolean,
    onFreeze: (repository: RepositoryRef, contractText: String, files: Map<String, ByteArray>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var repoText by rememberSaveable(initialRepositorySlug) { mutableStateOf(initialRepositorySlug) }
    var contractText by rememberSaveable { mutableStateOf("") }
    var nextFileId by remember { mutableStateOf(1) }
    val draftFiles = remember { mutableStateListOf<DossierDraftFile>() }

    val contractPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        readUriText(context, uri)?.let { contractText = it }
    }
    val dossierFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = readUriText(context, uri) ?: return@rememberLauncherForActivityResult
        val name = resolveDisplayName(context, uri) ?: "dossier/file-${nextFileId}.txt"
        draftFiles += DossierDraftFile(id = nextFileId++, path = name, content = text)
    }

    val parsedRepo = parseRepositorySlug(repoText)

    WorkspaceSectionCard(
        title = stringResource(R.string.bbranch_dossier_freeze_heading),
        origin = ActionOrigin.OPERATOR,
        testTag = "v31_dossier_freeze_card",
        modifier = modifier,
    ) {
        Text(
            text = stringResource(R.string.bbranch_dossier_freeze_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = repoText,
            onValueChange = { repoText = it.trim() },
            label = { Text(stringResource(R.string.bbranch_dossier_repo_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("v31_freeze_repo_field"),
        )
        OutlinedTextField(
            value = contractText,
            onValueChange = { contractText = it },
            label = { Text(stringResource(R.string.bbranch_dossier_contract_label)) },
            minLines = 4,
            maxLines = 10,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("v31_freeze_contract_field"),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { contractPicker.launch("*/*") },
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("v31_freeze_load_contract_button"),
            ) {
                Text(stringResource(R.string.bbranch_dossier_load_contract_file))
            }
            OutlinedButton(
                onClick = {
                    draftFiles += DossierDraftFile(id = nextFileId++, path = "", content = "")
                },
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("v31_freeze_add_file_button"),
            ) {
                Text(stringResource(R.string.bbranch_dossier_add_file))
            }
            OutlinedButton(
                onClick = { dossierFilePicker.launch("*/*") },
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("v31_freeze_pick_file_button"),
            ) {
                Text(stringResource(R.string.bbranch_dossier_pick_file))
            }
        }
        if (draftFiles.isNotEmpty()) {
            Text(
                text = stringResource(R.string.bbranch_dossier_files_heading),
                style = MaterialTheme.typography.titleSmall,
            )
            draftFiles.forEachIndexed { index, file ->
                DossierDraftFileRow(
                    file = file,
                    tagPrefix = "v31_freeze_file_${index}",
                    onPathChanged = { updated -> draftFiles[index] = file.copy(path = updated) },
                    onContentChanged = { updated -> draftFiles[index] = file.copy(content = updated) },
                    onRemove = { draftFiles.removeAt(index) },
                )
            }
        }
        Button(
            onClick = {
                val repo = parsedRepo ?: return@Button
                val fileMap = linkedMapOf<String, ByteArray>()
                draftFiles.forEach { entry ->
                    val path = entry.path.trim()
                    if (path.isNotEmpty()) {
                        fileMap[path] = entry.content.toByteArray(Charsets.UTF_8)
                    }
                }
                onFreeze(repo, contractText, fileMap)
            },
            enabled = !busy && parsedRepo != null && contractText.isNotBlank() && operatorToken.isNotBlank(),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("v31_freeze_submit_button"),
        ) {
            Text(stringResource(R.string.bbranch_dossier_freeze_action))
        }
    }
}

/**
 * In-app dossier response issuance card (UI-8, ADD-007, PIR-015).
 */
@Composable
fun DossierIssueResponseCard(
    busy: Boolean,
    onIssue: (agentId: String, assignmentId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var agentId by rememberSaveable { mutableStateOf("") }
    var assignmentId by rememberSaveable { mutableStateOf("") }

    WorkspaceSectionCard(
        title = stringResource(R.string.bbranch_dossier_issue_heading),
        origin = ActionOrigin.OPERATOR,
        testTag = "v31_issue_response_card",
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = agentId,
            onValueChange = { agentId = it.trim() },
            label = { Text(stringResource(R.string.bbranch_dossier_agent_id_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("v31_issue_agent_id_field"),
        )
        OutlinedTextField(
            value = assignmentId,
            onValueChange = { assignmentId = it.trim() },
            label = { Text(stringResource(R.string.bbranch_dossier_assignment_id_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("v31_issue_assignment_id_field"),
        )
        Button(
            onClick = { onIssue(agentId, assignmentId) },
            enabled = !busy && agentId.isNotBlank() && assignmentId.isNotBlank(),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("v31_issue_response_button"),
        ) {
            Text(stringResource(R.string.bbranch_dossier_issue_action))
        }
    }
}

/**
 * In-app dossier response submission section for `ISSUED` / `IN_PROGRESS` responses (UI-3, UI-8, ADD-007).
 *
 * Deliberately does NOT offer an `agentVerified` checkbox because `V31WorkflowService.submitResponse`
 * ignores unverified agent self-check flags.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DossierSubmitResponseSection(
    responseId: String,
    busy: Boolean,
    onSubmit: (files: Map<String, ByteArray>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var nextFileId by remember(responseId) { mutableStateOf(1) }
    val files = remember(responseId) { mutableStateListOf<DossierDraftFile>() }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = readUriText(context, uri) ?: return@rememberLauncherForActivityResult
        val name = resolveDisplayName(context, uri) ?: "response-${nextFileId}.txt"
        files += DossierDraftFile(id = nextFileId++, path = name, content = text)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("v31_submit_section_$responseId"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.bbranch_dossier_submit_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            ActionOriginBadge(origin = ActionOrigin.WORKER)
        }
        Text(
            text = stringResource(R.string.bbranch_dossier_submit_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { files += DossierDraftFile(id = nextFileId++, path = "", content = "") },
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("v31_submit_add_file_$responseId"),
            ) {
                Text(stringResource(R.string.bbranch_dossier_add_file))
            }
            OutlinedButton(
                onClick = { filePicker.launch("*/*") },
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("v31_submit_pick_file_$responseId"),
            ) {
                Text(stringResource(R.string.bbranch_dossier_pick_file))
            }
        }
        files.forEachIndexed { index, file ->
            DossierDraftFileRow(
                file = file,
                tagPrefix = "v31_submit_file_${responseId}_${index}",
                onPathChanged = { updated -> files[index] = file.copy(path = updated) },
                onContentChanged = { updated -> files[index] = file.copy(content = updated) },
                onRemove = { files.removeAt(index) },
            )
        }
        val hasValidFile = files.any { it.path.isNotBlank() }
        Button(
            onClick = {
                val map = linkedMapOf<String, ByteArray>()
                files.forEach { entry ->
                    val path = entry.path.trim()
                    if (path.isNotEmpty()) {
                        map[path] = entry.content.toByteArray(Charsets.UTF_8)
                    }
                }
                onSubmit(map)
            },
            enabled = !busy && hasValidFile,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("v31_submit_response_$responseId"),
        ) {
            Text(stringResource(R.string.bbranch_dossier_submit_action))
        }
    }
}

@Composable
private fun DossierDraftFileRow(
    file: DossierDraftFile,
    tagPrefix: String,
    onPathChanged: (String) -> Unit,
    onContentChanged: (String) -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = file.path,
                    onValueChange = onPathChanged,
                    label = { Text(stringResource(R.string.bbranch_dossier_file_path_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("${tagPrefix}_path"),
                )
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("${tagPrefix}_remove"),
                ) {
                    Text(stringResource(R.string.bbranch_dossier_remove_file))
                }
            }
            OutlinedTextField(
                value = file.content,
                onValueChange = onContentChanged,
                label = { Text(stringResource(R.string.bbranch_dossier_file_content_label)) },
                minLines = 2,
                maxLines = 6,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${tagPrefix}_content"),
            )
        }
    }
}

@Composable
private fun WorkspaceMonoLine(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
fun workspaceSectionLabel(section: WorkspaceSection): String = when (section) {
    WorkspaceSection.OVERVIEW -> stringResource(R.string.bbranch_workspace_section_overview)
    WorkspaceSection.CONTRACT -> stringResource(R.string.bbranch_workspace_section_contract)
    WorkspaceSection.EXECUTION -> stringResource(R.string.bbranch_workspace_section_execution)
    WorkspaceSection.BRANCHES -> stringResource(R.string.bbranch_workspace_section_branches)
    WorkspaceSection.ARTIFACTS -> stringResource(R.string.bbranch_workspace_section_artifacts)
    WorkspaceSection.VALIDATION -> stringResource(R.string.bbranch_workspace_section_validation)
    WorkspaceSection.DELIVERY -> stringResource(R.string.bbranch_workspace_section_delivery)
    WorkspaceSection.HISTORY -> stringResource(R.string.bbranch_workspace_section_history)
    WorkspaceSection.ACTIONS -> stringResource(R.string.bbranch_workspace_section_actions)
}

internal fun parseRepositorySlug(raw: String): RepositoryRef? {
    val parts = raw.trim().split('/')
    if (parts.size != 2) return null
    val owner = parts[0].trim()
    val name = parts[1].trim()
    if (owner.isEmpty() || name.isEmpty()) return null
    return RepositoryRef(owner, name)
}

private fun readUriText(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
}.getOrNull()

private fun resolveDisplayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
    }
}.getOrNull()
