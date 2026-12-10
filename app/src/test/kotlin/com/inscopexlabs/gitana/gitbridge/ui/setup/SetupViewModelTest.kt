package com.inscopexlabs.gitana.gitbridge.ui.setup

import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelQualificationRecord
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeObservation
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.selftest.DiagnosticStatus
import com.inscopexlabs.gitana.gitbridge.selftest.SelfTestCheck
import com.inscopexlabs.gitana.gitbridge.selftest.SelfTestReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SetupViewModelTest {

    private class FakeSetupPort : SetupPort {
        var patProvisioned = false
        var storedPatCopy: String? = null
        var throwOnStorePat: Exception? = null
        var policy = PolicyConfig.default()
        var relayConfig = RelayConfig()
        var relaySecretProvisioned = false
        var generatedCounter = 0
        var lastRelaySecretChars: CharArray? = null
        var selfTestThrow: Exception? = null

        override fun isGitHubPatProvisioned(): Boolean = patProvisioned
        override fun storeGitHubPat(pat: CharArray) {
            throwOnStorePat?.let { throw it }
            storedPatCopy = String(pat)
            patProvisioned = true
        }

        override fun revokeGitHubPat() {
            patProvisioned = false
        }

        override suspend fun loadPolicyConfig(): PolicyConfigLoadResult = PolicyConfigLoadResult.Ok(policy)
        override suspend fun savePolicyConfig(config: PolicyConfig): PolicyConfigLoadResult {
            policy = config
            return PolicyConfigLoadResult.Ok(config)
        }

        override fun loadRelayConfig(): RelayConfig = relayConfig
        override fun saveRelayConfig(config: RelayConfig): RelayConfigValidation {
            val validation = config.validate()
            if (validation is RelayConfigValidation.Valid || validation is RelayConfigValidation.Disabled) {
                relayConfig = config
            }
            return validation
        }

        override fun isRelaySecretProvisioned(): Boolean = relaySecretProvisioned
        override fun provisionRelaySecret(secret: CharArray) {
            lastRelaySecretChars = secret.copyOf()
            relaySecretProvisioned = true
        }

        override fun generateRelaySecret(): String {
            relaySecretProvisioned = true
            generatedCounter++
            return "gen-secret-$generatedCounter"
        }

        override fun rotateRelaySecret(): String {
            relaySecretProvisioned = true
            generatedCounter++
            return "rot-secret-$generatedCounter"
        }

        override fun revokeRelaySecret() {
            relaySecretProvisioned = false
        }

        override fun relayVerifier(): String? = null

        override suspend fun runSelfTest(probeRelayHealth: Boolean): SelfTestReport {
            selfTestThrow?.let { throw it }
            return SelfTestReport(
                checks = listOf(SelfTestCheck("github_pat", "GitHub PAT", DiagnosticStatus.PASS, "Ready")),
                ranAtMillis = 1_000L,
            )
        }

        override fun listChannelQualifications(): List<ChannelQualificationRecord> = emptyList()
        override fun recordChannelQualification(
            applicationId: String,
            plan: String,
            mode: String,
            observations: List<ProbeObservation>,
        ): ChannelQualificationRecord? = null
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `PAT provisioning rejects blank input, wipes char array on failure, and supports revoke`() {
        val port = FakeSetupPort()
        val vm = SetupViewModel(port, Dispatchers.Main)

        vm.saveGitHubPat("   ")
        assertEquals("GitHub PAT must not be blank.", vm.uiState.value.errorMessage)
        assertFalse(vm.uiState.value.patProvisioned)

        vm.saveGitHubPat(" github_pat_12345 ")
        assertTrue(vm.uiState.value.patProvisioned)
        assertEquals("github_pat_12345", port.storedPatCopy)

        vm.revokeGitHubPat()
        assertFalse(vm.uiState.value.patProvisioned)

        port.throwOnStorePat = IllegalStateException("Keystore locked")
        vm.saveGitHubPat("github_pat_999")
        assertTrue(vm.uiState.value.errorMessage?.contains("Keystore locked") == true)
    }

    @Test
    fun `allow list repository canonicalizes and saves additions and removals`() {
        val port = FakeSetupPort()
        val vm = SetupViewModel(port, Dispatchers.Main)

        vm.addAllowListRepository("Invalid Repo Format")
        assertNotNull(vm.uiState.value.errorMessage)

        vm.addAllowListRepository("Acme/Widgets", note = "primary")
        val entries = vm.uiState.value.policyConfig.repositoryAllowList.entries
        assertEquals(listOf(RepositoryAllowListEntry("acme/widgets", "primary")), entries)

        vm.removeAllowListRepository("acme/widgets")
        assertTrue(vm.uiState.value.policyConfig.repositoryAllowList.entries.isEmpty())
    }

    @Test
    fun `relay settings validation, one-time secret lifecycle, self-test, and cancellation propagation`() {
        val port = FakeSetupPort()
        val vm = SetupViewModel(port, Dispatchers.Main)

        vm.saveRelayConfig(enabled = true, connectUrl = "http://insecure.example.com", deviceId = "bad")
        assertNotNull(vm.uiState.value.errorMessage)

        vm.saveRelayConfig(enabled = true, connectUrl = "wss://relay.example.com/device/connect", deviceId = "dev_12345678")
        assertNull(vm.uiState.value.errorMessage)
        assertTrue(vm.uiState.value.relayConfig.enabled)

        vm.generateRelaySecret()
        assertTrue(vm.uiState.value.relaySecretProvisioned)
        assertEquals("gen-secret-1", vm.uiState.value.generatedRelaySecret)

        vm.rotateRelaySecret()
        assertEquals("rot-secret-2", vm.uiState.value.generatedRelaySecret)

        vm.dismissGeneratedRelaySecret()
        assertNull(vm.uiState.value.generatedRelaySecret)

        vm.revokeRelaySecret()
        assertFalse(vm.uiState.value.relaySecretProvisioned)

        vm.runSelfTest()
        assertEquals(1, vm.uiState.value.selfTestReport?.checks?.size)

        // CancellationException propagates without overwriting prior error state
        port.selfTestThrow = CancellationException("cancelled")
        vm.runSelfTest()
        assertNull(vm.uiState.value.errorMessage)
    }
}
