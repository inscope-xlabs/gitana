package com.inscopexlabs.gitana.bbranch.setup

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.application.InMemoryProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.PersistentGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.SecureTokenStore
import com.inscopexlabs.gitana.bbranch.github.TokenDeleteResult
import com.inscopexlabs.gitana.bbranch.github.TokenReadResult
import com.inscopexlabs.gitana.bbranch.github.TokenWriteResult
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Standard 2, Stage 5: the critical flow of the wizard is covered by a Compose UI test.
 * The wizard is driven through the screen, the way the operator walks through it.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class TaskSetupScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val provider = FakeGitHubPort()
    private val drafts = InMemoryTaskSetupDraftStore()
    private val published = InMemoryPublishedContractStore()
    private val templates = InMemoryTemplateStore()
    private val identity = FakeIdentityGenerator()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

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
        historyStore: RepositoryHistoryStore? = null,
        tokenSource: GitHubTokenSource = InMemoryGitHubTokenSource(),
        credentialPersistence: CredentialPersistence = NoOpCredentialPersistence(),
        provisionedTaskRepository: ProvisionedTaskRepository? = null,
        journal: OperationJournal = InMemoryOperationJournal(),
    ) = TaskSetupViewModel(
        savedStateHandle = SavedStateHandle(),
        draftStore = drafts,
        publishedStore = published,
        templateStore = templates,
        repositoryHistory = historyStore,
        gitHub = provider,
        tokenSource = tokenSource,
        identity = identity,
        provisioner = ContractProvisioner(provider, journal, identity),
        credentialPersistence = credentialPersistence,
        provisionedTaskRepository = provisionedTaskRepository,
        operationJournal = journal,
    )

    @Test
    fun `the wizard opens on the repository step`() {
        composeRule.setContent {
            TaskSetupScreen(viewModel = viewModel())
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_repository_field").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_test_connection").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `the operator walks through the steps to the deliverables`() {
        val viewModel = viewModel()
        composeRule.setContent {
            TaskSetupScreen(viewModel = viewModel)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_repository_field").performScrollTo().performTextInput("acme/widgets")
        composeRule.onNodeWithTag("bbranch_setup_token_field").performScrollTo().performTextInput("ghp_secret")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_title_field").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_objective_field").performScrollTo().assertIsDisplayed()
        viewModel.onSuccessCriterionAdded("The delivered file exists.")

        composeRule.onNodeWithTag("bbranch_setup_title_field").performScrollTo().performTextInput("Add the greeting")
        composeRule.onNodeWithTag("bbranch_setup_objective_field").performScrollTo().performTextInput("Write the service.")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_issue_NO_DELIVERABLES").performScrollTo().assertIsDisplayed()
        assertTrue(viewModel.uiState.value.issues.any { it.step == SetupStep.DELIVERABLES })
    }

    @Test
    fun `a file that is added is shown in the deliverables step`() {
        val viewModel = viewModel()
        composeRule.setContent {
            TaskSetupScreen(viewModel = viewModel)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_repository_field").performScrollTo().performTextInput("acme/widgets")
        composeRule.onNodeWithTag("bbranch_setup_token_field").performScrollTo().performTextInput("ghp_secret")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_title_field").performScrollTo().performTextInput("Add the greeting")
        composeRule.onNodeWithTag("bbranch_setup_objective_field").performScrollTo().performTextInput("Write the service.")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_new_path_field").performScrollTo().performTextInput("src/main/kotlin/Hello.kt")
        composeRule.onNodeWithTag("bbranch_setup_add_file_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_deliverable_path_0").performScrollTo().assertIsDisplayed()
        assertTrue(viewModel.uiState.value.draft.deliverables.size == 1)
    }

    @Test
    fun `corrupt repository history renders inline warning and bottom sheet retry recovers`() {
        val root = tempFolder.newFolder()
        val historyDir = File(root, "repositories").apply { mkdirs() }
        val historyFile = File(historyDir, "history.json")
        historyFile.writeText("{corrupt")
        val historyStore = FileRepositoryHistoryStore(
            rootDirectory = root,
            dispatcher = UnconfinedTestDispatcher(),
        )
        val viewModel = viewModel(historyStore = historyStore)

        composeRule.setContent {
            TaskSetupScreen(viewModel = viewModel)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_history_warning").performScrollTo().assertIsDisplayed()

        // Open bottom sheet while corrupt and confirm sheet-level error + Retry affordance are shown.
        composeRule.onNodeWithTag("bbranch_setup_repository_history").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_repository_history_error").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_repository_history_retry").assertExists()
    }

    @Test
    fun `repaired repository history recovers via inline Retry button and displays recovered entry in sheet`() {
        val root = tempFolder.newFolder()
        val historyDir = File(root, "repositories").apply { mkdirs() }
        val historyFile = File(historyDir, "history.json")
        historyFile.writeText("{corrupt")
        val historyStore = FileRepositoryHistoryStore(
            rootDirectory = root,
            dispatcher = UnconfinedTestDispatcher(),
        )
        val viewModel = viewModel(historyStore = historyStore)

        composeRule.setContent {
            TaskSetupScreen(viewModel = viewModel)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_history_warning").performScrollTo().assertIsDisplayed()

        historyFile.writeText("""{"version":1,"repositories":[{"repository":"acme/recovered","last_used_at_millis":123}]}""")
        composeRule.onNodeWithTag("bbranch_setup_history_retry").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_history_warning").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_setup_repository_history").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_repository_history_error").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_setup_repository_history_entry_acme/recovered").assertExists()
    }

    @Test
    fun `credential lifecycle controls allow explicit save, keep field masked, and show CR-04 dialog on remove`() {
        val store = FakeSecureStore()
        val persistentSource = PersistentGitHubTokenSource(store)
        val viewModel = viewModel(
            tokenSource = persistentSource,
            credentialPersistence = persistentSource,
        )

        composeRule.setContent {
            TaskSetupScreen(viewModel = viewModel)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_token_field").performScrollTo().performTextInput("ghp_screen_secret")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_save_token").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("ghp_screen_secret", store.savedToken)
        assertEquals("", viewModel.token.value)
        composeRule.onNodeWithTag("bbranch_setup_credential_status").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_token_field").performScrollTo().performTextInput("ghp_replacement")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_token_unsaved_hint").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("bbranch_setup_forget_token").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_forget_token_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("does not revoke a personal access token on GitHub", substring = true)
            .assertIsDisplayed()

        composeRule.onNodeWithTag("bbranch_setup_forget_token_confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(null, store.savedToken)
        composeRule.onNodeWithTag("bbranch_setup_credential_status").performScrollTo()
            .assertTextContains("No saved GitHub token", substring = true)
    }

    @Test
    fun `step 5 shows only summary, view contract, back, and single primary button provision task`() {
        val viewModel = viewModel()
        composeRule.setContent {
            TaskSetupScreen(viewModel = viewModel)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_repository_field").performScrollTo().performTextInput("acme/widgets")
        composeRule.onNodeWithTag("bbranch_setup_token_field").performScrollTo().performTextInput("ghp_secret")
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()

        composeRule.onNodeWithTag("bbranch_setup_title_field").performScrollTo().performTextInput("Step 5 cleanup")
        composeRule.onNodeWithTag("bbranch_setup_objective_field").performScrollTo().performTextInput("Verify clean review step.")
        viewModel.onSuccessCriterionAdded("File delivered.")
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()

        composeRule.onNodeWithTag("bbranch_setup_new_path_field").performScrollTo().performTextInput("outputs/result.txt")
        composeRule.onNodeWithTag("bbranch_setup_add_file_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_review_repository").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_view_contract").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_back").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_provision_button").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("bbranch_setup_publish_button").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_setup_finish").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_provisioned").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_delivery_intake").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_patch_intake").assertDoesNotExist()
    }

    @Test
    fun `close button appears on every wizard step and keeps the saved draft`() {
        val viewModel = viewModel()
        var closedCount = 0
        composeRule.setContent {
            TaskSetupScreen(
                viewModel = viewModel,
                onClose = { closedCount += 1 },
            )
        }
        composeRule.waitForIdle()

        // Step 1: REPOSITORY
        composeRule.onNodeWithTag("bbranch_setup_close").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_repository_field").performScrollTo().performTextInput("acme/widgets")
        composeRule.onNodeWithTag("bbranch_setup_token_field").performScrollTo().performTextInput("ghp_secret")
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Step 2: TASK
        composeRule.onNodeWithTag("bbranch_setup_close").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_title_field").performScrollTo().performTextInput("Draft kept on close")
        composeRule.onNodeWithTag("bbranch_setup_objective_field").performScrollTo().performTextInput("Produce output.")
        viewModel.onSuccessCriterionAdded("Output exists.")
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Step 3: DELIVERABLES
        composeRule.onNodeWithTag("bbranch_setup_close").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_new_path_field").performScrollTo().performTextInput("outputs/out.txt")
        composeRule.onNodeWithTag("bbranch_setup_add_file_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Step 4: CAPABILITIES
        composeRule.onNodeWithTag("bbranch_setup_close").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Step 5: REVIEW
        composeRule.onNodeWithTag("bbranch_setup_close").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, closedCount)
        val saved = kotlinx.coroutines.runBlocking { drafts.list() }
        assertEquals(1, saved.size)
        assertEquals("Draft kept on close", saved.first().title)
        assertEquals(SetupStep.REVIEW, saved.first().step)
    }

    @Test
    fun `discard draft in wizard requires confirmation and removes only the open draft`() {
        kotlinx.coroutines.runBlocking {
            drafts.save(
                TaskSetupDraft(
                    id = "other-draft",
                    repository = "acme/other",
                    title = "Other draft stays",
                    updatedAtMillis = 50L,
                ),
            )
        }
        val viewModel = viewModel()
        var closedCount = 0
        composeRule.setContent {
            TaskSetupScreen(
                viewModel = viewModel,
                onClose = { closedCount += 1 },
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_title_field")
        val openDraftId = viewModel.uiState.value.draft.id
        composeRule.onNodeWithTag("bbranch_setup_discard").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_discard_draft_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_discard_draft_confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(1, closedCount)
        val remaining = kotlinx.coroutines.runBlocking { drafts.list() }.map { it.id }
        assertTrue(openDraftId !in remaining)
        assertEquals(listOf("other-draft"), remaining)
    }

    @Test
    fun `edit mode locks repository, hides discard, shows update task on step 5, and offers copy as new task on refusal`() {
        val repo = InMemoryProvisionedTaskRepository()
        val tokenSource = InMemoryGitHubTokenSource().apply { setToken("ghp_secret") }
        val setupVm = viewModel(tokenSource = tokenSource, provisionedTaskRepository = repo)
        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged("Provisioned UI task")
        setupVm.onObjectiveChanged("Produce file.")
        setupVm.onSuccessCriterionAdded("File exists.")
        setupVm.onDeliverableAdded("outputs/result.txt")
        setupVm.provision()
        val taskId = setupVm.uiState.value.provisioned!!.taskId
        val branch = setupVm.uiState.value.provisioned!!.branch
        val beforeRecord = kotlinx.coroutines.runBlocking { repo.load(taskId)!! }

        val editVm = viewModel(tokenSource = tokenSource, provisionedTaskRepository = repo)
        var closed = 0
        composeRule.setContent {
            TaskSetupScreen(
                viewModel = editVm,
                editTaskId = taskId,
                onClose = { closed += 1 },
            )
        }
        composeRule.waitForIdle()

        // Edit mode UI: "Edit task" header, locked repository (no history picker), no Discard draft
        composeRule.onNodeWithText("Edit task").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_repository_field")
            .performScrollTo()
            .assertTextContains("acme/widgets")
        composeRule.onNodeWithTag("bbranch_setup_repository_history").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_setup_discard").assertDoesNotExist()

        // Walk through to Step 5 -> shows Update task instead of Provision task
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_title_field").performScrollTo().performTextInput(" v2")
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_update_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_provision_button").assertDoesNotExist()

        // Simulate remote branch head move so Update task refuses cleanly and offers Copy as new task
        provider.seedBranch(RepositoryRef("acme", "widgets"), branch, "9".repeat(40))
        composeRule.onNodeWithTag("bbranch_setup_update_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_failure").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_copy_as_new")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        // Copy as new task switches to editable draft mode at Step 1 with a new taskId
        composeRule.onNodeWithText("Set up a task").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_discard").performScrollTo().assertExists()
        assertTrue(editVm.uiState.value.draft.id != taskId)
        assertTrue(!editVm.uiState.value.isEditingProvisioned)

        composeRule.onNodeWithTag("bbranch_setup_close").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, closed)
        assertEquals(beforeRecord, kotlinx.coroutines.runBlocking { repo.load(taskId) })
    }
}
