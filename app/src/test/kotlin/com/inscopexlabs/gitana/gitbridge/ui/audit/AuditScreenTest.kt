package com.inscopexlabs.gitana.gitbridge.ui.audit

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.ui.theme.BridgeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class AuditScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeUiAuditPort : AuditHistoryPort {
        val items = mutableListOf(
            AuditEvent(
                timestampMillis = 1_700_000_000_000L,
                requestId = "req-100",
                principalId = "relay:peer",
                transport = TransportKind.RELAY,
                repo = "acme/widgets",
                operation = "read_file",
                branch = "agent/t1",
                path = "tasks/t1/TASK.md",
                decision = "PERMIT",
                outcome = "SUCCEEDED",
                pullRequestNumber = 42,
            ),
        )
        var failures = 3

        override suspend fun listRecent(limit: Int): List<AuditEvent> = items.toList()
        override suspend fun clearAll(): Int {
            val count = items.size
            items.clear()
            return count
        }

        override fun failureCount(): Int = failures
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `renders retention banner, failure count warning, event cards, and clear confirmation dialog`() {
        val port = FakeUiAuditPort()
        val vm = AuditViewModel(port, Dispatchers.Main)
        composeRule.setContent {
            BridgeTheme {
                AuditScreen(viewModel = vm)
            }
        }

        composeRule.onNodeWithTag("audit_retention_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("audit_failure_banner")
            .assertIsDisplayed()
            .assertTextContains("3", substring = true)
        composeRule.onNodeWithTag("audit_event_req-100").assertIsDisplayed()

        // Cancel leaves event intact
        composeRule.onNodeWithTag("audit_clear_button").performClick()
        composeRule.onNodeWithTag("audit_cancel_clear_button").performClick()
        composeRule.onNodeWithTag("audit_event_req-100").assertIsDisplayed()

        // Confirm clears all and shows empty state + status banner
        composeRule.onNodeWithTag("audit_clear_button").performClick()
        composeRule.onNodeWithTag("audit_confirm_clear_button").performClick()
        composeRule.onNodeWithTag("audit_empty_state").assertIsDisplayed()
        composeRule.onNodeWithTag("audit_status_banner")
            .assertIsDisplayed()
            .assertTextContains("Cleared 1", substring = true)
    }
}
