package com.inscopexlabs.gitana.bbranch.setup.steps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import com.inscopexlabs.gitana.bbranch.setup.SetupIssue

/**
 * The problems of the step, each one with the fix that the operator can use.
 */
@Composable
fun SetupIssuesList(
    issues: List<SetupIssue>,
    modifier: Modifier = Modifier,
) {
    if (issues.isEmpty()) {
        return
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_setup_issues"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.bbranch_setup_issues_heading),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            issues.forEach { issue ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bbranch_setup_issue_" + issue.code),
                ) {
                    Text(
                        text = issue.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    issue.fix?.let { fix ->
                        Text(
                            text = fix,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(
                        text = issue.code,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * The tree of the paths, so that the operator sees where the files will land.
 */
@Composable
fun SetupPathTree(
    paths: List<String>,
    modifier: Modifier = Modifier,
) {
    if (paths.isEmpty()) {
        return
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bbranch_setup_tree"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.bbranch_setup_tree_heading),
                style = MaterialTheme.typography.titleSmall,
            )
            treeLines(paths).forEach { line ->
                Text(
                    text = line.text,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .padding(start = (line.depth * 12).dp)
                        .testTag("bbranch_setup_tree_" + line.text),
                )
            }
        }
    }
}

/**
 * One line of the path tree.
 *
 * @property depth how deep the line stands in the tree.
 * @property text the text of the line.
 */
data class TreeLine(
    val depth: Int,
    val text: String,
)

/**
 * The lines of the tree of the paths.
 *
 * The paths are sorted, so that the tree is the same for the same set of paths.
 */
fun treeLines(paths: List<String>): List<TreeLine> {
    val directories = linkedSetOf<String>()
    paths.forEach { path ->
        val parts = path.split("/")
        parts.dropLast(1).forEachIndexed { index, _ ->
            directories.add(parts.take(index + 1).joinToString("/"))
        }
    }
    val lines = mutableListOf<TreeLine>()
    directories.sorted().forEach { directory ->
        lines += TreeLine(directory.count { it == '/' } + 1, directory.substringAfterLast('/') + "/")
    }
    paths.sorted().forEach { path ->
        lines += TreeLine(path.count { it == '/' } + 1, path.substringAfterLast('/'))
    }
    return lines
}

/**
 * A section of the wizard.
 */
@Composable
fun SetupSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
            )
            content()
        }
    }
}

/**
 * A row with a label and a value, as the summary of the review step shows it.
 */
@Composable
fun SetupLabelledValue(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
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

/**
 * A row of small buttons, so that the buttons of a step fit on a phone screen.
 */
@Composable
fun SetupButtonRow(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}
