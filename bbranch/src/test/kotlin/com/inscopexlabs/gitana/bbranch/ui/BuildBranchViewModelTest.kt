package com.inscopexlabs.gitana.bbranch.ui

import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchRecovery
import com.inscopexlabs.gitana.bbranch.storage.InMemoryTaskRecordStore
import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubFileEntry
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchNotice
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.storage.InMemoryArtifactStore
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * Standard 2, Stage 5: the state transitions of the ViewModel are covered with a fake
 * provider, so that no device, no Robolectric and no network is needed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BuildBranchViewModelTest {

    private val provider = FakeGitHubPort()
    private val artifacts = InMemoryArtifactStore()
    private val tokenSource = InMemoryGitHubTokenSource()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val records = InMemoryTaskRecordStore()

    private fun TestScope.newViewModel(clipboard: (String) -> Boolean = { true }): BuildBranchViewModel {
        val coordinator = BuildBranchCoordinator(
            gitHub = provider,
            artifacts = artifacts,
            identity = DefaultTaskIdentityGenerator(),
            promptBuilder = AgentPromptBuilder(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            records = records,
            recovery = BuildBranchRecovery(provider, UnconfinedTestDispatcher(testScheduler)),
            clock = { 1_000L },
            newCorrelationId = { "cid" },
        )
        return BuildBranchViewModel(
            savedStateHandle = SavedStateHandle(),
            coordinator = coordinator,
            tokenSource = tokenSource,
            clipboard = { text -> clipboard(text) },
        )
    }

    private fun TestScope.collectStates(viewModel: BuildBranchViewModel) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect { }
        }
    }

    @Test
    fun `after a restart without a token the stored task is shown and stays reachable`() = runTest {
        val first = newViewModel()
        collectStates(first)
        fillForm(first)
        first.createTask()
        advanceUntilIdle()
        // A new process: no token, so every provider call fails the way the real client fails.
        provider.failure = IllegalStateException("No GitHub token was set for the Build Branch task.")

        val restarted = newViewModel()
        collectStates(restarted)
        advanceUntilIdle()

        val restored = restarted.uiState.value as BuildBranchUiState.Success
        assertEquals(BuildBranchNotice.RESTORED, restored.view.notice)

        restarted.refreshTask()
        advanceUntilIdle()
        assertTrue(restarted.uiState.value is BuildBranchUiState.Error)

        restarted.onTokenChanged("ghp_again")
        advanceUntilIdle()
        assertTrue(restarted.uiState.value is BuildBranchUiState.Success)
    }

    private fun fillForm(viewModel: BuildBranchViewModel) {
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTitleChanged("Describe the project")
        viewModel.onObjectiveChanged("Write result.md.")
    }

    @Test
    fun `the empty state is shown when no task exists`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)

        assertEquals(BuildBranchUiState.Empty, viewModel.uiState.value)
    }

    @Test
    fun `a created task is shown with its branch and its prompt`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)

        viewModel.createTask()

        val state = viewModel.uiState.value
        assertTrue(state is BuildBranchUiState.Success)
        val view = (state as BuildBranchUiState.Success).view
        assertEquals(BuildBranchLifecycle.READY_FOR_AGENT, view.task.lifecycle)
        assertTrue(view.task.branch.startsWith("bbranch/"))
        assertTrue(view.prompt!!.contains(view.task.branch))
        assertEquals(BuildBranchNotice.CREATED, view.notice)
    }

    @Test
    fun `a second create action does not create a second branch`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        provider.delayMillis = 5_000L

        viewModel.createTask()
        viewModel.createTask()
        advanceUntilIdle()

        assertEquals(1, provider.calls.count { it == "createBranch" })
    }

    @Test
    fun `a failure is shown with its code and without a retry when it is not safe`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        provider.failure = IOException("the network is down")

        viewModel.createTask()

        val state = viewModel.uiState.value
        assertTrue(state is BuildBranchUiState.Error)
        val failure = (state as BuildBranchUiState.Error).failure
        assertEquals("NETWORK_ERROR", failure.code.name)
        assertTrue(failure.retryable)
    }

    @Test
    fun `a retry repeats the operation that failed`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        provider.failure = IOException("the network is down")
        viewModel.createTask()
        provider.failure = null

        viewModel.retry()

        val state = viewModel.uiState.value
        assertTrue(state is BuildBranchUiState.Success)
    }

    @Test
    fun `the discovered outputs are shown after a refresh`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        viewModel.createTask()
        val task = (viewModel.uiState.value as BuildBranchUiState.Success).view.task
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
        )

        viewModel.refreshTask()

        val view = (viewModel.uiState.value as BuildBranchUiState.Success).view
        assertEquals(1, view.outputs.size)
        assertEquals(BuildBranchNotice.REFRESHED, view.notice)
    }

    @Test
    fun `a collected output is shown with its digest`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        viewModel.createTask()
        val task = (viewModel.uiState.value as BuildBranchUiState.Success).view.task
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
        )
        viewModel.refreshTask()
        provider.downloadAnswer = "hello".toByteArray()

        viewModel.collectOutput("result.md")

        val view = (viewModel.uiState.value as BuildBranchUiState.Success).view
        assertEquals(1, view.artifacts.size)
        assertEquals(64, view.artifacts.first().sha256.length)
        assertEquals(BuildBranchNotice.COLLECTED, view.notice)
    }

    @Test
    fun `the collected output can be opened for inspection`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        viewModel.createTask()
        val task = (viewModel.uiState.value as BuildBranchUiState.Success).view.task
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
        )
        viewModel.refreshTask()
        provider.downloadAnswer = "hello".toByteArray()
        viewModel.collectOutput("result.md")

        viewModel.openCollectedOutput("result.md")

        val view = (viewModel.uiState.value as BuildBranchUiState.Success).view
        assertEquals("hello", view.preview)
    }

    @Test
    fun `the branch is deleted after the collection`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        viewModel.createTask()
        val task = (viewModel.uiState.value as BuildBranchUiState.Success).view.task
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
        )
        viewModel.refreshTask()
        provider.downloadAnswer = "hello".toByteArray()
        viewModel.collectOutput("result.md")

        viewModel.deleteTaskBranch()

        val view = (viewModel.uiState.value as BuildBranchUiState.Success).view
        assertEquals(BuildBranchLifecycle.COMPLETE, view.task.lifecycle)
        assertEquals(BuildBranchNotice.DELETED, view.notice)
        assertTrue(provider.branches.isEmpty())
    }

    @Test
    fun `the agent instructions are copied to the clipboard`() = runTest {
        val copied = mutableListOf<String>()
        val viewModel = newViewModel { text -> copied += text; true }
        collectStates(viewModel)
        fillForm(viewModel)
        viewModel.createTask()

        viewModel.copyAgentInstructions()

        assertEquals(1, copied.size)
        val view = (viewModel.uiState.value as BuildBranchUiState.Success).view
        assertEquals(BuildBranchNotice.COPIED, view.notice)
    }

    @Test
    fun `the token is kept out of the ordinary state and is handed to the token source`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)

        viewModel.onTokenChanged("ghp_secret")

        assertEquals("ghp_secret", tokenSource.currentToken())
        assertFalse(viewModel.uiState.value.toString().contains("ghp_secret"))
        assertFalse(viewModel.form.value.toString().contains("ghp_secret"))
    }

    @Test
    fun `the operator input survives the death of the process`() = runTest {
        val handle = SavedStateHandle()
        val coordinator = BuildBranchCoordinator(
            gitHub = provider,
            artifacts = artifacts,
            identity = DefaultTaskIdentityGenerator(),
            promptBuilder = AgentPromptBuilder(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val viewModel = BuildBranchViewModel(handle, coordinator, tokenSource, { true })
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTitleChanged("Describe the project")

        // The framework hands the same saved state back after the process was killed.
        val restored = BuildBranchViewModel(handle, coordinator, tokenSource, { true })

        assertEquals("acme/widgets", restored.form.value.repository)
        assertEquals("Describe the project", restored.form.value.title)
    }
}
