package com.inscopexlabs.gitana.bbranch.state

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
 * The state of the task in the three dimensions.
 *
 * The panel shows the three positions apart, because a task can be running while its
 * delivery has not arrived yet, and because the specification forbids collapsing the
 * whole workflow into one status field (spec v3, section 7.1).
 *
 * A fact that was only reported is marked as reported, and a fact that was verified is
 * marked as verified. The panel never claims more than it knows.
 */
@Composable
fun TaskStatePanel(
    state: TaskState,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_state_panel"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.bbranch_state_heading),
                style = MaterialTheme.typography.titleSmall,
            )
            StateRow(
                label = stringResource(R.string.bbranch_state_execution),
                value = state.execution.name,
                testTag = "bbranch_state_execution",
            )
            StateRow(
                label = stringResource(R.string.bbranch_state_delivery),
                value = state.delivery.name,
                testTag = "bbranch_state_delivery",
            )
            StateRow(
                label = stringResource(R.string.bbranch_state_repository),
                value = state.repository.name,
                testTag = "bbranch_state_repository",
            )
        }
    }
}

/**
 * One position of the state.
 */
@Composable
private fun StateRow(label: String, value: String, testTag: String) {
    Column(modifier = Modifier.fillMaxWidth().testTag(testTag)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
        )
    }
}
