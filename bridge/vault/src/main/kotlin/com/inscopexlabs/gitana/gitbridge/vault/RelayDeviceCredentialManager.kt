package com.inscopexlabs.gitana.gitbridge.vault

import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Provisioning, rotation and revocation of the relay-device credential (Path B).
 *
 * Per spec 6.1 the relay-device secret is encrypted at rest with the Keystore-backed
 * key (RTB-30): provisioning and rotation delegate to the vault, so only ciphertext
 * reaches private storage and the plaintext lives only inside a [SecretBuffer] during
 * the call that provisions it.
 *
 * Standard 1 – Stage 3: rotation is atomic (the new secret replaces the old in one
 *                       store); revocation removes the ciphertext, after which the
 *                       class verifies false; `toString` never exposes the secret.
 * Standard 2 – Stage 4: no owned scopes or main-thread stalls; temporary char/UTF-8 buffers are
 *                       wiped in `finally` blocks during verifier derivation.
 * Standard 2 – Stage 5: constructor-injected [KeystoreCredentialVault] and [SecureRandom].
 */
class RelayDeviceCredentialManager(
    private val vault: KeystoreCredentialVault,
    private val random: SecureRandom = SecureRandom(),
) {

    /**
     * Provisions (or replaces) the relay-device credential from operator-supplied
     * [secret]. The caller keeps ownership of [secret] and wipes it afterwards.
     */
    fun provision(secret: CharArray) {
        require(secret.isNotEmpty()) { "Relay-device credential must not be empty." }
        vault.store(CredentialClass.RELAY_DEVICE, secret)
    }

    /**
     * Generates a random relay-device credential, stores it encrypted at rest and
     * returns it once as a [SecretBuffer]; equivalent to [provision] for generated
     * credentials. The buffer wipes itself when [SecretBuffer.use] finishes.
     */
    fun provisionGenerated(): SecretBuffer = vault.generate(CredentialClass.RELAY_DEVICE)

    /** Whether a relay-device credential is currently provisioned. */
    fun isProvisioned(): Boolean = vault.isProvisioned(CredentialClass.RELAY_DEVICE)

    /** Replaces the credential with a freshly generated one and returns it once. */
    fun rotate(): SecretBuffer = provisionGenerated()

    /** Removes the credential; verification and use fail closed afterwards. */
    fun revoke() {
        vault.revoke(CredentialClass.RELAY_DEVICE)
    }

    /**
     * Returns the non-secret verifier of the currently provisioned relay-device
     * credential: `base64url(SHA-256(UTF-8 bytes of the credential string))`.
     *
     * This is the value the owner pastes into the device-registry workflow
     * (`dev:<verifier>`). The plaintext credential is read only for the duration
     * of the hash and is wiped immediately; it is never returned or logged
     * (relay specification 11.3).
     *
     * @return the 43-character base64url verifier, or null when no credential is
     *   provisioned or the stored value cannot be read.
     */
    fun verifier(): String? {
        val chars = vault.readForTransport(CredentialClass.RELAY_DEVICE) ?: return null
        return try {
            credentialVerifierOf(chars)
        } finally {
            chars.fill('\u0000')
        }
    }

    /** Masked on purpose: never returns or logs the credential (RTB-54). */
    override fun toString(): String =
        "RelayDeviceCredentialManager(provisioned=${isProvisioned()})"

    companion object {
        /**
         * Computes the verifier that the relay stores under `dev:<verifier>`.
         * Must match `credentialVerifier` in `relay/worker/src/registry.ts`.
         */
        fun credentialVerifierOf(credentialChars: CharArray): String {
            val byteBuffer = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(credentialChars))
            val utf8 = ByteArray(byteBuffer.remaining())
            byteBuffer.get(utf8)
            if (byteBuffer.hasArray()) {
                byteBuffer.array().fill(0)
            }
            return try {
                val digest = MessageDigest.getInstance("SHA-256").digest(utf8)
                Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
            } finally {
                utf8.fill(0)
            }
        }
    }
}
