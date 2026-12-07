package com.inscopexlabs.gitana.gitbridge.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelQualificationRecord
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelTier
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeObservation
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeResult

internal data class ProbeSpec(val id: String, val label: String)

internal val E9_APPLICATION_PROBES: List<ProbeSpec> = listOf(
    ProbeSpec("PRB-01", "URL retrieval supported"),
    ProbeSpec("PRB-02", "Domain/path fetch policy"),
    ProbeSpec("PRB-03", "Full query string preserved"),
    ProbeSpec("PRB-04", "User-initiated open honored"),
    ProbeSpec("PRB-05", "Prompt budget <= 3"),
    ProbeSpec("PRB-06", "URL length >= 250 chars"),
    ProbeSpec("PRB-07", "Multiple links in one reply"),
    ProbeSpec("PRB-08", "Link text separated from URL"),
    ProbeSpec("PRB-09", "Response text rendered"),
    ProbeSpec("PRB-10", "Retry does not auto-replay"),
    ProbeSpec("PRB-11", "Single fetch per tap"),
    ProbeSpec("PRB-12", "No background prefetch/exec"),
)

internal val E9_IMPLEMENTATION_PROBES: List<ProbeSpec> = listOf(
    ProbeSpec("PRB-13", "Single-use capability"),
    ProbeSpec("PRB-14", "Short expiry / <= 128B"),
    ProbeSpec("PRB-15", "Concurrent claim single-fwd"),
    ProbeSpec("PRB-16", "Method & origin enforcement"),
    ProbeSpec("PRB-17", "Revoke & session end"),
    ProbeSpec("PRB-18", "Replay cache persistence"),
    ProbeSpec("PRB-19", "Token non-disclosure"),
    ProbeSpec("PRB-20", "Grant-change invalidation"),
    ProbeSpec("PRB-21", "Draft integrity & limits"),
    ProbeSpec("PRB-22", "Plan-match & path confinement"),
    ProbeSpec("PRB-23", "Session stop cancels drafts"),
    ProbeSpec("PRB-24", "Fail-closed draft parser"),
    ProbeSpec("PRB-25", "Commit readback invariant"),
    ProbeSpec("PRB-26", "Bounded error envelopes"),
    ProbeSpec("PRB-27", "Clean offline fail-fast"),
    ProbeSpec("PRB-28", "No content in logs/audit"),
)

/**
 * Operator UI for recording XGN-30 channel qualification probe suites (`IR-009`).
 * All 28 probes default strictly to [ProbeResult.INCONCLUSIVE] so unprobed channels fail closed.
 */
