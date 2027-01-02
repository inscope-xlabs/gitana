package com.inscopexlabs.gitana.bbranch.setup

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskTemplateBuilderTest {

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @get:Rule
    val composeRule = createComposeRule()

    private val task = """{"repository":"acme/widgets","title":"T","objective":"O",
        "success_criteria":["done"],"deliverables":[{"path":"docs/a.md"}],
        "inputs":[{"path":"outline.md","content":"context"}]}"""

    private fun packageOf(vararg tasks: String): String =
        """{"package":"bbranch-task-package","version":1,"tasks":[${tasks.joinToString(",")}]}"""

    @Test
    fun `the template prompt carries the pasted items once`() {
        val prompt = ChatTaskPrompts.template(" My title ", "Keep {{DESCRIPTION}} as text", "Why")

        assertTrue(prompt.contains("title: My title\n"))
        assertTrue(prompt.contains("objective: Keep {{DESCRIPTION}} as text\n"))
        assertTrue(prompt.contains("description: Why\n"))
    }

    @Test
    fun `the builder goes from the first prompt to one saved draft`() {
        val drafts = InMemoryTaskSetupDraftStore()
        var copied = ""
        var clipboard = packageOf(task, task)
        val vm = TaskPackageImportViewModel(
            draftStore = drafts,
            identity = DefaultTaskIdentityGenerator(),
            clipboard = BuildBranchClipboard { text ->
                copied = text
                true
            },
            clipboardReader = BuildBranchClipboardReader { clipboard },
        )
        val opened = mutableListOf<String>()
        composeRule.setContent {
            TaskPackageImportScreen(
                viewModel = vm,
                onClose = {},
                onImportedSingle = { opened += it },
                onImportedMultiple = {},
            )
        }

        composeRule.onNodeWithTag("bbranch_import_open_builder").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_builder_copy_brief").performScrollTo().performClick()
        assertEquals(ChatTaskPrompts.brief(), copied)

        composeRule.onNodeWithTag("bbranch_builder_copy_template").performScrollTo().assertIsNotEnabled()
        listOf("title" to "A", "objective" to "B", "description" to "C").forEach { (tag, text) ->
            composeRule.onNodeWithTag("bbranch_builder_field_$tag").performScrollTo().performTextInput(text)
        }
        composeRule.onNodeWithTag("bbranch_builder_copy_template").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("bbranch_builder_copy_template").performClick()
        assertEquals(ChatTaskPrompts.template("A", "B", "C"), copied)

        // Two tasks are refused.
        composeRule.onNodeWithTag("bbranch_builder_paste_package").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_builder_create").performClick()
        composeRule.onNodeWithTag("bbranch_builder_message").assertIsDisplayed()
        assertEquals(0, runBlocking { drafts.list().size })

        clipboard = packageOf(task)
        composeRule.onNodeWithTag("bbranch_builder_paste_package").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_builder_create").performClick()
        composeRule.waitForIdle()

        assertEquals(1, opened.size)
        assertEquals(1, runBlocking { drafts.list().size })
    }

    @Test
    fun `close returns from the builder to the import screen`() {
        val vm = TaskPackageImportViewModel(
            draftStore = InMemoryTaskSetupDraftStore(),
            identity = DefaultTaskIdentityGenerator(),
            clipboard = BuildBranchClipboard { true },
            clipboardReader = BuildBranchClipboardReader { null },
        )
        composeRule.setContent {
            TaskPackageImportScreen(viewModel = vm, onClose = {}, onImportedSingle = {}, onImportedMultiple = {})
        }

        composeRule.onNodeWithTag("bbranch_import_open_builder").performScrollTo().performClick()
        composeRule.onNodeWithTag("bbranch_builder_close").performClick()

        composeRule.onNodeWithTag("bbranch_import_screen").assertIsDisplayed()
    }
}
