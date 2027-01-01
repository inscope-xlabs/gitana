package com.inscopexlabs.gitana.gitbridge.ui.navigation

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
import com.inscopexlabs.gitana.bbranch.provision.DeliverableStatus
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.setup.FileTaskSetupDraftStore
import com.inscopexlabs.gitana.gitbridge.R
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalDecider
import com.inscopexlabs.gitana.gitbridge.approval.PendingApprovalSnapshot
import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.selftest.SelfTestReport
import com.inscopexlabs.gitana.gitbridge.service.ServiceHealth
import com.inscopexlabs.gitana.gitbridge.ui.audit.AuditHistoryPort
import com.inscopexlabs.gitana.gitbridge.ui.common.SensitiveClipboardCopier
import com.inscopexlabs.gitana.gitbridge.ui.session.BootstrapView
import com.inscopexlabs.gitana.gitbridge.ui.session.FlowResult
import com.inscopexlabs.gitana.gitbridge.ui.session.HandoverView
import com.inscopexlabs.gitana.gitbridge.ui.session.PlanView
import com.inscopexlabs.gitana.gitbridge.ui.session.SessionFlowPort
import com.inscopexlabs.gitana.gitbridge.ui.session.SessionStateView
import com.inscopexlabs.gitana.gitbridge.ui.session.TaskEntry
import com.inscopexlabs.gitana.gitbridge.ui.setup.SetupPort
import com.inscopexlabs.gitana.gitbridge.ui.status.ServiceControl
import com.inscopexlabs.gitana.gitbridge.ui.theme.BridgeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Plan task F5 & Stage 2 shared-text routing tests for the launch shell.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h915dp-xxhdpi")
@OptIn(ExperimentalCoroutinesApi::class)
class BridgeNavHostLaunchTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class NoApprovals : ApprovalDecider {
        override val pendingApprovals: StateFlow<List<PendingApprovalSnapshot>> = MutableStateFlow(emptyList())
        override fun approve(requestId: String) = false
        override fun decline(requestId: String) = false
    }

    private class EmptyAudit : AuditHistoryPort {
        override suspend fun listRecent(limit: Int): List<AuditEvent> = emptyList()
        override suspend fun clearAll(): Int = 0
        override fun failureCount(): Int = 0
    }

    private class IdleSetup : SetupPort {
        override fun isGitHubPatProvisioned() = false
        override fun storeGitHubPat(pat: CharArray) = Unit
        override fun revokeGitHubPat() = Unit
        override suspend fun loadPolicyConfig(): PolicyConfigLoadResult = PolicyConfigLoadResult.Ok(PolicyConfig.default())
        override suspend fun savePolicyConfig(config: PolicyConfig): PolicyConfigLoadResult = PolicyConfigLoadResult.Ok(config)
        override fun loadRelayConfig() = RelayConfig()
        override fun saveRelayConfig(config: RelayConfig): RelayConfigValidation = error("not used")
        override fun isRelaySecretProvisioned() = false
        override fun provisionRelaySecret(secret: CharArray) = Unit
        override fun generateRelaySecret() = "unused"
        override fun rotateRelaySecret() = "unused"
        override fun revokeRelaySecret() = Unit
        override fun relayVerifier(): String? = null
        override suspend fun runSelfTest(probeRelayHealth: Boolean): SelfTestReport = SelfTestReport(emptyList(), 0L)
    }

    private class IdleSession : SessionFlowPort {
        override suspend fun submitTask(entry: TaskEntry): FlowResult<String> = FlowResult.Failed("unused")
        override suspend fun draftPlan(taskId: String, overRelay: Boolean): FlowResult<PlanView> =
            FlowResult.Failed("unused")
        override suspend fun approvePlan(taskId: String, digest: String): FlowResult<PlanView> = FlowResult.Failed("unused")
        override suspend fun discardPlan(taskId: String): FlowResult<Unit> = FlowResult.Failed("unused")
        override suspend fun bootstrap(taskId: String): FlowResult<BootstrapView> = FlowResult.Failed("unused")
        override suspend fun startSession(taskId: String): FlowResult<HandoverView> = FlowResult.Failed("unused")
        override suspend fun openSession(): FlowResult<SessionStateView?> = FlowResult.Ok(null)
        override suspend fun sessionState(sessionId: String): FlowResult<SessionStateView> = FlowResult.Failed("unused")
        override suspend fun confirmPairing(sessionId: String): FlowResult<SessionStateView> = FlowResult.Failed("unused")
        override suspend fun pause(sessionId: String): FlowResult<SessionStateView> = FlowResult.Failed("unused")
        override suspend fun resume(sessionId: String): FlowResult<SessionStateView> = FlowResult.Failed("unused")
        override suspend fun revoke(sessionId: String): FlowResult<SessionStateView> = FlowResult.Failed("unused")
    }

    private class RecordingControl : ServiceControl {
        var starts = 0
        override fun start() { starts++ }
        override fun stop() = Unit
    }

    private val control = RecordingControl()
    private val graphs = mutableListOf<BuildBranchGraph>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(BuildBranchDatabase.NAME)
        File(context.filesDir, "bbranch").deleteRecursively()
        File(context.noBackupFilesDir, "bbranch").deleteRecursively()
    }

    @After
    fun tearDown() {
        graphs.forEach { runCatching { it.database.close() } }
        graphs.clear()
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(BuildBranchDatabase.NAME)
        Dispatchers.resetMain()
    }

    private fun launch(
        sharedText: String? = null,
        graph: BuildBranchGraph = BuildBranchGraph(
            context = ApplicationProvider.getApplicationContext<Context>(),
            dispatcher = UnconfinedTestDispatcher(),
        ).also { graphs += it },
    ) {
        composeRule.setContent {
            BridgeTheme {
                BridgeNavHost(
                    approvalDecider = NoApprovals(),
                    auditPort = EmptyAudit(),
                    setupPort = IdleSetup(),
                    sessionFlowPort = IdleSession(),
                    serviceHealth = MutableStateFlow(ServiceHealth()),
                    serviceControl = control,
                    clipboardCopier = SensitiveClipboardCopier { _, _ -> true },
                    buildBranchGraph = graph,
                    sharedDeliveryText = sharedText,
                )
            }
        }
    }

    private fun string(id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun seedTask(
        graph: BuildBranchGraph,
        taskId: String,
        title: String,
    ) {
        runBlocking {
            graph.provisionedTaskRepository.create(
                ProvisionedTaskRecord(
                    taskId = taskId,
                    provisioned = ProvisionedTask(
                        taskId = taskId,
                        executionId = "exec-$taskId",
                        repository = "acme/widgets",
                        branch = "bbranch/$taskId",
                        title = title,
                        baseCommitSha = "a".repeat(40),
                        templateRevision = "1",
                        contractDigest = "d".repeat(64),
                        writtenPaths = listOf(".bbranch/tasks/$taskId/TASK.md"),
                        deliverables = listOf(
                            DeliverableStatus("outputs/out.txt", required = true, mediaType = "text/plain", state = "pending"),
                        ),
                        prompt = "Prompt for $taskId",
                        state = ProvisioningState.PROVISIONED,
                    ),
                ),
            )
        }
    }

    @Test
    fun `the launch screen shows service status and can start the bridge`() {
        launch()

        composeRule.onNodeWithTag("status_service").assertIsDisplayed()
        composeRule.onNodeWithTag("status_start_button").performClick()
        assertEquals(1, control.starts)
    }

    @Test
    fun `the session tab shows task entry`() {
        launch()
        composeRule.onNodeWithTag("nav_session_tab").performClick()

        composeRule.onNodeWithTag("task_id_field").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("task_repository_field").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("task_submit_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `the approvals tab is reachable`() {
        launch()
        composeRule.onNodeWithTag("nav_approvals_tab").performClick()

        composeRule.onNodeWithTag("approvals_empty_state").assertIsDisplayed()
    }

    @Test
    fun `the audit tab is reachable and offers clear`() {
        launch()
        composeRule.onNodeWithTag("nav_audit_tab").performClick()

        composeRule.onNodeWithTag("audit_clear_button").assertIsDisplayed()
    }

    @Test
    fun `the build branch tab is reachable`() {
        launch()
        composeRule.onNodeWithTag("nav_bbranch_tab").performClick()

        composeRule.onNodeWithTag("bbranch_screen").assertIsDisplayed()
    }

    @Test
    fun `the setup tab is reachable`() {
        launch()
        composeRule.onNodeWithTag("nav_setup_tab").performClick()

        composeRule.onNodeWithText(string(R.string.setup_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("setup_tab_channels").performClick()
        composeRule.onNodeWithTag("channel_record_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `set up a task on the build branch screen opens the guided setup`() {
        launch()
        composeRule.onNodeWithTag("nav_bbranch_tab").performClick()

        composeRule.onNodeWithTag("bbranch_start_setup").performClick()

        composeRule.onNodeWithTag("bbranch_setup_screen").assertIsDisplayed()
    }

    @Test
    fun `sharing text with no open task and no provisioned tasks opens picker dialog`() {
        launch(sharedText = "--- BEGIN GITANA DELIVERY v1 ---")

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_shared_picker_dialog")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("bbranch_shared_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_shared_picker_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_screen").assertDoesNotExist()
    }

    @Test
    fun `shared text uses task picker when closed and routes directly while task screen is open`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = BuildBranchGraph(
            context = context,
            dispatcher = UnconfinedTestDispatcher(),
        ).also { graphs += it }
        seedTask(graph, "task-one", "First task")
        seedTask(graph, "task-two", "Second task")

        var incomingShare by mutableStateOf<String?>("payload-for-one")
        composeRule.setContent {
            BridgeTheme {
                BridgeNavHost(
                    approvalDecider = NoApprovals(),
                    auditPort = EmptyAudit(),
                    setupPort = IdleSetup(),
                    sessionFlowPort = IdleSession(),
                    serviceHealth = MutableStateFlow(ServiceHealth()),
                    serviceControl = control,
                    clipboardCopier = SensitiveClipboardCopier { _, _ -> true },
                    buildBranchGraph = graph,
                    sharedDeliveryText = incomingShare,
                    onSharedDeliveryTextConsumed = { incomingShare = null },
                )
            }
        }

        // With no open task, picker lists provisioned tasks instead of applying silently.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_shared_picker_task_task-one")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("bbranch_shared_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_shared_picker_task_task-one").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Opens TaskScreen for task-one with shared text routed to Delivery intake.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_delivery_text_field")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("bbranch_task_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_task_title").assertTextContains("First task")
        composeRule.onNodeWithTag("bbranch_delivery_text_field").assertTextContains("payload-for-one", substring = true)

        // While task-one is open, another incoming share routes straight to task-one with no picker.
        incomingShare = "payload-while-open"
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_shared_picker_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_delivery_text_field").assertTextContains("payload-while-open", substring = true)

        // Close task-one, then share again: picker must reappear rather than applying to last task.
        composeRule.onNodeWithTag("bbranch_task_close").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_screen").assertIsDisplayed()

        incomingShare = "payload-for-two"
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_shared_picker_task_task-two")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("bbranch_shared_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_shared_picker_task_task-two").performClick()
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_delivery_text_field")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("bbranch_task_title").assertTextContains("Second task")
        composeRule.onNodeWithTag("bbranch_delivery_text_field").assertTextContains("payload-for-two", substring = true)
    }

    @Test
    fun `home routes provisioned task to task screen, wizard close keeps draft, and discard removes only draft`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = BuildBranchGraph(
            context = context,
            dispatcher = UnconfinedTestDispatcher(),
        ).also { graphs += it }
        seedTask(graph, "task-prov", "Provisioned Home Task")
        launch(graph = graph)

        composeRule.onNodeWithTag("nav_bbranch_tab").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_home_item_task-prov")
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Open wizard via pinned Create task button, enter data on step 1 -> step 2, and Close.
        composeRule.onNodeWithTag("bbranch_start_setup").performClick()
        composeRule.onNodeWithTag("bbranch_setup_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_repository_field").performScrollTo().performTextInput("acme/widgets")
        composeRule.onNodeWithTag("bbranch_setup_token_field").performScrollTo().performTextInput("ghp_secret")
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_title_field").performScrollTo().performTextInput("Draft From Wizard")
        composeRule.onNodeWithTag("bbranch_setup_close").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Home list keeps the draft alongside the provisioned task.
        composeRule.onNodeWithTag("bbranch_screen").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Draft From Wizard")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("bbranch_home_item_task-prov").assertIsDisplayed()

        // Tapping the provisioned task opens TaskScreen; closing returns home.
        composeRule.onNodeWithTag("bbranch_home_item_task-prov").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_task_screen")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("bbranch_task_title").assertTextContains("Provisioned Home Task")
        composeRule.onNodeWithTag("bbranch_task_close").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Tapping the draft reopens the wizard on step 2, then Discard inside wizard removes only that draft.
        composeRule.onNodeWithText("Draft From Wizard").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_title_field").assertTextContains("Draft From Wizard")
        composeRule.onNodeWithTag("bbranch_setup_discard").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_discard_draft_confirm").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_screen").assertIsDisplayed()
        // The home list is re-read from storage asynchronously after the discard.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Draft From Wizard")
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("bbranch_home_item_task-prov").assertIsDisplayed()
    }

    @Test
    fun `edit task opens wizard in edit mode, close leaves task untouched, and refusal copy as new opens editable draft`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = BuildBranchGraph(
            context = context,
            dispatcher = UnconfinedTestDispatcher(),
        ).also { graphs += it }
        runBlocking {
            graph.provisionedTaskRepository.create(
                ProvisionedTaskRecord(
                    taskId = "task-edit",
                    provisioned = ProvisionedTask(
                        taskId = "task-edit",
                        executionId = "exec-edit",
                        repository = "acme/widgets",
                        branch = "bbranch/task-edit",
                        title = "Editable Provisioned Task",
                        baseCommitSha = "a".repeat(40),
                        templateRevision = "1",
                        contractDigest = "d".repeat(64),
                        writtenPaths = listOf(".bbranch/tasks/task-edit/TASK.md"),
                        deliverables = listOf(
                            DeliverableStatus("outputs/out.txt", required = true, mediaType = "text/plain", state = "pending"),
                        ),
                        prompt = "Prompt for task-edit",
                        state = ProvisioningState.PROVISIONED,
                        branchHeadSha = "a".repeat(40),
                    ),
                    frozenContractJson = """
                        {
                          "contract":{"name":"build-task","version":"1.3","created_by":"github:1:op","created_at":"2026-12-17T00:00:00Z","profile":"single_branch"},
                          "task":{"task_id":"task-edit","execution_id":"exec-edit","attempt":1,"title":"Editable Provisioned Task","objective":"Write output.","success_criteria":["Output file exists."]},
                          "repository":{"provider":"github","repository":"acme/widgets","branch":"bbranch/task-edit","base_sha":"${"a".repeat(40)}","template_revision":"1"},
                          "policy":{"approved_write_paths":["outputs/out.txt"],"denied_paths":[".git/",".github/workflows/",".bbranch/"],"protected_actions":["merge","force_push","delete_branch"]},
                          "execution":{"max_duration_seconds":7200,"max_attempts":1},
                          "delivery":{"mode":"artifacts","transport":{"preferred":"structured_text_v1","allowed":["structured_text_v1"],"fallback_order":["structured_text_v1"]},"required_artifacts":[{"path":"outputs/out.txt","required":true,"media_type":"text/plain","encoding":"utf-8","validation":["utf8-valid"],"max_bytes":65536}],"limits":{"max_total_bytes":1048576,"max_patch_bytes":524288,"max_patch_files":20},"archive_before_cleanup":true}
                        }
                    """.trimIndent(),
                ),
            )
        }
        launch(graph = graph)

        composeRule.onNodeWithTag("nav_bbranch_tab").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_home_item_task-edit")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("bbranch_home_item_task-edit").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_task_screen")
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Open Edit task from TaskScreen, once the task has loaded.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_task_edit")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("bbranch_task_edit").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_setup_screen")
                .fetchSemanticsNodes().isNotEmpty()
        }
        // Wait for edit-mode title; setup composition may land before isEditingProvisioned is applied.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Edit task")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Edit task").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_repository_history").assertDoesNotExist()
        composeRule.onNodeWithTag("bbranch_setup_discard").assertDoesNotExist()

        // Close returns to TaskScreen without creating a draft or mutating the task
        val draftStore = FileTaskSetupDraftStore(File(context.filesDir, "bbranch"), UnconfinedTestDispatcher())
        composeRule.onNodeWithTag("bbranch_setup_close").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_task_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_task_title").assertTextContains("Editable Provisioned Task")
        assertEquals(0, runBlocking { draftStore.list().size })

        // Reopen Edit task, walk to Step 5 ("Update task"), hit refusal (no network/token), and Copy as new task
        composeRule.onNodeWithTag("bbranch_task_edit").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_token_field").performScrollTo().performTextInput("ghp_secret")
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_setup_next").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bbranch_setup_update_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_setup_copy_as_new")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("bbranch_setup_copy_as_new").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Copy as new task lands on an editable local draft on Step 1
        composeRule.onNodeWithText("Set up a task").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_setup_repository_field").performScrollTo().assertIsDisplayed()
        assertEquals(1, runBlocking { draftStore.list().size })
    }

    @Test
    fun `import single task opens setup wizard as draft with zero provisioned tasks`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = BuildBranchGraph(
            context = context,
            dispatcher = UnconfinedTestDispatcher(),
        ).also { graphs += it }
        launch(graph = graph)

        composeRule.onNodeWithTag("nav_bbranch_tab").performClick()
        composeRule.onNodeWithTag("bbranch_import_package").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("bbranch_import_screen").assertIsDisplayed()

        val singlePackage = """
            {
              "package": "bbranch-task-package",
              "version": 1,
              "tasks": [
                {
                  "repository": "acme/widgets",
                  "title": "Single Imported Draft",
                  "objective": "Summarize status.",
                  "success_criteria": ["Status summary written"],
                  "deliverables": [{ "path": "docs/summary.md", "required": true }],
                  "agent_capability": "patch"
                }
              ]
            }
        """.trimIndent()
        composeRule.onNodeWithTag("bbranch_import_input").performScrollTo().performTextInput(singlePackage)
        composeRule.onNodeWithTag("bbranch_import_submit").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_setup_screen")
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("bbranch_setup_repository_field")
            .performScrollTo()
            .assertTextContains("acme/widgets")

        val draftStore = FileTaskSetupDraftStore(File(context.filesDir, "bbranch"), UnconfinedTestDispatcher())
        assertEquals(1, runBlocking { draftStore.list().size })
        assertEquals(0, runBlocking { graph.provisionedTaskRepository.listAll().size })
    }

    @Test
    fun `import bad package saves nothing and multi-task import returns to home list`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = BuildBranchGraph(
            context = context,
            dispatcher = UnconfinedTestDispatcher(),
        ).also { graphs += it }
        launch(graph = graph)

        composeRule.onNodeWithTag("nav_bbranch_tab").performClick()
        composeRule.onNodeWithTag("bbranch_import_package").performClick()
        composeRule.onNodeWithTag("bbranch_import_screen").assertIsDisplayed()

        // Bad package shows error and saves zero drafts.
        composeRule.onNodeWithTag("bbranch_import_input").performScrollTo().performTextInput("{not-valid")
        composeRule.onNodeWithTag("bbranch_import_submit").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bbranch_import_error").assertIsDisplayed()
        composeRule.onNodeWithTag("bbranch_import_screen").assertIsDisplayed()
        val draftStore = FileTaskSetupDraftStore(File(context.filesDir, "bbranch"), UnconfinedTestDispatcher())
        assertEquals(0, runBlocking { draftStore.list().size })

        // Clear and import a 2-task package -> returns to home list showing both drafts.
        composeRule.onNodeWithTag("bbranch_import_clear").performScrollTo().performClick()
        composeRule.waitForIdle()
        val multiPackage = """
            {
              "package": "bbranch-task-package",
              "version": 1,
              "tasks": [
                {
                  "repository": "acme/one",
                  "title": "Batch Task One",
                  "objective": "First task objective.",
                  "success_criteria": ["First criterion"],
                  "deliverables": [{ "path": "docs/one.md" }]
                },
                {
                  "repository": "acme/two",
                  "title": "Batch Task Two",
                  "objective": "Second task objective.",
                  "success_criteria": ["Second criterion"],
                  "deliverables": [{ "path": "docs/two.md" }]
                }
              ]
            }
        """.trimIndent()
        composeRule.onNodeWithTag("bbranch_import_input").performScrollTo().performTextInput(multiPackage)
        composeRule.onNodeWithTag("bbranch_import_submit").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("bbranch_screen")
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Batch Task One").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText("Batch Task Two").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Batch Task One").assertIsDisplayed()
        composeRule.onNodeWithText("Batch Task Two").assertIsDisplayed()
        assertEquals(2, runBlocking { draftStore.list().size })
        assertEquals(0, runBlocking { graph.provisionedTaskRepository.listAll().size })
    }
}
