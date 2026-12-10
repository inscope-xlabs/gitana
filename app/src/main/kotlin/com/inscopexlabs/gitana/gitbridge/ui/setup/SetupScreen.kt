package com.inscopexlabs.gitana.gitbridge.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.selftest.DiagnosticStatus
import com.inscopexlabs.gitana.gitbridge.selftest.SelfTestCheck
import com.inscopexlabs.gitana.gitbridge.ui.common.SensitiveClipboardCopier
import com.inscopexlabs.gitana.gitbridge.ui.credentials.CredentialsScreen
import com.inscopexlabs.gitana.gitbridge.ui.policy.PolicyScreen

@Composable
fun SetupScreen(
    viewModel: SetupViewModel,
    clipboardCopier: SensitiveClipboardCopier,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.setup_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )

        ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 0.dp) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text(stringResource(R.string.setup_tab_credentials)) },
                modifier = Modifier.testTag("setup_tab_credentials"),
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text(stringResource(R.string.setup_tab_policy)) },
                modifier = Modifier.testTag("setup_tab_policy"),
            )
            Tab(
                selected = selectedTab == 2,
                onClick = { selectedTab = 2 },
                text = { Text(stringResource(R.string.setup_tab_channels)) },
                modifier = Modifier.testTag("setup_tab_channels"),
            )
            Tab(
                selected = selectedTab == 3,
                onClick = { selectedTab = 3 },
                text = { Text(stringResource(R.string.setup_tab_diagnostics)) },
                modifier = Modifier.testTag("setup_tab_diagnostics"),
            )
        }

        state.errorMessage?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("setup_error_banner"),
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        state.statusMessage?.let { status ->
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("setup_status_banner"),
            ) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (selectedTab) {
                0 -> CredentialsScreen(
                    uiState = state,
                    onSavePat = viewModel::saveGitHubPat,
                    onRevokePat = viewModel::revokeGitHubPat,
                    onSaveRelayConfig = viewModel::saveRelayConfig,
                    onSaveManualRelaySecret = viewModel::saveManualRelaySecret,
                    onGenerateRelaySecret = viewModel::generateRelaySecret,
                    onRotateRelaySecret = viewModel::rotateRelaySecret,
                    onRevokeRelaySecret = viewModel::revokeRelaySecret,
                    onShowRelayVerifier = viewModel::showRelayVerifier,
                    onDismissRelayVerifier = viewModel::dismissRelayVerifier,
                    onCopySecret = { secret ->
                        clipboardCopier.copySensitive("Gitana Relay Device Secret", secret)
                    },
                    onDismissGeneratedSecret = viewModel::dismissGeneratedRelaySecret,
                )

                1 -> PolicyScreen(
                    policyConfig = state.policyConfig,
                    isBusy = state.isBusy,
                    onAddRepository = viewModel::addAllowListRepository,
                    onRemoveRepository = viewModel::removeAllowListRepository,
                )

                2 -> ChannelQualificationSection(
                    state = state,
                    onRecord = viewModel::recordChannelQualification,
                )

                3 -> SelfTestDiagnosticsSection(
                    state = state,
                    onRunSelfTest = { viewModel.runSelfTest(probeRelayHealth = true) },
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SelfTestDiagnosticsSection(
    state: SetupUiState,
    onRunSelfTest: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = onRunSelfTest,
            enabled = !state.isBusy,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("selftest_run_button"),
        ) {
            Text(stringResource(R.string.setup_run_selftest))
        }

        val report = state.selfTestReport
        if (report == null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Run Self-Test to inspect Keystore vault, repository allow-list, local HTTP listener, validated network capability, and relay readiness.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            report.checks.forEach { check ->
                SelfTestCheckCard(check)
            }
        }
    }
}

@Composable
private fun SelfTestCheckCard(check: SelfTestCheck) {
    val badgeColor = when (check.status) {
        DiagnosticStatus.PASS -> MaterialTheme.colorScheme.primaryContainer
        DiagnosticStatus.WARN -> MaterialTheme.colorScheme.tertiaryContainer
        DiagnosticStatus.FAIL -> MaterialTheme.colorScheme.errorContainer
        DiagnosticStatus.SKIPPED -> MaterialTheme.colorScheme.surfaceVariant
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("selftest_check_${check.id}"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = check.title,
                    style = MaterialTheme.typography.titleMedium,
                )
                Surface(color = badgeColor, shape = MaterialTheme.shapes.small) {
                    Text(
                        text = check.status.name,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = check.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
