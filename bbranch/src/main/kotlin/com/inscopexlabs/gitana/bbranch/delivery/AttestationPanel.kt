package com.inscopexlabs.gitana.bbranch.delivery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R

/**
 * The panel that shows how the delivery arrived.
 *
 * The panel reads the trailers of the commit that carried the files. It says that the
 * agent id is the one the envelope declared, and that it was not verified (decision D2).
 */
@Composable
fun AttestationPanel(
    attestation: Attestation,
    commitSha: String,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_attestation"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.bbranch_attestation_heading),
                style = MaterialTheme.typography.titleSmall,
            )
            attestation.trailers().forEach { trailer ->
                Text(
                    text = trailer,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("bbranch_attestation_trailer"),
                )
            }
            Text(
                text = stringResource(R.string.bbranch_attestation_unverified),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (commitSha.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.bbranch_attestation_commit) + ": " + commitSha,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}
