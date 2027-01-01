package com.inscopexlabs.gitana.bbranch.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChildAt
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.application.InMemoryProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubFileEntry
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.PersistentGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.SecureTokenStore
import com.inscopexlabs.gitana.bbranch.github.TokenDeleteResult
import com.inscopexlabs.gitana.bbranch.github.TokenReadResult
import com.inscopexlabs.gitana.bbranch.github.TokenWriteResult
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.setup.DraftDeliverable
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.SetupStep
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.storage.InMemoryArtifactStore
import com.inscopexlabs.gitana.bbranch.storage.InMemoryTaskRecordStore
import com.inscopexlabs.gitana.bbranch.storage.TaskRecordStore
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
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
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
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

    private class FakeSecureStore : SecureTokenStore {
        var savedToken: String? = null
        override suspend fun read(): TokenReadResult =
            savedToken?.let { TokenReadResult.Present(it) } ?: TokenReadResult.Absent

        override suspend fun write(token: String): TokenWriteResult {
            savedToken = token
            return TokenWriteResult.Saved
        }

        override suspend fun delete(): TokenDeleteResult {
            savedToken = null
            return TokenDeleteResult.Deleted
        }
    }

    private fun viewModel(
        tokenSource: GitHubTokenSource = InMemoryGitHubTokenSource(),
        credentialPersistence: CredentialPersistence = NoOpCredentialPersistence(),
        draftStore: TaskSetupDraftStore = InMemoryTaskSetupDraftStore(),
        provisionedTaskRepository: ProvisionedTaskRepository? = null,
        records: TaskRecordStore = InMemoryTaskRecordStore(),
    ): BuildBranchViewModel {
        val coordinator = BuildBranchCoordinator(
            gitHub = provider,
            artifacts = InMemoryArtifactStore(),
            identity = DefaultTaskIdentityGenerator(),
            promptBuilder = AgentPromptBuilder(),
            dispatcher = UnconfinedTestDispatcher(),
            records = records,
            clock = { 1_000L },
            newCorrelationId = { "cid" },
        )
        return BuildBranchViewModel(
            savedStateHandle = SavedStateHandle(),
            coordinator = coordinator,
            tokenSource = tokenSource,
            clipboard = { true },
            draftStore = draftStore,
            credentialPersistence = credentialPersistence,
            provisionedTaskRepository = provisionedTaskRepository,
        )
    }

    private fun seedLegacyTask(records: TaskRecordStore): com.inscopexlabs.gitana.bbranch.model.BuildBranchTask =
        runBlocking {
            val coordinator = BuildBranchCoordinator(
                gitHub = provider,
                artifacts = InMemoryArtifactStore(),
                identity = DefaultTaskIdentityGenerator(),
                promptBuilder = AgentPromptBuilder(),
                dispatcher = UnconfinedTestDispatcher(),
                records = records,
                clock = { 1_000L },
                newCorrelationId = { "cid" },
            )
            coordinator.createTask(
                repositoryOwner = "acme",
                repositoryName = "widgets",
                title = "Describe the project",
                objective = "Write result.md.",
                outputFileName = "result.md",
            ).getOrThrow()
        }

    @Test
    fun `the empty state is shown when no task exists and the retired create form is absent`() {
        var importClicks = 0
        composeRule.setContent {
            BuildBranchScreen(
                viewModel = viewModel(),
                onStartImport = { importClicks += 1 },
            )
        }

        composeRule.onNodeWithTag("bbranch_home_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_import_package").assertIsDisplayed().assertTextContains("Import")
        composeRule.onNodeWithTag("bbranch_start_setup").assertIsDisplayed().assertTextContains("Create task")
        composeRule.onNodeWithTag("bbranch_import_package").performClick()
        assertEquals(1, importClicks)
        composeRule.onNodeWithTag("bbranch_legacy_form_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_repository_field").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_title_field").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_objective_field").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_output_field").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_create_button").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_state_empty").assertDoesNotExist()
    }

    @Test
    fun `an old saved task appears in the list and opens`() {
        val records = InMemoryTaskRecordStore()
        val legacyTask = seedLegacyTask(records)
        val viewModel = viewModel(records = records)
        composeRule.setContent { BuildBranchScreen(viewModel = viewModel) }
        composeRule.waitForIdle()

        // Home list shows the old saved task without rendering any create form.
        composeRule.onNodeWithTag("bbranch_home_empty").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_legacy_form_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_create_button").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_home_item_${legacyTask.taskId}").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_home_title_${legacyTask.taskId}", useUnmergedTree = true)
            .assertTextContains("Describe the project")
        composeRule.onNodeWithTag("bbranch_home_repo_${legacyTask.taskId}", useUnmergedTree = true)
            .assertTextContains("acme/widgets")
        composeRule.onNodeWithTag("bbranch_home_status_${legacyTask.taskId}", useUnmergedTree = true)
            .assertTextContains("Provisioned")

        // Tapping opens the saved task workspace.
        composeRule.onNodeWithTag("bbranch_home_item_${legacyTask.taskId}").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_legacy_task_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_state_success").assertIsDisplayed()
        composeRule.onNodeWithText("READY_FOR_AGENT").assertExists()

        // Closing returns to the home list with the old task still listed.
        composeRule.onNodeWithTag("bbranch_legacy_close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_home_item_${legacyTask.taskId}").assertIsDisplayed()
    }

    @Test
    fun `the delete button stays disabled while the output was not collected`() {
        val records = InMemoryTaskRecordStore()
        val legacyTask = seedLegacyTask(records)
        val viewModel = viewModel(records = records)
        composeRule.setContent { BuildBranchScreen(viewModel = viewModel) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_home_item_${legacyTask.taskId}").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_delete_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("bbranch_delete_blocked_hint").assertExists()
    }

    @Test
    fun `the discovered output can be collected and the branch can then be deleted`() {
        val records = InMemoryTaskRecordStore()
        val task = seedLegacyTask(records)
        val viewModel = viewModel(records = records)
        composeRule.setContent { BuildBranchScreen(viewModel = viewModel) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_home_item_${task.taskId}").performClick()
        composeRule.waitForIdle()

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

        composeRule.onNodeWithTag("bbranch_legacy_close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_home_item_${task.taskId}").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_home_status_${task.taskId}", useUnmergedTree = true)
            .assertTextContains("Committed")
    }

    @Test
    fun `credential lifecycle controls allow explicit save, replacement hint, and CR-04 removal dialog`() {
        val records = InMemoryTaskRecordStore()
        val legacyTask = seedLegacyTask(records)
        val store = FakeSecureStore()
        val persistentSource = PersistentGitHubTokenSource(store)
        val viewModel = viewModel(
            tokenSource = persistentSource,
            credentialPersistence = persistentSource,
            records = records,
        )
        composeRule.setContent { BuildBranchScreen(viewModel = viewModel) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_home_item_${legacyTask.taskId}").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_token_field").performScrollTo().performTextInput("ghp_main_secret")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_save_token").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("ghp_main_secret", store.savedToken)
        composeRule.onNodeWithTag("bbranch_credential_status").performScrollTo()
            .assertTextContains("Saved GitHub token on device", substring = true)

        composeRule.onNodeWithTag("bbranch_token_field").performScrollTo().performTextInput("ghp_unsaved_next")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_token_unsaved_hint").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("bbranch_forget_token").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_forget_token_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("does not revoke a personal access token on GitHub", substring = true)
            .assertIsDisplayed()

        composeRule.onNodeWithTag("bbranch_forget_token_confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(null, store.savedToken)
        composeRule.onNodeWithTag("bbranch_credential_status").performScrollTo()
            .assertTextContains("No saved GitHub token", substring = true)
    }

    @Test
    fun `home list displays drafts, published unprovisioned drafts as Draft, provisioned tasks, and routes taps`() {
        val draftStore = InMemoryTaskSetupDraftStore()
        val repo = InMemoryProvisionedTaskRepository(clock = { 250L })
        kotlinx.coroutines.runBlocking {
            draftStore.save(
                TaskSetupDraft(
                    id = "draft-1",
                    repository = "acme/alpha",
                    title = "Draft Alpha",
                    step = SetupStep.TASK,
                    updatedAtMillis = 100L,
                ),
            )
            draftStore.save(
                TaskSetupDraft(
                    id = "draft-pub",
                    repository = "acme/beta",
                    title = "Published Only",
                    step = SetupStep.REVIEW,
                    publishedDigest = "c".repeat(64),
                    updatedAtMillis = 300L,
                ),
            )
            repo.create(
                ProvisionedTaskRecord(
                    taskId = "task-2",
                    provisioned = ProvisionedTask(
                        taskId = "task-2",
                        executionId = "exec-2",
                        repository = "acme/gamma",
                        branch = "bbranch/task-2",
                        title = "Provisioned Gamma",
                        baseCommitSha = "a".repeat(40),
                        templateRevision = "1",
                        contractDigest = "d".repeat(64),
                        writtenPaths = emptyList(),
                        deliverables = emptyList(),
                        prompt = "prompt",
                        state = ProvisioningState.PROVISIONED,
                    ),
                ),
            )
        }

        val openedDrafts = mutableListOf<String>()
        val openedTasks = mutableListOf<String>()
        val vm = viewModel(draftStore = draftStore, provisionedTaskRepository = repo)
        composeRule.setContent {
            BuildBranchScreen(
                viewModel = vm,
                onOpenDraft = { openedDrafts += it },
                onOpenTask = { openedTasks += it },
            )
        }
        composeRule.waitForIdle()

        assertEquals(listOf("draft-pub", "task-2", "draft-1"), vm.homeTasks.value.map { it.id })
        composeRule.onNodeWithTag("bbranch_home_list").onChildAt(0).assertTextContains("Published Only", substring = true)
        composeRule.onNodeWithTag("bbranch_home_list").onChildAt(1).assertTextContains("Provisioned Gamma", substring = true)

        composeRule.onNodeWithTag("bbranch_home_title_draft-pub", useUnmergedTree = true).assertTextContains("Published Only")
        composeRule.onNodeWithTag("bbranch_home_status_draft-pub", useUnmergedTree = true).assertTextContains("Draft")
        composeRule.onNodeWithTag("bbranch_home_title_task-2", useUnmergedTree = true).assertTextContains("Provisioned Gamma")
        composeRule.onNodeWithTag("bbranch_home_repo_task-2", useUnmergedTree = true).assertTextContains("acme/gamma")
        composeRule.onNodeWithTag("bbranch_home_status_task-2", useUnmergedTree = true).assertTextContains("Provisioned")
        composeRule.onNodeWithTag("bbranch_draft_discard_task-2").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_start_setup").assertIsDisplayed().assertTextContains("Create task")

        composeRule.onNodeWithTag("bbranch_home_item_draft-pub").performClick()
        composeRule.onNodeWithTag("bbranch_home_item_task-2").performClick()

        composeRule.onNodeWithTag("bbranch_home_list").performScrollToNode(hasTestTag("bbranch_home_item_draft-1"))
        composeRule.onNodeWithTag("bbranch_home_item_draft-1").assertIsDisplayed()

        assertEquals(listOf("draft-pub"), openedDrafts)
        assertEquals(listOf("task-2"), openedTasks)
    }

    @Test
    fun `discard draft requires confirmation and removes only the confirmed local draft`() {
        val draftStore = InMemoryTaskSetupDraftStore()
        val repo = InMemoryProvisionedTaskRepository(clock = { 200L })
        kotlinx.coroutines.runBlocking {
            draftStore.save(
                TaskSetupDraft(
                    id = "draft-one",
                    repository = "acme/one",
                    title = "Discard Target",
                    updatedAtMillis = 300L,
                ),
            )
            draftStore.save(
                TaskSetupDraft(
                    id = "draft-two",
                    repository = "acme/two",
                    title = "Survivor Draft",
                    updatedAtMillis = 100L,
                ),
            )
            repo.create(
                ProvisionedTaskRecord(
                    taskId = "task-keep",
                    provisioned = ProvisionedTask(
                        taskId = "task-keep",
                        executionId = "exec-keep",
                        repository = "acme/keep",
                        branch = "bbranch/task-keep",
                        title = "Provisioned Survivor",
                        baseCommitSha = "a".repeat(40),
                        templateRevision = "1",
                        contractDigest = "d".repeat(64),
                        writtenPaths = emptyList(),
                        deliverables = emptyList(),
                        prompt = "prompt",
                        state = ProvisioningState.PROVISIONED,
                    ),
                ),
            )
        }

        val vm = viewModel(draftStore = draftStore, provisionedTaskRepository = repo)
        composeRule.setContent { BuildBranchScreen(viewModel = vm) }
        composeRule.waitForIdle()

        // Open discard confirmation then cancel -> draft stays.
        composeRule.onNodeWithTag("bbranch_draft_discard_draft-one").performClick()
        composeRule.onNodeWithTag("bbranch_discard_draft_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_discard_draft_cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_home_item_draft-one").assertIsDisplayed()

        // Confirm discard -> only draft-one is removed.
        composeRule.onNodeWithTag("bbranch_draft_discard_draft-one").performClick()
        composeRule.onNodeWithTag("bbranch_discard_draft_confirm").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_home_item_draft-one").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_home_item_draft-two").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_home_item_task-keep").assertIsDisplayed()
    }

    @Test
    fun `draft card export shows omitted overrides before copy or share and leaves draft unchanged`() {
        val draftStore = InMemoryTaskSetupDraftStore()
        val originalDraft = TaskSetupDraft(
            id = "draft-exp",
            repository = "acme/one",
            title = "Draft Export Target",
            objective = "Export cleanly.",
            successCriteria = listOf("Passes package parse"),
            deliverables = listOf(DraftDeliverable(path = "docs/export.md", required = true)),
            executionMaxDurationSeconds = 1200,
            updatedAtMillis = 500L,
        )
        runBlocking {
            draftStore.save(originalDraft)
        }

        var copiedText: String? = null
        var sharedPair: Pair<String, String>? = null
        val coordinator = BuildBranchCoordinator(
            gitHub = provider,
            artifacts = InMemoryArtifactStore(),
            identity = DefaultTaskIdentityGenerator(),
            promptBuilder = AgentPromptBuilder(),
            dispatcher = UnconfinedTestDispatcher(),
            records = InMemoryTaskRecordStore(),
            clock = { 1_000L },
            newCorrelationId = { "cid" },
        )
        val vm = BuildBranchViewModel(
            savedStateHandle = SavedStateHandle(),
            coordinator = coordinator,
            tokenSource = InMemoryGitHubTokenSource(),
            clipboard = { text -> copiedText = text; true },
            draftStore = draftStore,
            credentialPersistence = NoOpCredentialPersistence(),
            provisionedTaskRepository = null,
            share = { title, text -> sharedPair = title to text; true },
        )

        composeRule.setContent { BuildBranchScreen(viewModel = vm) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_draft_export_draft-exp").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_export_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_export_overrides_warning").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_export_copy").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_home_notice").assertIsDisplayed()
        assertTrue(copiedText?.contains("\"Draft Export Target\"") == true)

        composeRule.onNodeWithTag("bbranch_draft_export_draft-exp").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_export_share").performClick()
        composeRule.waitForIdle()

        assertEquals("Draft Export Target", sharedPair?.first)
        assertEquals(copiedText, sharedPair?.second)
        assertEquals(originalDraft, runBlocking { draftStore.load("draft-exp") })
    }
}