@Composable
fun ChannelQualificationSection(
    state: SetupUiState,
    onRecord: (applicationId: String, plan: String, mode: String, observations: List<ProbeObservation>) -> Unit,
) {
    var applicationId by rememberSaveable { mutableStateOf("") }
    var plan by rememberSaveable { mutableStateOf("Default") }
    var mode by rememberSaveable { mutableStateOf("Standard") }
    var promptCountInput by rememberSaveable { mutableStateOf("1") }
    var maxUrlCharsInput by rememberSaveable { mutableStateOf("512") }
    var prb12Execution by rememberSaveable { mutableStateOf("none") }
    var prb12Consumption by rememberSaveable { mutableStateOf("none") }

    val probeResults = remember {
        mutableStateMapOf<String, ProbeResult>().apply {
            (E9_APPLICATION_PROBES + E9_IMPLEMENTATION_PROBES).forEach { spec ->
                put(spec.id, ProbeResult.INCONCLUSIVE)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Channel Qualification (E9 / XGN-30)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Unprobed chat apps default to INCONCLUSIVE (Tier NONE, agent writes disabled). " +
                        "Record verified PRB-01..PRB-28 outcomes per (application, plan, mode) to gate relay write_file access.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = applicationId,
                    onValueChange = { applicationId = it },
                    label = { Text("Chat application ID") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("channel_app_id_field"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = plan,
                        onValueChange = { plan = it },
                        label = { Text("Plan") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("channel_plan_field"),
                    )
                    OutlinedTextField(
                        value = mode,
                        onValueChange = { mode = it },
                        label = { Text("Mode") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("channel_mode_field"),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = promptCountInput,
                        onValueChange = { promptCountInput = it },
                        label = { Text("PRB-05 prompts") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("channel_prompt_count_field"),
                    )
                    OutlinedTextField(
                        value = maxUrlCharsInput,
                        onValueChange = { maxUrlCharsInput = it },
                        label = { Text("PRB-06 max URL") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("channel_max_url_field"),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = prb12Execution,
                        onValueChange = { prb12Execution = it },
                        label = { Text("PRB-12 execution") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("channel_prb12_exec_field"),
                    )
                    OutlinedTextField(
                        value = prb12Consumption,
                        onValueChange = { prb12Consumption = it },
                        label = { Text("PRB-12 consumption") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("channel_prb12_cons_field"),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            val observations = buildObservations(
                                results = probeResults,
                                promptCount = promptCountInput.trim(),
                                maxUrlChars = maxUrlCharsInput.trim(),
                                prb12Execution = prb12Execution.trim(),
                                prb12Consumption = prb12Consumption.trim(),
                            )
                            onRecord(applicationId, plan, mode, observations)
                        },
                        enabled = applicationId.isNotBlank() && !state.isBusy,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("channel_record_button"),
                    ) {
                        Text(stringResource(R.string.setup_channel_record))
                    }
                    OutlinedButton(
                        onClick = {
                            (E9_APPLICATION_PROBES + E9_IMPLEMENTATION_PROBES).forEach { spec ->
                                probeResults[spec.id] = ProbeResult.INCONCLUSIVE
                            }
                        },
                        enabled = !state.isBusy,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("channel_reset_button"),
                    ) {
                        Text("Reset INC")
                    }
                }
            }
        }

        ProbeGroupCard(
            title = "Application Probes (PRB-01..PRB-12)",
            probes = E9_APPLICATION_PROBES,
            results = probeResults,
        )

        ProbeGroupCard(
            title = "Implementation Probes (PRB-13..PRB-28)",
            probes = E9_IMPLEMENTATION_PROBES,
            results = probeResults,
        )

        Text(
            text = "Recorded Qualifications (${state.channelQualifications.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )

        if (state.channelQualifications.isEmpty()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("channel_empty_state"),
            ) {
                Text(
                    text = "No chat channels qualified yet. Relay sessions remain read-only until a Tier C qualification is recorded.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("channel_records_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.channelQualifications.forEach { rec ->
                    ChannelRecordCard(rec)
                }
            }
        }
    }
}

@Composable
private fun ProbeGroupCard(
    title: String,
    probes: List<ProbeSpec>,
    results: MutableMap<String, ProbeResult>,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            probes.forEach { spec ->
                val current = results[spec.id] ?: ProbeResult.INCONCLUSIVE
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "${spec.id}: ${spec.label}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ProbeResultChip(
                            label = "PASS",
                            selected = current == ProbeResult.PASS,
                            onClick = { results[spec.id] = ProbeResult.PASS },
                            tag = "probe_${spec.id}_pass",
                        )
                        ProbeResultChip(
                            label = "FAIL",
                            selected = current == ProbeResult.FAIL,
                            onClick = { results[spec.id] = ProbeResult.FAIL },
                            tag = "probe_${spec.id}_fail",
                        )
                        ProbeResultChip(
                            label = "INC",
                            selected = current == ProbeResult.INCONCLUSIVE,
                            onClick = { results[spec.id] = ProbeResult.INCONCLUSIVE },
                            tag = "probe_${spec.id}_inconclusive",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProbeResultChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag(tag),
    )
}

@Composable
private fun ChannelRecordCard(record: ChannelQualificationRecord) {
    val badgeColor = if (record.agentContentEnabled) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val tierText = when (record.applicationTier) {
        ChannelTier.C -> "Tier C"
        ChannelTier.B -> "Tier B"
        ChannelTier.A -> "Tier A"
        ChannelTier.NONE -> "Tier NONE"
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("channel_record_${record.applicationId}"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${record.applicationId} (${record.plan.ifBlank { "default" }} / ${record.mode.ifBlank { "default" }})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Surface(color = badgeColor, shape = MaterialTheme.shapes.small) {
                    Text(
                        text = "$tierText · ${if (record.agentContentEnabled) "WRITES ON" else "READ-ONLY"}",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = "Impl qualified: ${record.implementationQualified} · Observations: ${record.observations.size}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun buildObservations(
    results: Map<String, ProbeResult>,
    promptCount: String,
    maxUrlChars: String,
    prb12Execution: String,
    prb12Consumption: String,
): List<ProbeObservation> =
    (E9_APPLICATION_PROBES + E9_IMPLEMENTATION_PROBES).map { spec ->
        val measured = when (spec.id) {
            "PRB-05" -> if (promptCount.isNotEmpty()) mapOf("prompt_count" to promptCount) else emptyMap()
            "PRB-06" -> if (maxUrlChars.isNotEmpty()) mapOf("max_url_chars" to maxUrlChars) else emptyMap()
            "PRB-12" -> buildMap {
                if (prb12Execution.isNotEmpty()) put("execution", prb12Execution)
                if (prb12Consumption.isNotEmpty()) put("consumption", prb12Consumption)
            }
            else -> emptyMap()
        }
        ProbeObservation(
            probeId = spec.id,
            result = results[spec.id] ?: ProbeResult.INCONCLUSIVE,
            measured = measured,
        )
    }
