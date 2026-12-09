package com.inscopexlabs.gitana.gitbridge.ui.session

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.ui.common.SensitiveClipboardCopier
import com.inscopexlabs.gitana.gitbridge.ui.theme.BridgeTheme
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
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class SessionFlowScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeUiPort : SessionFlowPort {
        var sessionState = SessionStateView("sess-ui-1", "AWAITING_PIN", 90_000L, "654321", false, "t-1", "acme/widgets")
        var bootstrapResult: FlowResult<BootstrapView> = FlowResult.Ok(BootstrapView("agent/t-1", "abcdef1234567890"))
        var lastSubmitted: TaskEntry? = null
        var confirmedWith: String? = null
        var polls = 0

        override suspend fun submitTask(entry: TaskEntry): FlowResult<String> {
            lastSubmitted = entry
            return FlowResult.Ok(entry.taskId)
        }

        override suspend fun draftPlan(taskId: String, overRelay: Boolean): FlowResult<PlanView> =
            FlowResult.Ok(
                PlanView(
                    taskId = taskId,
                    repository = "acme/widgets",
                    baseBranch = lastSubmitted?.baseBranch?.ifBlank { "main" } ?: "main",
                    taskBranch = "agent/$taskId",
                    taskDirectory = "tasks/$taskId",
                    operations = listOf("read_file", "write_file"),
                    readablePaths = listOf("tasks/$taskId"),
                    lifetimeSeconds = 3600L,
                    digest = "sha256-deadbeefcafe",
                    overRelay = overRelay,
                    taskRevision = 2,
                    steps = listOf("read_file", "write_file"),
                    maxMutations = 20,
                    maxCommands = 512,
                    maxDraftBytes = 64 * 1024,
                ),
            )

        override suspend fun approvePlan(taskId: String, digest: String) = draftPlan(taskId, false)
        override suspend fun discardPlan(taskId: String) = FlowResult.Ok(Unit)
        override suspend fun bootstrap(taskId: String) = bootstrapResult
        override suspend fun startSession(taskId: String) = FlowResult.Ok(HandoverView("sess-ui-1", "handover-secret", 90_000L))
        override suspend fun openSession(): FlowResult<SessionStateView?> = FlowResult.Ok(null)
        override suspend fun sessionState(sessionId: String): FlowResult<SessionStateView> {
            polls++
            return FlowResult.Ok(sessionState)
        }

        override suspend fun confirmPairing(sessionId: String) = confirmPairing(sessionId, null)
        override suspend fun confirmPairing(sessionId: String, candidateCode: String?): FlowResult<SessionStateView> {
            confirmedWith = candidateCode
            sessionState = sessionState.copy(state = "ACTIVE", pairingChallenge = null)
            return FlowResult.Ok(sessionState)
        }

        override suspend fun pause(sessionId: String) = FlowResult.Ok(sessionState.copy(state = "SUSPENDED"))
        override suspend fun resume(sessionId: String) = FlowResult.Ok(sessionState.copy(state = "ACTIVE"))
        override suspend fun revoke(sessionId: String) = FlowResult.Ok(sessionState.copy(state = "REVOKED", terminal = true))
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun enterMinimalTask() {
        composeRule.onNodeWithTag("task_id_field").performScrollTo().performTextInput("task-ui-1")
        composeRule.onNodeWithTag("task_repository_field").performScrollTo().performTextInput("acme/widgets")
        composeRule.onNodeWithTag("task_title_field").performScrollTo().performTextInput("Add doc")
        composeRule.onNodeWithTag("task_objective_field").performScrollTo().performTextInput("Write docs/hello.md")
    }

    @Test
    fun `plan review displays all IR-006 digested fields and P2 collision returns draft for editing`() {
        val port = FakeUiPort().apply {
            bootstrapResult = FlowResult.Failed("Bootstrap stopped: TASK_DIRECTORY_EXISTS", isCollision = true)
        }
        val vm = SessionFlowViewModel(port, Dispatchers.Main)
        composeRule.setContent {
            BridgeTheme {
                SessionFlowScreen(
                    viewModel = vm,
                    clipboardCopier = SensitiveClipboardCopier { _, _ -> true },
                    pollIntervalMillis = 0L,
                )
            }
        }

        enterMinimalTask()
        composeRule.onNodeWithTag("task_advanced_toggle").performScrollTo().performClick()
        composeRule.onNodeWithTag("task_base_branch_field").performScrollTo().performTextInput("develop")
        composeRule.onNodeWithTag("task_submit_button").performScrollTo().performClick()

        // IR-006 digested fields rendered on plan review
        composeRule.onNodeWithTag("plan_revision").performScrollTo().assertTextContains("rev 2", substring = true)
        composeRule.onNodeWithTag("plan_steps").performScrollTo().assertTextContains("read_file -> write_file", substring = true)
        composeRule.onNodeWithTag("plan_limits").performScrollTo().assertTextContains("max 20 writes", substring = true)
        composeRule.onNodeWithTag("plan_digest").performScrollTo().assertTextContains("sha256-deadbeefcafe", substring = true)
        assertEquals("develop", port.lastSubmitted?.baseBranch)

        // P2 collision triggers Edit task (new id) recovery preserving existing form fields
        composeRule.onNodeWithTag("plan_approve_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("plan_edit_collision_button").performScrollTo().performClick()

        composeRule.onNodeWithTag("session_collision_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("task_repository_field").performScrollTo().assertTextContains("acme/widgets")
        composeRule.onNodeWithTag("task_title_field").performScrollTo().assertTextContains("Add doc")
    }

    @Test
    fun `session panel forwards pairing verification input and lifecycle polling updates state`() {
        val port = FakeUiPort()
        val vm = SessionFlowViewModel(port, Dispatchers.Main)
        composeRule.setContent {
            BridgeTheme {
                SessionFlowScreen(
                    viewModel = vm,
                    clipboardCopier = SensitiveClipboardCopier { _, _ -> true },
                    pollIntervalMillis = 100L,
                )
            }
        }

        enterMinimalTask()
        composeRule.onNodeWithTag("task_submit_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("plan_approve_button").performScrollTo().performClick()

        // Verify optional verification code input is passed through
        composeRule.onNodeWithTag("pairing_code_input").performScrollTo().performTextInput("654321")
        composeRule.onNodeWithTag("pairing_confirm_button").performScrollTo().performClick()
        assertEquals("654321", port.confirmedWith)
        composeRule.onNodeWithTag("session_state").performScrollTo().assertTextContains("ACTIVE", substring = true)

        // Advance compose clock so automatic polling refreshes external state change
        val pollsBefore = port.polls
        port.sessionState = port.sessionState.copy(state = "REVOKED", terminal = true)
        composeRule.mainClock.advanceTimeBy(250L)
        composeRule.waitForIdle()

        assertTrue("Expected background poll to invoke sessionState()", port.polls > pollsBefore)
        composeRule.onNodeWithTag("session_state").performScrollTo().assertTextContains("REVOKED", substring = true)
        composeRule.onNodeWithTag("session_new_button").performScrollTo().assertIsDisplayed()
    }
}
