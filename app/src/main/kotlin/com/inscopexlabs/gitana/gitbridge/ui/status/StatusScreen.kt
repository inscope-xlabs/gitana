package com.inscopexlabs.gitana.gitbridge.ui.status

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.inscopexlabs.gitana.gitbridge.R

@Composable
fun StatusScreen(viewModel: StatusViewModel, modifier: Modifier = Modifier) {
    val health by viewModel.health.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.status_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )

        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (health.serviceRunning) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.service_card_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (health.serviceRunning) {
                        stringResource(R.string.status_service_running)
                    } else {
                        stringResource(R.string.status_service_stopped)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("status_service"),
                )
                Text(
                    text = stringResource(R.string.service_manual_restart_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = viewModel::startService,
                        enabled = !health.serviceRunning,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("status_start_button"),
                    ) { Text(stringResource(R.string.status_start)) }
                    OutlinedButton(
                        onClick = viewModel::stopService,
                        enabled = health.serviceRunning,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("status_stop_button"),
                    ) { Text(stringResource(R.string.status_stop)) }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.status_local_heading),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Local HTTP: ${health.localHttp}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("status_local"),
                )
                if (health.localAddresses.isNotEmpty()) {
                    Text(
                        text = "Listening on ${health.localAddresses.joinToString(", ")}:${health.localPort}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.status_relay_heading),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Relay: ${health.relay} (${health.relayDetail})",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("status_relay"),
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.status_network_heading),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Network: ${if (health.networkAvailable) health.networkTransport else "unavailable"}" +
                        if (health.networkAvailable && health.networkValidated) " (validated)" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("status_network"),
                )
            }
        }

        health.lastError?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .padding(12.dp)
                        .testTag("status_error"),
                )
            }
        }
    }
}
