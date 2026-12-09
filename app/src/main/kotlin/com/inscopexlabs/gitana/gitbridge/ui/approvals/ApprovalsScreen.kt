package com.inscopexlabs.gitana.gitbridge.ui.approvals

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalChangePreview
import com.inscopexlabs.gitana.gitbridge.approval.PendingApprovalSnapshot

/**
 * The operator-facing list of pending approval requests.
 *
 * Standard 2 – Stage 4: The pending state is collected with
 *                       [collectAsStateWithLifecycle], so the screen stops observing
 *                       when it is not visible and the state it shows is the one the
 *                       ViewModel holds, not a copy that a configuration change
 *                       discards.
 * Standard 2 – Stage 5: The screen takes its ViewModel as a parameter and drives it
 *                       through its functions, so the whole flow is exercised by a
 *                       Compose UI test with a fake decider
 *                       ([ApprovalsScreenTest]).
 *
 * Each card shows what would change (plan task F5). Agent content is shown as data inside its
 * delimiters; content over 4096 bytes is shown only as size and digest until the operator
 * expands it (A-17, A-18).
 */
@Composable
fun ApprovalsScreen(
    viewModel: ApprovalsViewModel,
    modifier: Modifier = Modifier,
) {
    val pending by viewModel.pendingApprovals.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var notificationsGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsGranted = granted
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.approvals_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )

        if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.approvals_notification_permission_missing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("enable_notifications_button"),
                    ) {
                        Text(stringResource(R.string.approvals_enable_notifications))
                    }
                }
            }
        }

        if (pending.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("approvals_empty_state"),
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = stringResource(R.string.approvals_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.approvals_empty_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(pending, key = { it.summary.requestId }) { snapshot ->
                    ApprovalRequestCard(
                        snapshot = snapshot,
                        onApprove = { viewModel.approve(snapshot.summary.requestId) },
                        onDecline = { viewModel.decline(snapshot.summary.requestId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ApprovalRequestCard(
    snapshot: PendingApprovalSnapshot,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
) {
    val summary = snapshot.summary
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("approval_card_${summary.requestId}"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "${summary.operation.wireName} • ${summary.repo}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            summary.targetBranch?.let { branch ->
                Text(
                    text = "Branch: $branch",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            summary.targetPath?.let { path ->
                Text(
                    text = "Path: $path",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                text = summary.reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Principal: ${summary.principalId} (${summary.transport.name})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ChangePreview(summary.requestId, snapshot.changePreview)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            ) {
                OutlinedButton(
                    onClick = onDecline,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("approvals_decline_${summary.requestId}"),
                ) {
                    Text(stringResource(R.string.approval_action_decline))
                }
                Button(
                    onClick = onApprove,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("approvals_approve_${summary.requestId}"),
                ) {
                    Text(stringResource(R.string.approval_action_approve))
                }
            }
        }
    }
}

@Composable
private fun ChangePreview(requestId: String, preview: ApprovalChangePreview?) {
    if (preview == null) {
        Text(
            text = stringResource(R.string.approvals_preview_missing),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("approval_preview_missing_$requestId"),
        )
        return
    }
    var expanded by rememberSaveable(requestId) { mutableStateOf(false) }
    Column(
        modifier = Modifier.testTag("approval_preview_$requestId"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.approvals_preview_heading),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(preview.operationLabel, style = MaterialTheme.typography.bodyMedium)
        preview.baseBranch?.let { Text("Base branch: $it", style = MaterialTheme.typography.bodyMedium) }
        Text(preview.overwriteNote, style = MaterialTheme.typography.bodyMedium)
        preview.contentSha256?.let { digest ->
            val lineSummary = if (preview.removedLines > 0) {
                "+${preview.addedLines} / -${preview.removedLines} lines, ${preview.contentBytes} bytes"
            } else {
                "${preview.addedLines} lines, ${preview.contentBytes} bytes"
            }
            Text(
                text = lineSummary,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "SHA-256: $digest",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
        val content = when {
            !preview.isInlineTruncated -> preview.inlineUntrustedContent
            expanded -> preview.fullUntrustedContent
            else -> null
        }
        if (preview.inlineUntrustedContent != null) {
            Text(
                text = stringResource(R.string.approvals_untrusted_heading),
                style = MaterialTheme.typography.labelMedium,
            )
        }
        content?.let { UntrustedContent(requestId, it) }
        if (preview.isInlineTruncated) {
            if (!expanded) {
                Text(
                    text = stringResource(R.string.approvals_content_withheld),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("approval_expand_$requestId"),
            ) {
                Text(
                    stringResource(
                        if (expanded) R.string.approvals_collapse_content else R.string.approvals_expand_content,
                    ),
                )
            }
        }
    }
}

/** Agent/diff content as plain text in a box of bounded height. Long content is laid out in pieces. */
@Composable
private fun UntrustedContent(requestId: String, content: String) {
    val lines = remember(content) { content.lineSequence().flatMap { it.chunkedOrEmpty() }.toList() }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        LazyColumn(
            modifier = Modifier
                .heightIn(max = 320.dp)
                .padding(8.dp)
                .testTag("approval_content_$requestId"),
        ) {
            items(lines) { line ->
                val color = when {
                    line.startsWith("+ ") -> MaterialTheme.colorScheme.primary
                    line.startsWith("- ") -> MaterialTheme.colorScheme.error
                    line.startsWith("@@") || line.startsWith("--- ") || line.startsWith("+++ ") ->
                        MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall,
                    color = color,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

private fun String.chunkedOrEmpty(): Sequence<String> =
    if (isEmpty()) sequenceOf("") else chunkedSequence(CONTENT_PIECE_LENGTH)

private const val CONTENT_PIECE_LENGTH = 2_000
