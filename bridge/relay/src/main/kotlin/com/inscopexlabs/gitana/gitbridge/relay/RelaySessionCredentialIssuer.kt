// bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelaySessionCredentialIssuer.kt
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialIssue
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredential
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredentialIssuer
import java.net.URI

/**
 * Standard 1 – Stage 1: issues the Path B capability and builds the session URL.
 * Standard 1 – Stage 2: registration, configuration and time are injected; in production
 *                       [register] is [RelayClient.registerCapability].
 * Standard 1 – Stage 3: a disabled or invalid relay, an expired session, a failed registration
 *                       and an unexpected error yield a typed failure and no URL.
 *
 * The capability lasts ten minutes, or until the session ends if sooner
 * (`DV-RTB-NAV-LINK-TTL-S`). Single use and rolling links are E8. A successful registration
 * means the frame was sent; the relay does not acknowledge it. Plan tasks S4 and E2.
 */
class RelaySessionCredentialIssuer(
    private val configProvider: () -> RelayConfig,
    private val clock: ClockPort,
    private val register: (lifetimeMillis: Long) -> RelayCapabilityResult,
) : SessionCredentialIssuer {

    constructor(
        config: RelayConfig,
        clock: ClockPort,
        register: (lifetimeMillis: Long) -> RelayCapabilityResult,
    ) : this({ config }, clock, register)

    override fun issue(sessionExpiresAtMillis: Long): CredentialIssue =
        try {
            issueChecked(sessionExpiresAtMillis)
        } catch (e: RuntimeException) {
            CredentialIssue.Failed("The session URL could not be issued.", retryable = true)
        }

    private fun issueChecked(sessionExpiresAtMillis: Long): CredentialIssue {
        val config = configProvider()
        if (config.validate() !is RelayConfigValidation.Valid) {
            return CredentialIssue.Failed("The relay is not configured.", retryable = false)
        }
        // The connect URL was validated as `wss` with a host and no user information.
        val authority = URI(config.connectUrl).rawAuthority
        val lifetime = minOf(
            sessionExpiresAtMillis - clock.nowMillis(),
            RelayClient.DEFAULT_CAPABILITY_LIFETIME_MILLIS,
        )
        if (lifetime <= 0) return CredentialIssue.Failed("The session has expired.", retryable = false)
        return when (val result = register(lifetime)) {
            is RelayCapabilityResult.Registered -> {
                val capability = result.capability
                CredentialIssue.Issued(
                    SessionCredential(
                        secret = capability.value,
                        handover = "https://$authority$NAVIGATION_PATH?t=${capability.value}",
                        expiresAtMillis = capability.expiresAtMillis,
                    ),
                )
            }
            is RelayCapabilityResult.Failed ->
                CredentialIssue.Failed("The relay did not take the registration.", retryable = true)
        }
    }

    private companion object {
        /** The navigation route of the relay service (plan task E1). */
        const val NAVIGATION_PATH = "/gitana/nav/v1/s"
    }
}
