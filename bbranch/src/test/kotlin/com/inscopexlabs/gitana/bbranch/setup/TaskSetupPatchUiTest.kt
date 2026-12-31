package com.inscopexlabs.gitana.bbranch.setup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.application.InMemoryProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchApplicationService
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.ui.task.TaskScreen
import com.inscopexlabs.gitana.bbranch.ui.task.TaskViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class TaskSetupPatchUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var port: FakeGitHubPort
    private lateinit var repo: InMemoryProvisionedTaskRepository
    private lateinit var journal: InMemoryOperationJournal
    private lateinit var viewModel: TaskSetupViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        port = FakeGitHubPort()
        repo = InMemoryProvisionedTaskRepository()
        journal = InMemoryOperationJournal()
        val identity = FakeIdentityGenerator()
        viewModel = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = InMemoryTaskSetupDraftStore(),
            publishedStore = InMemoryPublishedContractStore(),
            templateStore = InMemoryTemplateStore(),
            gitHub = port,
            tokenSource = InMemoryGitHubTokenSource(),
            identity = identity,
            provisioner = ContractProvisioner(port, journal, identity),
            provisionedTaskRepository = repo,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `patch capability choice updates draft and shows plain-language explanation`() {
        composeRule.setContent {
            TaskSetupScreen(viewModel = viewModel)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_repository_field").performScrollTo().performTextInput("acme/widgets")
        composeRule.onNodeWithTag("bbranch_setup_token_field").performScrollTo().performTextInput("ghp_secret")
        composeRule.onNodeWithTag("bbranch_setup_test_connection").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()

        composeRule.onNodeWithTag("bbranch_setup_title_field").performScrollTo().performTextInput("Patch UI task")
        composeRule.onNodeWithTag("bbranch_setup_objective_field").performScrollTo().performTextInput("Deliver a patch.")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()

        composeRule.onNodeWithTag("bbranch_setup_new_path_field").performScrollTo().performTextInput("src/Hello.kt")
        composeRule.onNodeWithTag("bbranch_setup_add_file_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_capability_patch_only").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_capability_patch_hint").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_capability_patch_only_radio").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(AgentCapability.PATCH_ONLY, viewModel.uiState.value.draft.capability)
    }

    @Test
    fun `provision opens TaskScreen where patch intake blocks apply until admission succeeds and confirms branch deletion`() {
        var openedTaskViewModel by mutableStateOf<TaskViewModel?>(null)
        composeRule.setContent {
            val active = openedTaskViewModel
            if (active == null) {
                TaskSetupScreen(
                    viewModel = viewModel,
                    onProvisioned = { taskId ->
                        openedTaskViewModel = TaskViewModel(
                            taskId = taskId,
                            savedStateHandle = SavedStateHandle(),
                            provisionedTaskRepository = repo,
                            gitHub = port,
                            archive = VerifiedArchive(tempFolder.newFolder("archive"), Dispatchers.Main),
                            patchAdmission = PatchAdmissionService(port),
                            patchApplication = PatchApplicationService(port, journal),
                        )
                    },
                )
            } else {
                TaskScreen(viewModel = active, onClose = { openedTaskViewModel = null })
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_repository_field").performScrollTo().performTextInput("acme/widgets")
        composeRule.onNodeWithTag("bbranch_setup_token_field").performScrollTo().performTextInput("ghp_secret")
        composeRule.onNodeWithTag("bbranch_setup_test_connection").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()

        composeRule.onNodeWithTag("bbranch_setup_title_field").performScrollTo().performTextInput("Patch flow")
        composeRule.onNodeWithTag("bbranch_setup_objective_field").performScrollTo().performTextInput("Update Hello.kt")
        viewModel.onSuccessCriterionAdded("The delivered file exists.")
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()

        composeRule.onNodeWithTag("bbranch_setup_new_path_field").performScrollTo().performTextInput("src/Hello.kt")
        composeRule.onNodeWithTag("bbranch_setup_add_file_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()

        composeRule.onNodeWithTag("bbranch_setup_capability_patch_only_radio").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Single primary action Provision task freezes BTC 1.3, provisions branch, and opens TaskScreen
        composeRule.onNodeWithTag("bbranch_setup_provision_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_task_screen").assertIsDisplayed()
        val taskVm = openedTaskViewModel!!
        val task = taskVm.uiState.value.provisioned!!
        port.seedCommitFile(task.branchHeadSha, "src/Hello.kt", "package h\nval v = 1\n", task.branch)

        composeRule.onNodeWithTag("bbranch_task_tab_delivery").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_patch_intake").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_patch_trust_notice").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_patch_apply").performScrollTo().assertIsNotEnabled()

        val validPatch = """
            --- a/src/Hello.kt
            +++ b/src/Hello.kt
            @@ -1,2 +1,2 @@
             package h
            -val v = 1
            +val v = 2
        """.trimIndent() + "\n"
        composeRule.onNodeWithTag("bbranch_patch_text_field").performScrollTo().performTextInput("Contract: " + openedTaskViewModel!!.currentContract()!!.digest() + "\n" + validPatch)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_patch_apply").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("bbranch_patch_validate").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_patch_admitted_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_patch_summary").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_patch_apply").performScrollTo().assertIsEnabled()

        composeRule.onNodeWithTag("bbranch_patch_preview_all").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_patch_diff_dialog").assertIsDisplayed()
        composeRule.onNode(hasText("Close") and hasAnyAncestor(isDialog())).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_patch_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(SetupNotice.PATCH_APPLIED, taskVm.uiState.value.notice)

        composeRule.onNodeWithTag("bbranch_task_tab_details").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_delete_branch").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("bbranch_delivery_collect").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(SetupNotice.ARCHIVE_VERIFIED, taskVm.uiState.value.notice)
        composeRule.onNodeWithTag("bbranch_delete_branch").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_delete_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_delete_confirm_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_delete_unmerged_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_delete_unmerged_button").performClick()
        composeRule.waitForIdle()

        assertEquals(SetupNotice.BRANCH_DELETED, taskVm.uiState.value.notice)
        assertFalse(port.branches.containsKey(task.branch))
    }
}
