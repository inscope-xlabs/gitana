package com.inscopexlabs.gitana.gitbridge.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.inscopexlabs.gitana.gitbridge.R

/** The width of the icon, in the launch window background and here. It must be the same in both. */
private val LaunchIconSize = 96.dp

/**
 * What the screen shows from the first frame until the application graphs are built.
 *
 * It repeats the launch window (same colour, same icon, same size, same place) and adds a progress
 * indicator under the icon, so the hand-over from the window to the app is not visible and the screen is
 * never white or empty.
 */
@Composable
fun LaunchLoader(modifier: Modifier = Modifier) {
    val description = stringResource(R.string.launch_loading)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colorResource(R.color.launch_background))
            .semantics { contentDescription = description }
            .testTag("gitana_launch_loader"),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_gitana_bridge_1795680888700),
            contentDescription = null,
            modifier = Modifier.size(LaunchIconSize),
        )
        CircularProgressIndicator(
            modifier = Modifier
                .offset(y = LaunchIconSize / 2 + 36.dp)
                .size(28.dp),
            color = colorResource(R.color.launch_progress),
            strokeWidth = 3.dp,
        )
    }
}
