package com.inscopexlabs.gitana.bbranch.setup

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboardReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Stage 6.2 tests for the authoring prompt resource, [TaskPackageImportViewModel], and [TaskPackageImportScreen].
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class TaskPackageImportTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeIdentityGenerator : TaskIdentityGenerator {
        private var taskCounter = 0
        private var execCounter = 0

        override fun newTaskId(): String = "task-imp-${++taskCounter}"
        override fun newExecutionId(taskId: String): String = "exec-imp-${++execCounter}"
        override fun branchName(taskId: String): String = "bbranch/$taskId"
        override fun taskDirectory(taskId: String): String = ".bbranch/tasks/$taskId"
        override fun outputDirectory(taskId: String): String = ".bbranch/tasks/$taskId/outputs"
        override fun outputPath(taskId: String, fileName: String): String = ".bbranch/tasks/$taskId/outputs/$fileName"
        override fun rejectionReason(taskId: String, path: String): String? = null
        override fun rejectionReasonForFileName(fileName: String): String? = null
    }

    private class FailingOnSecondSaveDraftStore(
        private val delegate: InMemoryTaskSetupDraftStore = InMemoryTaskSetupDraftStore(),
    ) : TaskSetupDraftStore by delegate {
        private var saveCount = 0

        override suspend fun save(draft: TaskSetupDraft) {
            saveCount += 1
            if (saveCount == 2) {
                throw IllegalStateException("disk full")
            }
            delegate.save(draft)
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun extractExampleJsonFromPrompt(prompt: String): String {
        val start = prompt.indexOf("```json")
        assertTrue("Prompt resource must contain a ```json example fence", start >= 0)
        val afterStart = start + "```json".length
        val end = prompt.indexOf("```", afterStart)
        assertTrue("Prompt resource ```json fence must be closed", end > afterStart)
        return prompt.substring(afterStart, end).trim()
    }

    private fun singleTaskPackageJson(
        repository: String? = "acme/widgets",
        title: String = "Imported Single Task",
    ): String {
        val repoLine = if (repository != null) "\"repository\": \"$repository\"," else ""
        return """
            {
              "package": "bbranch-task-package",
              "version": 1,
              "tasks": [
                {
                  $repoLine
                  "title": "$title",
                  "objective": "Produce the imported deliverable.",
                  "description": "Plain instructions for the working agent.",
                  "success_criteria": ["Deliverable exists and is readable"],
                  "deliverables": [
                    { "path": "docs/imported.md", "required": true, "description": "Output document" }
                  ],
                  "inputs": [
                    { "path": "notes.txt", "content": "Background notes" }
                  ],
                  "agent_capability": "patch"
                }
              ]
            }
        """.trimIndent()
    }

    private fun twoTaskPackageJson(): String = """
        {
          "package": "bbranch-task-package",
          "version": 1,
          "tasks": [
            {
              "repository": "acme/one",
              "title": "First Imported Task",
              "objective": "Write first deliverable.",
              "success_criteria": ["First deliverable present"],
              "deliverables": [{ "path": "docs/first.md", "required": true }],
              "agent_capability": "git"
            },
            {
              "title": "Second Imported Task",
              "objective": "Write second deliverable.",
              "success_criteria": ["Second deliverable present"],
              "deliverables": [{ "path": "docs/second.md", "required": true }],
              "agent_capability": "text"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `prompt resource loads and its JSON example parses cleanly`() {
        val prompt = TaskPackagePrompt.load()
        assertTrue(prompt.contains("Write a Build Branch task package from the requirements I give you."))
        assertTrue(prompt.contains("Check before sending:"))

        val exampleJson = extractExampleJsonFromPrompt(prompt)
        val parsed = TaskPackage.parse(exampleJson)
        assertTrue("Expected Success but got $parsed", parsed is TaskPackageParseResult.Success)
        val pkg = (parsed as TaskPackageParseResult.Success).taskPackage
        assertEquals(1, pkg.tasks.size)
        val task = pkg.tasks.single()
        assertEquals("owner/name", task.repository)
        assertEquals("Task status guide", task.title)
        assertEquals(AgentCapability.PATCH_ONLY, task.agentCapability)
        assertEquals(listOf("docs/status-guide.md"), task.deliverables.map { it.path })
        assertEquals(listOf("facts.md"), task.inputs.map { it.path })
    }

    @Test
    fun `single-task import creates draft only, applies wizard validation, and emits Single outcome`() = runBlocking {
        val draftStore = InMemoryTaskSetupDraftStore()
        val gitHub = FakeGitHubPort()
        val vm = TaskPackageImportViewModel(
            draftStore = draftStore,
            identity = FakeIdentityGenerator(),
            clipboard = BuildBranchClipboard { true },
            clipboardReader = BuildBranchClipboardReader { null },
            clock = { 5_000L },
        )

        vm.onInputChanged(singleTaskPackageJson(repository = null, title = "No Repo Yet"))
        vm.importPackage()

        val outcome = vm.uiState.value.importedOutcome
        assertTrue(outcome is ImportOutcome.Single)
        val draftId = (outcome as ImportOutcome.Single).draftId
        assertEquals(1, draftStore.list().size)
        val savedDraft = draftStore.load(draftId)!!
        assertEquals("No Repo Yet", savedDraft.title)
        assertEquals("", savedDraft.repository)
        assertEquals(SetupStep.REPOSITORY, savedDraft.step)
        assertNull(savedDraft.publishedDigest)
        assertEquals(0, gitHub.branches.size)

        // Normal wizard validation & repository check still apply when the draft opens.
        val setupVm = TaskSetupViewModel(
            savedStateHandle = SavedStateHandle(),
            draftStore = draftStore,
            publishedStore = InMemoryPublishedContractStore(),
            templateStore = InMemoryTemplateStore(),
            repositoryHistory = InMemoryRepositoryHistoryStore(),
            gitHub = gitHub,
            tokenSource = InMemoryGitHubTokenSource(),
            identity = FakeIdentityGenerator(),
            provisioner = ContractProvisioner(
                gitHub = gitHub,
                journal = InMemoryOperationJournal(),
                identity = FakeIdentityGenerator(),
            ),
        )
        setupVm.start(draftId = draftId)
        val setupState = setupVm.uiState.value
        assertEquals(draftId, setupState.draft.id)
        assertEquals(SetupStep.REPOSITORY, setupState.step)
        assertTrue(
            "Wizard must still require repository on step 1",
            setupState.issues.any { it.step == SetupStep.REPOSITORY && it.blocking },
        )
        setupVm.onRepositoryChanged("acme/widgets")
        setupVm.onTokenChanged("ghp_test")
        assertTrue(
            "Wizard must validate imported deliverable and criteria cleanly once repository and token are set",
            setupVm.uiState.value.issues.none { it.blocking },
        )
    }

    @Test
    fun `multi-task import saves all drafts in order and emits Multiple outcome`() = runBlocking {
        val draftStore = InMemoryTaskSetupDraftStore()
        val vm = TaskPackageImportViewModel(
            draftStore = draftStore,
            identity = FakeIdentityGenerator(),
            clipboard = BuildBranchClipboard { true },
            clipboardReader = BuildBranchClipboardReader { null },
            clock = { 1_000L },
        )

        vm.onInputChanged(twoTaskPackageJson())
        vm.importPackage()

        val outcome = vm.uiState.value.importedOutcome
        assertEquals(ImportOutcome.Multiple(2), outcome)
        val drafts = draftStore.list()
        assertEquals(2, drafts.size)
        assertEquals(listOf("First Imported Task", "Second Imported Task"), drafts.map { it.title })
    }

    @Test
    fun `bad package creates no drafts and reports task number, field, and reason`() = runBlocking {
        val draftStore = InMemoryTaskSetupDraftStore()
        val vm = TaskPackageImportViewModel(
            draftStore = draftStore,
            identity = FakeIdentityGenerator(),
            clipboard = BuildBranchClipboard { true },
            clipboardReader = BuildBranchClipboardReader { null },
        )

        val badJson = """
            {
              "package": "bbranch-task-package",
              "version": 1,
              "tasks": [
                {
                  "title": "Valid First",
                  "objective": "Do something valid.",
                  "success_criteria": ["Check"],
                  "deliverables": [{ "path": "docs/ok.md" }]
                },
                {
                  "title": "Bad Second",
                  "objective": "Tries to write into .git.",
                  "success_criteria": ["Check"],
                  "deliverables": [{ "path": ".git/config" }]
                }
              ]
            }
        """.trimIndent()

        vm.onInputChanged(badJson)
        vm.importPackage()

        assertNull(vm.uiState.value.importedOutcome)
        val error = vm.uiState.value.errorMessage!!
        assertTrue("Expected task 2 in error: $error", error.contains("Task 2"))
        assertTrue("Expected field in error: $error", error.contains("deliverables[0].path"))
        assertTrue("Import must save 0 drafts on validation failure", draftStore.list().isEmpty())
    }

    @Test
    fun `storage failure mid-batch rolls back already saved drafts so import is all or none`() = runBlocking {
        val backingStore = InMemoryTaskSetupDraftStore()
        val flakyStore = FailingOnSecondSaveDraftStore(backingStore)
        val vm = TaskPackageImportViewModel(
            draftStore = flakyStore,
            identity = FakeIdentityGenerator(),
            clipboard = BuildBranchClipboard { true },
            clipboardReader = BuildBranchClipboardReader { null },
        )

        vm.onInputChanged(twoTaskPackageJson())
        vm.importPackage()

        assertNull(vm.uiState.value.importedOutcome)
        assertTrue(vm.uiState.value.errorMessage?.contains("disk full") == true)
        assertTrue("Rollback must delete the first saved draft", backingStore.list().isEmpty())
    }

    @Test
    fun `import screen supports copying prompt, pasting package, rejecting invalid input, and routing outcomes`() {
        val draftStore = InMemoryTaskSetupDraftStore()
        var copiedText: String? = null
        var clipboardText: String? = singleTaskPackageJson(title = "Pasted Package Task")
        val vm = TaskPackageImportViewModel(
            draftStore = draftStore,
            identity = FakeIdentityGenerator(),
            clipboard = BuildBranchClipboard { text ->
                copiedText = text
                true
            },
            clipboardReader = BuildBranchClipboardReader { clipboardText },
        )

        val singleOutcomes = mutableListOf<String>()
        var multipleCount = 0
        composeRule.setContent {
            TaskPackageImportScreen(
                viewModel = vm,
                onClose = {},
                onImportedSingle = { singleOutcomes += it },
                onImportedMultiple = { multipleCount += 1 },
            )
        }

        // Submit starts disabled until input is non-blank.
        composeRule.onNodeWithTag("bbranch_import_submit").assertIsNotEnabled()

        // Copy package prompt copies bundled prompt resource.
        composeRule.onNodeWithTag("bbranch_import_copy_prompt").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(TaskPackagePrompt.load(), copiedText)
        composeRule.onNodeWithTag("bbranch_import_notice").assertIsDisplayed()

        // Invalid JSON shows error and creates zero drafts.
        composeRule.onNodeWithTag("bbranch_import_input").performScrollTo().performTextInput("{broken")
        composeRule.onNodeWithTag("bbranch_import_submit").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_import_error").assertIsDisplayed()
        assertEquals(0, runBlocking { draftStore.list().size })

        // Paste valid 1-task package and import -> triggers single-task route.
        composeRule.onNodeWithTag("bbranch_import_paste").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_import_submit").performClick()
        composeRule.waitForIdle()

        assertEquals(1, singleOutcomes.size)
        assertEquals(0, multipleCount)
        assertEquals(1, runBlocking { draftStore.list().size })

        // Paste valid 2-task package and import -> triggers multi-task route.
        clipboardText = twoTaskPackageJson()
        composeRule.onNodeWithTag("bbranch_import_paste").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_import_submit").performClick()
        composeRule.waitForIdle()

        assertEquals(1, multipleCount)
        assertEquals(3, runBlocking { draftStore.list().size })
        composeRule.onNodeWithTag("bbranch_import_input").assertTextContains("")
    }
}
