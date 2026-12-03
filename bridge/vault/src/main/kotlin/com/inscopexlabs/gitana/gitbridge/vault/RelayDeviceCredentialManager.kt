package com.inscopexlabs.gitana.gitbridge.vault

import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import java.security.SecureRandom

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

    /** Masked on purpose: never returns or logs the credential (RTB-54). */
    override fun toString(): String =
        "RelayDeviceCredentialManager(provisioned=${isProvisioned()})"
}
