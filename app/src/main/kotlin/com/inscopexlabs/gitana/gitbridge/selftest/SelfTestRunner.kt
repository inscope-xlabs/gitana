package com.inscopexlabs.gitana.gitbridge.selftest

import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfig
import com.inscopexlabs.gitana.gitbridge.relay.RelayConfigValidation
import com.inscopexlabs.gitana.gitbridge.service.HealthState
import com.inscopexlabs.gitana.gitbridge.service.NetworkStatus
import com.inscopexlabs.gitana.gitbridge.service.ServiceHealth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI

enum class DiagnosticStatus { PASS, WARN, FAIL, SKIPPED }

data class SelfTestCheck(
    val id: String,
    val title: String,
    val status: DiagnosticStatus,
    val detail: String,
)

data class SelfTestReport(
    val checks: List<SelfTestCheck>,
    val ranAtMillis: Long,
)

/**
 * Local readiness and optional relay `/gitana/health` probe (spec §12).
 * Never stores, sends, or logs credentials, PATs, or file contents (`RTB-07`, `RTB-54`).
 */
class SelfTestRunner(
    private val policyConfig: () -> PolicyConfig,
    private val relayConfig: () -> RelayConfig,
    private val isCredentialProvisioned: (CredentialClass) -> Boolean,
    private val serviceHealth: () -> ServiceHealth,
    private val networkStatus: () -> NetworkStatus,
    private val httpClient: OkHttpClient,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {

    suspend fun runDiagnostics(probeRelayHealth: Boolean = true): SelfTestReport {
        val checks = mutableListOf<SelfTestCheck>()
        val patReady = runCatching { isCredentialProvisioned(CredentialClass.GITHUB_PAT) }.getOrDefault(false)
        checks += SelfTestCheck(
            id = "github_pat",
            title = "GitHub PAT",
            status = if (patReady) DiagnosticStatus.PASS else DiagnosticStatus.FAIL,
            detail = if (patReady) "Fine-grained PAT encrypted in Keystore vault." else "No GitHub PAT provisioned in Setup.",
        )

        val allowCount = policyConfig().repositoryAllowList.entries.size
        checks += SelfTestCheck(
            id = "allow_list",
            title = "Repository Allow-List",
            status = if (allowCount > 0) DiagnosticStatus.PASS else DiagnosticStatus.WARN,
            detail = if (allowCount > 0) "$allowCount repository allow-listed." else "Empty (fail-closed). Add owner/repo in Setup.",
        )

        val health = serviceHealth()
        checks += SelfTestCheck(
            id = "local_http",
            title = "Local Loopback HTTP",
            status = when (health.localHttp) {
                HealthState.HEALTHY -> DiagnosticStatus.PASS
                HealthState.DEGRADED, HealthState.STARTING -> DiagnosticStatus.WARN
                HealthState.STOPPED -> DiagnosticStatus.WARN
                HealthState.FAILED -> DiagnosticStatus.FAIL
            },
            detail = when (health.localHttp) {
                HealthState.HEALTHY -> "Listening on ${health.localAddresses.joinToString()} port ${health.localPort}."
                HealthState.DEGRADED -> "Partial loopback on ${health.localAddresses.joinToString()} port ${health.localPort}."
                HealthState.STARTING -> "Starting local listener."
                HealthState.STOPPED -> "Service stopped. Start service from Status screen."
                HealthState.FAILED -> health.lastError ?: "Local listener failed."
            },
        )

        val net = networkStatus()
        checks += SelfTestCheck(
            id = "network",
            title = "Validated Network",
            status = if (net.validated) DiagnosticStatus.PASS else DiagnosticStatus.WARN,
            detail = net.note,
        )

        val relay = relayConfig()
        val validation = relay.validate()
        val relayCredReady = runCatching { isCredentialProvisioned(CredentialClass.RELAY_DEVICE) }.getOrDefault(false)
        checks += when (validation) {
            RelayConfigValidation.Disabled -> SelfTestCheck(
                id = "relay_config",
                title = "Relay Configuration",
                status = DiagnosticStatus.SKIPPED,
                detail = "Optional relay transport is disabled.",
            )
            is RelayConfigValidation.Invalid -> SelfTestCheck(
                id = "relay_config",
                title = "Relay Configuration",
                status = DiagnosticStatus.FAIL,
                detail = validation.reason,
            )
            is RelayConfigValidation.Valid -> {
                if (!relayCredReady) {
                    SelfTestCheck(
                        id = "relay_config",
                        title = "Relay Configuration",
                        status = DiagnosticStatus.FAIL,
                        detail = "Relay URL valid, but device credential is not provisioned.",
                    )
                } else {
                    SelfTestCheck(
                        id = "relay_config",
                        title = "Relay Configuration",
                        status = DiagnosticStatus.PASS,
                        detail = "Configured for ${relay.deviceId}; device credential provisioned.",
                    )
                }
            }
        }

        if (probeRelayHealth && validation is RelayConfigValidation.Valid) {
            checks += probeRelay(relay.connectUrl)
        }

        return SelfTestReport(checks = checks, ranAtMillis = nowMillis())
    }

    private suspend fun probeRelay(connectUrl: String): SelfTestCheck = withContext(Dispatchers.IO) {
        val healthUrl = runCatching {
            val uri = URI(connectUrl)
            "https://${uri.rawAuthority}/gitana/health"
        }.getOrNull() ?: return@withContext SelfTestCheck(
            id = "relay_probe",
            title = "Relay Health Probe",
            status = DiagnosticStatus.FAIL,
            detail = "Could not derive health URL from relay configuration.",
        )

        runCatching {
            val request = Request.Builder()
                .url(healthUrl)
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    SelfTestCheck(
                        id = "relay_probe",
                        title = "Relay Health Probe",
                        status = DiagnosticStatus.PASS,
                        detail = "Relay responded HTTP ${response.code}.",
                    )
                } else {
                    SelfTestCheck(
                        id = "relay_probe",
                        title = "Relay Health Probe",
                        status = DiagnosticStatus.WARN,
                        detail = "Relay responded HTTP ${response.code}.",
                    )
                }
            }
        }.getOrElse { error ->
            SelfTestCheck(
                id = "relay_probe",
                title = "Relay Health Probe",
                status = DiagnosticStatus.WARN,
                detail = "Unreachable (${error.javaClass.simpleName}).",
            )
        }
    }
}
