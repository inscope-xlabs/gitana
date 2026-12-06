package com.inscopexlabs.gitana.bbranch.setup.steps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R
import com.inscopexlabs.gitana.bbranch.github.RepositoryAccess
import com.inscopexlabs.gitana.bbranch.setup.SetupIssue
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft

/**
 * The first step of the wizard: the repository and the token.
 *
 * The step checks the connection before the operator goes on, because a task that names a
 * repository that the token cannot reach would fail much later (addendum, stage 2).
 */
@Composable
fun RepositoryStep(
    draft: TaskSetupDraft,
    token: String,
    access: RepositoryAccess?,
    busy: Boolean,
    issues: List<SetupIssue>,
    onRepositoryChanged: (String) -> Unit,
    onTokenChanged: (String) -> Unit,
    onTestConnection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SetupIssuesList(issues = issues)

        SetupSection(title = stringResource(R.string.bbranch_setup_step_repository)) {
            OutlinedTextField(
                value = draft.repository,
                onValueChange = onRepositoryChanged,
                label = { Text(stringResource(R.string.bbranch_repository_label)) },
                supportingText = { Text(stringResource(R.string.bbranch_setup_repository_help)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_repository_field"),
            )
            OutlinedTextField(
                value = token,
                onValueChange = onTokenChanged,
                label = { Text(stringResource(R.string.bbranch_token_label)) },
                supportingText = { Text(stringResource(R.string.bbranch_setup_token_help)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bbranch_setup_token_field"),
            )
            Text(
                text = stringResource(R.string.bbranch_setup_last_repository),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onTestConnection,
                enabled = !busy,
                modifier = Modifier.testTag("bbranch_setup_test_connection"),
            ) {
                Text(stringResource(R.string.bbranch_setup_test_connection))
            }
            if (access == null) {
                Text(
                    text = stringResource(R.string.bbranch_setup_token_missing),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("bbranch_setup_access_hint"),
                )
            } else {
                Text(
                    text = access.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (access.ready) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.testTag("bbranch_setup_access_message"),
                )
            }
        }
    }
}
