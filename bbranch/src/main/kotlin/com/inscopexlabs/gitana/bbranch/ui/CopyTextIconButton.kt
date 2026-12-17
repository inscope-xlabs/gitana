package com.inscopexlabs.gitana.bbranch.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.bbranch.R

/**
 * Compact icon button that copies operator-facing text to the clipboard.
 *
 * Used on the handoff surface, the frozen-contract dialog, and validation reports so the
 * operator can paste the same content outside the app without selecting text by hand.
 */
@Composable
fun CopyTextIconButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    contentDescription: String = stringResource(R.string.bbranch_copy_content_description),
    testTag: String,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .size(48.dp)
            .testTag(testTag),
    ) {
        Icon(
            imageVector = Icons.Filled.ContentCopy,
            contentDescription = contentDescription,
            tint = if (enabled) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            },
        )
    }
}
