package com.inscopexlabs.gitana.bbranch.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/**
 * The Build Branch screen.
 *
 * One screen carries the whole POC (POC plan, section 8): the operator input, the state of
 * the task, the branch reference, the agent handoff, the discovered outputs, the collected
 * artifacts and the cleanup action.
 *
 * The screen renders the state it is given and dispatches the operator actions. It holds no
 * task state of its own.
 */
@Composable
fun BuildBranchScreen(
    viewModel: BuildBranchViewModel,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("bbranch_screen"),
    ) {
        BuildBranchPlaceholder()
    }
}

/**
 * The placeholder of the screen.
 *
 * The screen is drawn in stage 2. Until then this placeholder keeps the file compiling and
 * states what the screen has to show.
 */
@Composable
private fun BuildBranchPlaceholder(): Unit {
    TODO("Standard 1, Stage 1: draw the input fields, the state area and the action buttons.")
}
