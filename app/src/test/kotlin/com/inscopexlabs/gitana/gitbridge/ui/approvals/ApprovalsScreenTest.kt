package com.inscopexlabs.gitana.gitbridge.ui.approvals

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalChangePreview
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalDecider
import com.inscopexlabs.gitana.gitbridge.approval.ApprovalSummary
import com.inscopexlabs.gitana.gitbridge.approval.BranchFileBaseline
import com.inscopexlabs.gitana.gitbridge.approval.NotificationDeliveryState
import com.inscopexlabs.gitana.gitbridge.approval.PendingApprovalSnapshot
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.ui.theme.BridgeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Standard 2 – Stage 5: The operator-facing approvals flow is covered by a
 *                       Compose UI test. The screen is driven with a fake
 *                       decider, so the test needs no coordinator, no
 *                       notification channel and no device.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ApprovalsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** A decider the test moves by hand. */
    private class FakeDecider : ApprovalDecider {

        private val state = MutableStateFlow<List<PendingApprovalSnapshot>>(emptyList())
        override val pendingApprovals: StateFlow<List<PendingApprovalSnapshot>> = state

        val decisions = mutableListOf<String>()

        fun publish(requestId: String, preview: ApprovalChangePreview? = null) {
            state.value = state.value + PendingApprovalSnapshot(
                summary = ApprovalSummary(
                    requestId = requestId,
                    approvalToken = "token-$requestId",
                    operation = ToolOperation.WRITE_FILE,
                    repo = "acme/widgets",
                    targetBranch = "feature/test",
                    targetPath = "docs/hello.md",
                    reason = "Confirmation required",
                    principalId = "local-agent",
                    transport = TransportKind.LOCALHOST,
                    acceptedAtMillis = 1_000L,
                    deadlineMillis = 60_000L,
                    expiresAtMillis = 120_000L,
                ),
                notificationState = NotificationDeliveryState.POSTED,
                changePreview = preview,
            )
        }

        override fun approve(requestId: String): Boolean {
            decisions += "approve:$requestId"
            return true
        }

        override fun decline(requestId: String): Boolean {
            decisions += "decline:$requestId"
            return true
        }
    }

    @Test
    fun `the empty state is shown when nothing is pending`() {
        val decider = FakeDecider()
        composeRule.setContent {
            BridgeTheme {
                ApprovalsScreen(viewModel = ApprovalsViewModel(decider))
            }
        }

        composeRule.onNodeWithTag("approvals_empty_state").assertIsDisplayed()
    }

    @Test
    fun `a pending request is listed and can be approved`() {
        val decider = FakeDecider()
        decider.publish("req-ui-1")
        composeRule.setContent {
            BridgeTheme {
                ApprovalsScreen(viewModel = ApprovalsViewModel(decider))
            }
        }

        composeRule.onNodeWithTag("approval_card_req-ui-1").assertIsDisplayed()
        composeRule.onNodeWithTag("approvals_approve_req-ui-1").performScrollTo().performClick()

        assertEquals(listOf("approve:req-ui-1"), decider.decisions)
    }

    private fun writePreview(content: String) = ApprovalChangePreview.from(
        RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "req-ui-preview",
            issuedAtMillis = 1_000L,
            expiresAtMillis = 120_000L,
            principal = Principal("local-agent", TransportKind.LOCALHOST),
            operation = ToolOperation.WRITE_FILE,
            arguments = WriteFileArgs("acme/widgets", "docs/hello.md", content, "feature/test", "message"),
        ),
    )

    private fun show(preview: ApprovalChangePreview) {
        val decider = FakeDecider()
        decider.publish("req-ui-3", preview)
        composeRule.setContent {
            BridgeTheme {
                ApprovalsScreen(viewModel = ApprovalsViewModel(decider))
            }
        }
    }

    @Test
    fun `the content to be written is shown before the operator decides`() {
        show(writePreview("hello from the agent"))

        composeRule.onNodeWithText("hello from the agent").assertExists()
        composeRule.onNodeWithTag("approval_expand_req-ui-3").assertDoesNotExist()
    }

    @Test
    fun `content over the inline limit is shown only after the operator expands it`() {
        show(writePreview("first line of a long file\n" + "x".repeat(ApprovalChangePreview.MAX_INLINE_BYTES)))

        composeRule.onNodeWithText("first line of a long file").assertDoesNotExist()
        composeRule.onNodeWithTag("approval_expand_req-ui-3").performScrollTo().performClick()

        composeRule.onNodeWithText("first line of a long file").assertExists()
    }

    @Test
    fun `characters that reorder text are shown as escapes`() {
        val preview = writePreview("safe\u202Etxt.exe")

        val full = requireNotNull(preview.fullUntrustedContent)
        assertFalse(full.contains('\u202E'))
        assertTrue(full.contains("safe\\u202etxt.exe"))
    }

    @Test
    fun `a pending request can be declined`() {
        val decider = FakeDecider()
        composeRule.setContent {
            BridgeTheme {
                ApprovalsScreen(viewModel = ApprovalsViewModel(decider))
            }
        }
        decider.publish("req-ui-2")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("approvals_decline_req-ui-2").performScrollTo().performClick()

        assertEquals(listOf("decline:req-ui-2"), decider.decisions)
    }

    @Test
    fun `unified line difference against branch baseline is displayed in preview`() {
        val preview = ApprovalChangePreview.from(
            RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-ui-diff",
                issuedAtMillis = 1_000L,
                expiresAtMillis = 120_000L,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.WRITE_FILE,
                arguments = WriteFileArgs("acme/widgets", "docs/hello.md", "alpha\nbeta-new\ngamma", "feature/test", "message"),
            ),
            baseline = BranchFileBaseline.Found("alpha\nbeta-old\ngamma", "sha-old"),
        )
        show(preview)

        composeRule.onNodeWithText("+1 / -1 lines, ", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("approval_content_req-ui-3").performScrollTo()
        composeRule.onNodeWithText("- beta-old", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("+ beta-new", substring = true).performScrollTo().assertIsDisplayed()
    }
}
