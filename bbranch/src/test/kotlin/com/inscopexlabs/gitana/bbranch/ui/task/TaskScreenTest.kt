package com.inscopexlabs.gitana.bbranch.ui.task

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchAdmissionService
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchApplicationService
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.setup.AgentCapability
import com.inscopexlabs.gitana.bbranch.setup.FakeIdentityGenerator
import com.inscopexlabs.gitana.bbranch.setup.InMemoryPublishedContractStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTemplateStore
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class TaskScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var port: FakeGitHubPort
    private lateinit var repo: InMemoryProvisionedTaskRepository
    private lateinit var identity: FakeIdentityGenerator
    private lateinit var journal: InMemoryOperationJournal

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        port = FakeGitHubPort()
        repo = InMemoryProvisionedTaskRepository()
        identity = FakeIdentityGenerator()
        journal = InMemoryOperationJournal()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun provisionAndBuildViewModel(
        title: String = "Patch task",
        deliverablePath: String = "src/Hello.kt",
        capability: AgentCapability = AgentCapability.PATCH_ONLY,
    ): TaskViewModel {
        val tokenSource = InMemoryGitHubTokenSource().apply { setToken("ghp_secret") }
        val setupVm = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = InMemoryTaskSetupDraftStore(),
            publishedStore = InMemoryPublishedContractStore(),
            templateStore = InMemoryTemplateStore(),
            gitHub = port,
            tokenSource = tokenSource,
            identity = identity,
            provisioner = ContractProvisioner(port, journal, identity),
            provisionedTaskRepository = repo,
        )
        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged(title)
        setupVm.onObjectiveChanged("Implement and deliver file.")
        setupVm.onSuccessCriterionAdded("File exists.")
        setupVm.onDeliverableAdded(deliverablePath)
        setupVm.onCapabilityChanged(capability)
        setupVm.provision()

        val taskId = setupVm.uiState.value.provisioned!!.taskId
        return TaskViewModel(
            taskId = taskId,
            savedStateHandle = SavedStateHandle(),
            provisionedTaskRepository = repo,
            gitHub = port,
            clipboard = { true },
            share = { _, _ -> true },
            committer = GitDataCommitter(port, journal),
            archive = VerifiedArchive(tempFolder.newFolder("archive"), Dispatchers.Main),
            patchAdmission = PatchAdmissionService(port),
            patchApplication = PatchApplicationService(port, journal),
        )
    }

    @Test
    fun `header shows status label and primary action progresses through every state`() {
        val vm = provisionAndBuildViewModel(
            title = "Header flow",
            deliverablePath = "outputs/result.txt",
            capability = AgentCapability.TEXT_ONLY,
        )
        var closed = false

        composeRule.setContent {
            TaskScreen(viewModel = vm, onClose = { closed = true })
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_task_title").assertTextContains("Header flow")
        composeRule.onNodeWithTag("bbranch_task_repository").assertTextContains("acme/widgets")
        composeRule.onNodeWithTag("bbranch_task_status_label").assertTextContains("Provisioned")
        composeRule.onNodeWithTag("bbranch_task_primary_action").assertTextContains("Copy handoff")

        // Switch to Delivery tab and enter valid structured text
        composeRule.onNodeWithTag("bbranch_task_tab_delivery").performClick()
        composeRule.waitForIdle()
        val contract = vm.currentContract()!!
        composeRule.onNodeWithTag("bbranch_delivery_text_field")
            .performScrollTo()
            .performTextInput(envelopeOf(contract))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_task_status_label").assertTextContains("Submitted")
        composeRule.onNodeWithTag("bbranch_task_primary_action")
            .performScrollTo()
            .assertTextContains("Check delivery")
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_task_primary_action")
            .performScrollTo()
            .assertTextContains("Commit")
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_task_status_label").assertTextContains("Committed")
        composeRule.onNodeWithTag("bbranch_task_primary_action")
            .performScrollTo()
            .assertTextContains("Collect files")
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_task_primary_action").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_task_close").performScrollTo().performClick()
        assertTrue(closed)
    }

    @Test
    fun `patch delivery flow validates applies collects and asks confirmation before deleting branch`() {
        val vm = provisionAndBuildViewModel(
            title = "Patch UI flow",
            deliverablePath = "src/Hello.kt",
            capability = AgentCapability.PATCH_ONLY,
        )
        val task = vm.uiState.value.provisioned!!
        port.seedCommitFile(task.branchHeadSha, "src/Hello.kt", "package h\nval v = 1\n", task.branch)

        composeRule.setContent {
            TaskScreen(viewModel = vm, onClose = {})
        }
        composeRule.waitForIdle()

        // Handoff tab is shown initially
        composeRule.onNodeWithTag("bbranch_provisioned").assertIsDisplayed()

        // Delivery tab shows patch intake and apply stays disabled until admitted
        composeRule.onNodeWithTag("bbranch_task_tab_delivery").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_patch_intake").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_patch_apply").performScrollTo().assertIsNotEnabled()

        val validPatch = """
            --- a/src/Hello.kt
            +++ b/src/Hello.kt
            @@ -1,2 +1,2 @@
             package h
            -val v = 1
            +val v = 2
        """.trimIndent() + "\n"
        composeRule.onNodeWithTag("bbranch_patch_text_field").performScrollTo().performTextInput("Contract: " + vm.currentContract()!!.digest() + "\n" + validPatch)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_patch_apply").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("bbranch_patch_validate").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_patch_admitted_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_patch_apply").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(SetupNotice.PATCH_APPLIED, vm.uiState.value.notice)

        // Details tab: delete blocked until collected, view contract works, collect enables delete + confirm dialog
        composeRule.onNodeWithTag("bbranch_task_tab_details").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_digest").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_delete_branch").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("bbranch_delete_blocked_hint").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("bbranch_delivery_collect").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(SetupNotice.ARCHIVE_VERIFIED, vm.uiState.value.notice)

        composeRule.onNodeWithTag("bbranch_delete_branch").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_delete_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_delete_confirm_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_delete_unmerged_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_delete_unmerged_button").performClick()
        composeRule.waitForIdle()

        assertEquals(SetupNotice.BRANCH_DELETED, vm.uiState.value.notice)
        assertFalse(port.branches.containsKey(task.branch))
    }

    @Test
    fun `edit task button invokes onEditTask with current taskId`() {
        val vm = provisionAndBuildViewModel(
            title = "Editable provisioned task",
            deliverablePath = "outputs/result.txt",
            capability = AgentCapability.TEXT_ONLY,
        )
        var editedTaskId: String? = null

        composeRule.setContent {
            TaskScreen(
                viewModel = vm,
                onEditTask = { editedTaskId = it },
                onClose = {},
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_task_edit")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(vm.uiState.value.provisioned!!.taskId, editedTaskId)
    }

    @Test
    fun `details tab export shows omitted overrides before copy or share and leaves header and task unchanged`() {
        val tokenSource = InMemoryGitHubTokenSource().apply { setToken("ghp_secret") }
        val setupVm = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = InMemoryTaskSetupDraftStore(),
            publishedStore = InMemoryPublishedContractStore(),
            templateStore = InMemoryTemplateStore(),
            gitHub = port,
            tokenSource = tokenSource,
            identity = identity,
            provisioner = ContractProvisioner(port, journal, identity),
            provisionedTaskRepository = repo,
        )
        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged("Details Export Task")
        setupVm.onObjectiveChanged("Export from details tab.")
        setupVm.onSuccessCriterionAdded("Export parses cleanly.")
        setupVm.onDeliverableAdded("docs/summary.md")
        setupVm.onExecutionDurationChanged("1800")
        setupVm.onCapabilityChanged(AgentCapability.PATCH_ONLY)
        setupVm.provision()

        val taskId = setupVm.uiState.value.provisioned!!.taskId
        val beforeRecord = kotlinx.coroutines.runBlocking { repo.load(taskId)!! }

        var copiedText: String? = null
        var sharedPair: Pair<String, String>? = null
        val vm = TaskViewModel(
            taskId = taskId,
            savedStateHandle = SavedStateHandle(),
            provisionedTaskRepository = repo,
            gitHub = port,
            clipboard = { text -> copiedText = text; true },
            share = { title, text -> sharedPair = title to text; true },
            committer = GitDataCommitter(port, journal),
            archive = VerifiedArchive(tempFolder.newFolder("archive"), Dispatchers.Main),
            patchAdmission = PatchAdmissionService(port),
            patchApplication = PatchApplicationService(port, journal),
            identity = identity,
        )

        composeRule.setContent {
            TaskScreen(viewModel = vm, onClose = {})
        }
        composeRule.waitForIdle()

        // Header and Handoff tab do not expose Export task.
        composeRule.onNodeWithTag("bbranch_task_export").assertDoesNotExist()

        // Switch to Details tab -> Export task is visible.
        composeRule.onNodeWithTag("bbranch_task_tab_details").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_task_export").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_export_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_export_overrides_warning").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_export_copy").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_notice").performScrollTo().assertIsDisplayed()
        assertTrue(copiedText?.contains("\"Details Export Task\"") == true)

        composeRule.onNodeWithTag("bbranch_task_export").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_export_share").performClick()
        composeRule.waitForIdle()

        assertEquals("Details Export Task", sharedPair?.first)
        assertEquals(copiedText, sharedPair?.second)
        assertEquals(beforeRecord, kotlinx.coroutines.runBlocking { repo.load(taskId) })
    }

    @Test
    fun `details tab export refuses and names unreadable input in UI`() {
        val tokenSource = InMemoryGitHubTokenSource().apply { setToken("ghp_secret") }
        val setupVm = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = InMemoryTaskSetupDraftStore(),
            publishedStore = InMemoryPublishedContractStore(),
            templateStore = InMemoryTemplateStore(),
            gitHub = port,
            tokenSource = tokenSource,
            identity = identity,
            provisioner = ContractProvisioner(port, journal, identity),
            provisionedTaskRepository = repo,
        )
        setupVm.start(null)
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_secret")
        setupVm.onTitleChanged("Unreadable Input UI")
        setupVm.onObjectiveChanged("Ensure error names input.")
        setupVm.onSuccessCriterionAdded("Refuses.")
        setupVm.onDeliverableAdded("docs/out.md")
        setupVm.onInputAdded("missing-notes.md", "Some context")
        setupVm.provision()

        val taskId = setupVm.uiState.value.provisioned!!.taskId
        val vm = TaskViewModel(
            taskId = taskId,
            savedStateHandle = SavedStateHandle(),
            provisionedTaskRepository = repo,
            gitHub = port,
            clipboard = { true },
            share = { _, _ -> true },
            committer = GitDataCommitter(port, journal),
            archive = VerifiedArchive(tempFolder.newFolder("archive"), Dispatchers.Main),
            patchAdmission = PatchAdmissionService(port),
            patchApplication = PatchApplicationService(port, journal),
            identity = identity,
        )

        composeRule.setContent {
            TaskScreen(viewModel = vm, onClose = {})
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_task_tab_details").performScrollTo().performClick()
        composeRule.waitForIdle()

        port.failure = com.inscopexlabs.gitana.bbranch.github.GitHubProviderException(404, "Not Found")
        composeRule.onNodeWithTag("bbranch_task_export").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_export_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_setup_failure").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("missing-notes.md", substring = true).assertIsDisplayed()
    }
}

private fun envelopeOf(contract: BuildTaskContract): String {
    val path = contract.delivery.requiredArtifacts[0].path
    val manifest = "{\"files\":[{\"path\":\"" + path + "\",\"media_type\":\"text/plain\"}]}"
    return listOf(
        "--- BEGIN GITANA DELIVERY v1 ---",
        "contract: " + contract.contract.name,
        "contract_version: " + contract.contract.version,
        "contract_digest: " + contract.digest(),
        "task_id: " + contract.task.taskId,
        "execution_id: " + contract.task.executionId,
        "manifest: " + manifest,
        "--- FILE " + path + " ---",
        "hello",
        "--- END FILE " + path + " ---",
        "--- END GITANA DELIVERY v1 ---",
    ).joinToString("\n")
}
