package com.inscopexlabs.gitana.gitbridge.ui.navigation

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Plan task F5: every operator screen the plan requires is reachable from the launch shell.
 * The shell is driven with fakes, so no graph, vault or network is involved.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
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

    private fun launch(sharedText: String? = null) {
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
                    // The real graph: with no stored task it reads no network and no vault.
                    buildBranchGraph = BuildBranchGraph(ApplicationProvider.getApplicationContext<Context>()),
                    sharedDeliveryText = sharedText,
                )
            }
        }
    }

    private fun string(id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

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

        // The form scrolls, so each field is scrolled into view before it is checked.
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

        composeRule.onNodeWithTag("bbranch_start_setup").performScrollTo().performClick()

        composeRule.onNodeWithTag("bbranch_setup_screen").assertIsDisplayed()
    }

    @Test
    fun `a text shared into the app opens the guided setup`() {
        launch(sharedText = "--- BEGIN GITANA DELIVERY v1 ---")

        composeRule.onNodeWithTag("bbranch_setup_screen").assertIsDisplayed()
    }
}
