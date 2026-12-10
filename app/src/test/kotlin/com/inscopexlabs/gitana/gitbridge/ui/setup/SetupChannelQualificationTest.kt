package com.inscopexlabs.gitana.gitbridge.ui.setup

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelQualificationRecord
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelQualificationService
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelTier
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeObservation
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeResult
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.selftest.SelfTestReport
import com.inscopexlabs.gitana.gitbridge.ui.common.SensitiveClipboardCopier
import com.inscopexlabs.gitana.gitbridge.ui.theme.BridgeTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * E9 / IR-009: Setup Channels tab and SetupViewModel channel-qualification behavior.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class SetupChannelQualificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class InMemorySetupPort : SetupPort {
        val service = ChannelQualificationService()

        override fun isGitHubPatProvisioned(): Boolean = false
        override fun storeGitHubPat(pat: CharArray) = Unit
        override fun revokeGitHubPat() = Unit
        override suspend fun loadPolicyConfig(): PolicyConfigLoadResult = PolicyConfigLoadResult.Ok(PolicyConfig.default())
        override suspend fun savePolicyConfig(config: PolicyConfig): PolicyConfigLoadResult = PolicyConfigLoadResult.Ok(config)
        override fun loadRelayConfig(): RelayConfig = RelayConfig()
        override fun saveRelayConfig(config: RelayConfig): RelayConfigValidation = RelayConfigValidation.Disabled
        override fun isRelaySecretProvisioned(): Boolean = false
        override fun provisionRelaySecret(secret: CharArray) = Unit
        override fun generateRelaySecret(): String = "unused"
        override fun rotateRelaySecret(): String = "unused"
        override fun revokeRelaySecret() = Unit
        override fun relayVerifier(): String? = null
        override suspend fun runSelfTest(probeRelayHealth: Boolean): SelfTestReport = SelfTestReport(emptyList(), 0L)

        override fun listChannelQualifications(): List<ChannelQualificationRecord> = service.listRecords()
        override fun recordChannelQualification(
            applicationId: String,
            plan: String,
            mode: String,
            observations: List<ProbeObservation>,
        ): ChannelQualificationRecord = service.record(applicationId, plan, mode, observations)
    }

    @Test
    fun `default UI probe state fails closed as INCONCLUSIVE Tier NONE`() {
        val port = InMemorySetupPort()
        val vm = SetupViewModel(port, ioDispatcher = Dispatchers.Main.immediate)

        composeRule.setContent {
            BridgeTheme {
                SetupScreen(
                    viewModel = vm,
                    clipboardCopier = SensitiveClipboardCopier { _, _ -> true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("setup_tab_channels").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("channel_empty_state").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("channel_app_id_field").performScrollTo().performTextInput("ClaudeChat")
        composeRule.onNodeWithTag("channel_record_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        val recorded = port.service.qualification("ClaudeChat", "Default", "Standard")!!
        assertEquals(28, recorded.observations.size)
        assertTrue(recorded.observations.all { it.result == ProbeResult.INCONCLUSIVE })
        assertEquals(ChannelTier.NONE, recorded.applicationTier)
        assertFalse(recorded.implementationQualified)
        assertFalse(recorded.agentContentEnabled)

        composeRule.onNodeWithTag("channel_record_ClaudeChat").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Tier NONE · READ-ONLY").assertIsDisplayed()
    }

    @Test
    fun `SetupViewModel rejects blank application id and redacts sensitive notes`() {
        val port = InMemorySetupPort()
        val vm = SetupViewModel(port, ioDispatcher = Dispatchers.Main.immediate)

        vm.recordChannelQualification("   ", "Free", "Default", emptyList())
        composeRule.waitForIdle()
        assertEquals("Chat application id must not be blank.", vm.uiState.value.errorMessage)

        val allPass = (E9_APPLICATION_PROBES + E9_IMPLEMENTATION_PROBES).map { spec ->
            val measured = when (spec.id) {
                "PRB-05" -> mapOf("prompt_count" to "1")
                "PRB-06" -> mapOf("max_url_chars" to "900")
                "PRB-12" -> mapOf("execution" to "none", "consumption" to "none")
                else -> emptyMap()
            }
            ProbeObservation(
                probeId = spec.id,
                result = ProbeResult.PASS,
                measured = measured,
                notes = "probe ok ?cap=cap_AbCdEfGhIjKlMnOpQrStUv",
            )
        }

        vm.recordChannelQualification("ProChat", "Pro", "LinkMode", allPass)
        composeRule.waitForIdle()

        val rec = vm.uiState.value.channelQualifications.single()
        assertEquals(ChannelTier.C, rec.applicationTier)
        assertTrue(rec.implementationQualified)
        assertTrue(rec.agentContentEnabled)
        assertTrue(rec.observations.none { it.notes.contains("cap_AbCdEfGhIjKlMnOpQrStUv") })
        assertFalse(vm.uiState.value.statusMessage.orEmpty().contains("cap_"))
    }
}
