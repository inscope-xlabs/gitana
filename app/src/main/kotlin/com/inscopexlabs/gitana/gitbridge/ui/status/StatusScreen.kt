package com.inscopexlabs.gitana.gitbridge.ui.status

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
        Text(
            if (health.serviceRunning) stringResource(R.string.status_service_running)
            else stringResource(R.string.status_service_stopped),
            modifier = Modifier.testTag("status_service"),
        )
        Text("Local HTTP: ${health.localHttp}", modifier = Modifier.testTag("status_local"))
        if (health.localAddresses.isNotEmpty()) {
            Text("Listening on ${health.localAddresses.joinToString(", ")}:${health.localPort}")
        }
        Text("Relay: ${health.relay} (${health.relayDetail})", modifier = Modifier.testTag("status_relay"))
        Text("Network: ${if (health.networkAvailable) health.networkTransport else "unavailable"}")
        health.lastError?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("status_error"))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = viewModel::startService,
                enabled = !health.serviceRunning,
                modifier = Modifier.testTag("status_start_button"),
            ) { Text(stringResource(R.string.status_start)) }
            OutlinedButton(
                onClick = viewModel::stopService,
                enabled = health.serviceRunning,
                modifier = Modifier.testTag("status_stop_button"),
            ) { Text(stringResource(R.string.status_stop)) }
        }
    }
}
