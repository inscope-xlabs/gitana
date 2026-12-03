// bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayConfig.kt
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import java.net.URI
import java.security.SecureRandom

/**
 * Standard 1 – Stage 1: The relay endpoint, the device identity and the
 *                       heartbeat values are described by one configuration
 *                       object that validates itself.
 * Standard 1 – Stage 2: The configuration, the credential source and the
 *                       randomness source are injected into the client and the
 *                       connection manager, so a deployment can change them
 *                       without touching the transport code.
 * Standard 1 – Stage 3: A disabled relay, a plaintext or malformed URL, a URL
 *                       that carries a query string or user information, an
 *                       invalid device identifier, a missing credential and a
 *                       failing randomness source are all refused with a typed
 *                       reason instead of an exception.
 *
 * Relay spec 4, 5, 9.3, v2 spec 5.2, `RTB-24`, `RTB-25`, `RTB-46`,
 * `DV-RTB-RELAY-PING-S`, `DV-RTB-RELAY-TIMEOUT-S`, `DV-RTB-TIMEOUT-CONNECT-S`.
 *
 * @property enabled Whether the relay transport is switched on. The relay is
 *   optional and off by default; the local bridge never depends on it.
 * @property connectUrl The absolute `wss` URL of the device connect route. It
 *   must not carry a query string, a fragment or user information: the device
 *   credential travels in the `Authorization` header only.
 * @property deviceId The opaque device identifier, `dev_<opaque>`.
 * @property pingIntervalSeconds Protocol heartbeat interval in seconds.
 * @property deadPeerTimeoutSeconds Dead-peer timeout in seconds.
 * @property connectTimeoutSeconds Connect and TLS handshake timeout in
 *   seconds.
 */
data class RelayConfig(
    val enabled: Boolean = false,
    val connectUrl: String = "",
    val deviceId: String = "",
    val pingIntervalSeconds: Int = FrameLimits.RELAY_PING_SECONDS,
    val deadPeerTimeoutSeconds: Int = FrameLimits.RELAY_DEAD_PEER_TIMEOUT_SECONDS,
    val connectTimeoutSeconds: Int = CONNECT_TIMEOUT_SECONDS,
) {

    /**
     * Validates this configuration.
     *
     * @return [RelayConfigValidation.Valid] when the relay may be used,
     *   [RelayConfigValidation.Disabled] when the relay is switched off, and
     *   [RelayConfigValidation.Invalid] with a sanitized reason otherwise.
     */
    fun validate(): RelayConfigValidation {
        if (!enabled) return RelayConfigValidation.Disabled

        if (connectUrl.isBlank()) {
            return RelayConfigValidation.Invalid("The relay connect URL is empty")
        }
        val uri = runCatching { URI(connectUrl) }.getOrNull()
            ?: return RelayConfigValidation.Invalid("The relay connect URL is not a valid URI")
        if (uri.scheme?.lowercase() != "wss") {
            return RelayConfigValidation.Invalid("The relay connect URL must use the wss scheme")
        }
        if (uri.rawQuery != null || uri.rawFragment != null) {
            return RelayConfigValidation.Invalid(
                "The relay connect URL must not carry a query string or a fragment",
            )
        }
        if (uri.userInfo != null) {
            return RelayConfigValidation.Invalid(
                "The relay connect URL must not carry user information",
            )
        }
        if (uri.host.isNullOrBlank()) {
            return RelayConfigValidation.Invalid("The relay connect URL has no host")
        }
        if (!DEVICE_ID_PATTERN.matches(deviceId)) {
            return RelayConfigValidation.Invalid("The relay device identifier is not a dev_ identifier")
        }
        if (pingIntervalSeconds <= 0) {
            return RelayConfigValidation.Invalid("The relay heartbeat interval must be positive")
        }
        if (deadPeerTimeoutSeconds <= pingIntervalSeconds) {
            return RelayConfigValidation.Invalid(
                "The relay dead-peer timeout must be longer than the heartbeat interval",
            )
        }
        if (connectTimeoutSeconds <= 0) {
            return RelayConfigValidation.Invalid("The relay connect timeout must be positive")
        }
        return RelayConfigValidation.Valid(this)
    }

    companion object {
        /** Outbound connect and TLS handshake timeout (`DV-RTB-TIMEOUT-CONNECT-S`). */
        const val CONNECT_TIMEOUT_SECONDS: Int =
            (DefaultResourceLimits.DEFAULT_CONNECT_TIMEOUT_MILLIS / 1_000L).toInt()

        /** The opaque device identifier shape (`dev_<opaque>`). */
        private val DEVICE_ID_PATTERN = Regex("^dev_[A-Za-z0-9_-]{1,128}$")
    }
}

/**
 * The outcome of validating a [RelayConfig].
 */
sealed class RelayConfigValidation {

    /** The relay is switched off; the local path is unaffected. */
    object Disabled : RelayConfigValidation()

    /** The configuration may be used. */
    data class Valid(val config: RelayConfig) : RelayConfigValidation()

    /** The configuration is refused; [reason] is sanitized and safe to show. */
    data class Invalid(val reason: String) : RelayConfigValidation()
}

/**
 * Supplies the relay-device credential for the WebSocket upgrade.
 *
 * The credential is a 32-byte random value in base64url without padding. It is
 * held by the vault on the device and is never part of the local-client
 * credential or the GitHub token (relay spec 4, `RTB-25`).
 */
interface RelayCredentialSource {

    /**
     * Returns a copy of the base64url-encoded relay-device credential, or null
     * when no credential is provisioned.
     *
     * The caller owns the returned buffer and must clear it as soon as it has
     * been used.
     */
    fun readDeviceCredential(): CharArray?
}

/**
 * Source of the random bytes used for the device nonce and for the backoff
 * jitter.
 */
interface RelayRandom {

    /**
     * Returns [size] cryptographically strong random bytes.
     *
     * @throws IllegalArgumentException when [size] is negative.
     */
    fun nextBytes(size: Int): ByteArray

    /** Returns a value in `[0, 1)`. */
    fun nextDouble(): Double
}

/**
 * The production [RelayRandom], backed by [SecureRandom].
 *
 * @param source The underlying generator; one is created when none is given.
 */
class SecureRelayRandom(private val source: SecureRandom = SecureRandom()) : RelayRandom {

    override fun nextBytes(size: Int): ByteArray {
        require(size >= 0) { "The random size must not be negative" }
        val bytes = ByteArray(size)
        source.nextBytes(bytes)
        return bytes
    }

    override fun nextDouble(): Double = source.nextDouble()
}
