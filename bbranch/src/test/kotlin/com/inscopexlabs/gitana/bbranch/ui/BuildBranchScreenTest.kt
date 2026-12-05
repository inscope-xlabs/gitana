package com.inscopexlabs.gitana.bbranch.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubFileEntry
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.storage.InMemoryArtifactStore
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Standard 2, Stage 5: the critical flow of the operator interface is covered by a Compose
 * UI test. The screen is driven with a fake provider, so the test needs no network and no
 * device.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class BuildBranchScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val provider = FakeGitHubPort()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(): BuildBranchViewModel {
        val coordinator = BuildBranchCoordinator(
            gitHub = provider,
            artifacts = InMemoryArtifactStore(),
            identity = DefaultTaskIdentityGenerator(),
            promptBuilder = AgentPromptBuilder(),
            dispatcher = UnconfinedTestDispatcher(),
            clock = { 1_000L },
            newCorrelationId = { "cid" },
        )
        return BuildBranchViewModel(
            savedStateHandle = SavedStateHandle(),
            coordinator = coordinator,
            tokenSource = InMemoryGitHubTokenSource(),
            clipboard = { true },
        )
    }

    private fun fillTheForm() {
        composeRule.onNodeWithTag("bbranch_repository_field").performTextInput("acme/widgets")
        composeRule.onNodeWithTag("bbranch_title_field").performTextInput("Describe the project")
        composeRule.onNodeWithTag("bbranch_objective_field").performTextInput("Write result.md.")
    }

    @Test
    fun `the empty state is shown when no task exists`() {
        composeRule.setContent { BuildBranchScreen(viewModel = viewModel()) }

        composeRule.onNodeWithTag("bbranch_state_empty").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `the operator can fill the task form and create the task`() {
        val viewModel = viewModel()
        composeRule.setContent { BuildBranchScreen(viewModel = viewModel) }

        fillTheForm()
        composeRule.onNodeWithTag("bbranch_create_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_state_success").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("READY_FOR_AGENT").assertExists()
    }

    @Test
    fun `the delete button stays disabled while the output was not collected`() {
        val viewModel = viewModel()
        composeRule.setContent { BuildBranchScreen(viewModel = viewModel) }

        fillTheForm()
        composeRule.onNodeWithTag("bbranch_create_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_delete_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("bbranch_delete_blocked_hint").assertExists()
    }

    @Test
    fun `the discovered output can be collected and the branch can then be deleted`() {
        val viewModel = viewModel()
        composeRule.setContent { BuildBranchScreen(viewModel = viewModel) }

        fillTheForm()
        composeRule.onNodeWithTag("bbranch_create_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        val task = (viewModel.uiState.value as BuildBranchUiState.Success).view.task
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
        )
        provider.downloadAnswer = "hello".toByteArray()

        composeRule.onNodeWithTag("bbranch_refresh_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_collect_result.md").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_artifact_result.md").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_delete_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_delete_confirm_button").performClick()
        composeRule.waitForIdle()

        assertTrue(provider.branches.isEmpty())
    }
}
