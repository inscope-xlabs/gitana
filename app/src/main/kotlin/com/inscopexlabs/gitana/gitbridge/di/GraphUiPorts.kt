package com.inscopexlabs.gitana.gitbridge.di

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.session.ChannelQualificationRecord
import com.inscopexlabs.gitana.gitbridge.core.session.ProbeObservation
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.selftest.SelfTestReport
import com.inscopexlabs.gitana.gitbridge.ui.audit.AuditHistoryPort
import com.inscopexlabs.gitana.gitbridge.ui.setup.SetupPort

/**
 * The setup screen's port, backed by the one [BridgeGraph] (plan task F5).
 *
 * Standard 1 – Stage 1: every call the setup screen makes reaches the vault, policy store, relay
 *                       settings or self-test of the running graph.
 * Standard 1 – Stage 2: there is no copy of any of them here, so what the screen shows is what the
 *                       transports enforce.
 * Standard 1 – Stage 3: a secret passes through as a [CharArray] or a one-shot buffer and is never
 *                       logged. A vault failure reaches the view model, which shows a message.
 */
class GraphSetupPort(private val graph: BridgeGraph) : SetupPort {
    override fun isGitHubPatProvisioned(): Boolean = graph.credentialVault.isProvisioned(CredentialClass.GITHUB_PAT)
    override fun storeGitHubPat(pat: CharArray) = graph.credentialVault.store(CredentialClass.GITHUB_PAT, pat)
    override fun revokeGitHubPat() = graph.credentialVault.revoke(CredentialClass.GITHUB_PAT)

    override suspend fun loadPolicyConfig(): PolicyConfigLoadResult = graph.loadPolicyConfig()
    override suspend fun savePolicyConfig(config: PolicyConfig): PolicyConfigLoadResult = graph.savePolicyConfig(config)

    override fun loadRelayConfig(): RelayConfig = graph.loadRelayConfig()
    override fun saveRelayConfig(config: RelayConfig): RelayConfigValidation = graph.saveRelayConfig(config)

    override fun isRelaySecretProvisioned(): Boolean = graph.relayDeviceCredentialManager.isProvisioned()
    override fun provisionRelaySecret(secret: CharArray) = graph.relayDeviceCredentialManager.provision(secret)
    override fun generateRelaySecret(): String =
        graph.relayDeviceCredentialManager.provisionGenerated().use { String(it) }
    override fun rotateRelaySecret(): String =
        graph.relayDeviceCredentialManager.rotate().use { String(it) }
    override fun revokeRelaySecret() = graph.relayDeviceCredentialManager.revoke()
    override fun relayVerifier(): String? = graph.relayDeviceCredentialManager.verifier()

    override suspend fun runSelfTest(probeRelayHealth: Boolean): SelfTestReport =
        graph.selfTestRunner.runDiagnostics(probeRelayHealth)

    override fun listChannelQualifications(): List<ChannelQualificationRecord> =
        graph.listChannelQualifications()

    override fun recordChannelQualification(
        applicationId: String,
        plan: String,
        mode: String,
        observations: List<ProbeObservation>,
    ): ChannelQualificationRecord =
        graph.recordChannelQualification(applicationId, plan, mode, observations)
}

/**
 * The audit screen's port, over the graph's Room sink and emitter (plan tasks F2, F5).
 *
 * Standard 2 – Stage 4: delegates history reads/clears via suspending DAO operations off main thread.
 * Standard 2 – Stage 5: narrows the UI/ViewModel contract to [AuditHistoryPort].
 */
class GraphAuditPort(private val graph: BridgeGraph) : AuditHistoryPort {
    override suspend fun listRecent(limit: Int): List<AuditEvent> = graph.roomAuditSink.listRecent(limit)
    override suspend fun clearAll(): Int = graph.clearAudit()
    override fun failureCount(): Int = graph.auditEmitter.failureCount
}
