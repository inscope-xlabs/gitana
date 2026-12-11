package com.inscopexlabs.gitana.gitbridge.ui.setup

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.selftest.DiagnosticStatus
import com.inscopexlabs.gitana.gitbridge.selftest.SelfTestCheck
import com.inscopexlabs.gitana.gitbridge.selftest.SelfTestReport
import com.inscopexlabs.gitana.gitbridge.ui.common.SensitiveClipboardCopier
import com.inscopexlabs.gitana.gitbridge.ui.theme.BridgeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class SetupScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeUiSetupPort : SetupPort {
        var patProvisioned = false
        var policy = PolicyConfig.default()
        var relay = RelayConfig()
        var relaySecretProvisioned = false

        override fun isGitHubPatProvisioned() = patProvisioned
        override fun storeGitHubPat(pat: CharArray) {
            patProvisioned = true
        }
        override fun revokeGitHubPat() {
            patProvisioned = false
        }
        override suspend fun loadPolicyConfig() = PolicyConfigLoadResult.Ok(policy)
        override suspend fun savePolicyConfig(config: PolicyConfig): PolicyConfigLoadResult {
            policy = config
            return PolicyConfigLoadResult.Ok(config)
        }
        override fun loadRelayConfig() = relay
        override fun saveRelayConfig(config: RelayConfig): RelayConfigValidation {
            val v = config.validate()
            if (v is RelayConfigValidation.Valid || v is RelayConfigValidation.Disabled) relay = config
            return v
        }
        override fun isRelaySecretProvisioned() = relaySecretProvisioned
        override fun provisionRelaySecret(secret: CharArray) { relaySecretProvisioned = true }
        override fun generateRelaySecret(): String {
            relaySecretProvisioned = true
            return "one-time-relay-secret"
        }
        override fun rotateRelaySecret() = generateRelaySecret()
        override fun revokeRelaySecret() { relaySecretProvisioned = false }
        override fun relayVerifier(): String? = null
        override suspend fun runSelfTest(probeRelayHealth: Boolean) = SelfTestReport(
            checks = listOf(SelfTestCheck("github_pat", "GitHub PAT", DiagnosticStatus.PASS, "Provisioned")),
            ranAtMillis = 5_000L,
        )
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `credentials, policy allow-list, and self-test tabs work end to end`() {
        val copied = mutableListOf<String>()
        val vm = SetupViewModel(FakeUiSetupPort(), Dispatchers.Main)
        composeRule.setContent {
            BridgeTheme {
                SetupScreen(
                    viewModel = vm,
                    clipboardCopier = SensitiveClipboardCopier { _, value ->
                        copied += value
                        true
                    },
                )
            }
        }

        // Credentials tab: save PAT & generate one-time relay secret
        composeRule.onNodeWithTag("pat_input").performScrollTo().performTextInput("github_pat_test")
        composeRule.onNodeWithTag("pat_save_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("pat_status_badge").performScrollTo().assertTextContains("Provisioned")

        composeRule.onNodeWithTag("relay_secret_generate_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("relay_generated_secret_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("relay_secret_copy_button").performScrollTo().performClick()
        assertTrue(copied.contains("one-time-relay-secret"))

        // Policy tab: add and remove repository allow-list entry
        composeRule.onNodeWithTag("setup_tab_policy").performClick()
        composeRule.onNodeWithTag("allowlist_repo_input").performScrollTo().performTextInput("Acme/Widgets")
        composeRule.onNodeWithTag("allowlist_add_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("allowlist_item_acme/widgets").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("allowlist_remove_acme/widgets").performScrollTo().performClick()
        composeRule.onNodeWithTag("allowlist_empty_state").performScrollTo().assertIsDisplayed()

        // Self-test tab: run diagnostics and render check card
        composeRule.onNodeWithTag("setup_tab_diagnostics").performClick()
        composeRule.onNodeWithTag("selftest_run_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("selftest_check_github_pat").performScrollTo().assertIsDisplayed()
    }
}
