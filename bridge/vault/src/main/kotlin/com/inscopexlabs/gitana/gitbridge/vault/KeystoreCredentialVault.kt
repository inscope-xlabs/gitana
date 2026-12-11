package com.inscopexlabs.gitana.gitbridge.vault

import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialStorePort
import java.security.SecureRandom

/**
 * `CredentialStorePort` implementation: Keystore-backed AES-GCM ciphertext in private
 * storage (spec 6.1, RTB-30), with per-class credentials (RTB-04).
 *
 * Standard 1 – Stage 1: store/generate/verify/revoke per [CredentialClass]; the GitHub
 *                       PAT is decrypted only inside [withGitHubToken]'s block.
 * Standard 1 – Stage 2: ciphertext is delegated to [CipherBlobStore] (private storage,
 *                       excluded from backup); this class holds no plaintext fields.
 * Standard 1 – Stage 3: a missing, tampered or unusable credential fails closed with a
 *                       sanitized [BridgeException]; verification compares in constant
 *                       time against only the credential's own class; revoked classes
 *                       verify as false; `toString` never exposes any credential.
 * Standard 2 – Stage 4: no owned scopes or static singletons; temporary char/byte arrays are
 *                       wiped in `finally` blocks across both normal and error paths; delegates
 *                       synchronized blob access to [CipherBlobStore].
 * Standard 2 – Stage 5: constructor-injected [CipherBlobStore] and [SecureRandom] behind
 *                       [CredentialStorePort].
 *
 * Session classes ([CredentialClass.SESSION_KEY], [CredentialClass.TASK_SESSION]) may be
 * generated here for issuance, but per A10/RTB-07 live session state stays in memory and
 * a restart ends the session; the vault provides the generation primitive, S4/E-phase
 * own the per-session lifecycle.
 */
class KeystoreCredentialVault(
    private val blobs: CipherBlobStore,
    private val secureRandom: SecureRandom = SecureRandom(),
) : CredentialStorePort {

    /**
     * Stores [secret] as the credential for [credentialClass], replacing any previous
     * value. Callers pass the secret in a [SecretBuffer] or a `CharArray` they wipe.
     */
    fun store(credentialClass: CredentialClass, secret: CharArray) {
        blobs.store(aliasOf(credentialClass), secret)
    }

    /**
     * Generates a random [lengthBytes]-byte credential for [credentialClass], stores it
     * encrypted at rest and returns it as a [SecretBuffer]. The buffer wipes itself when
     * [SecretBuffer.use] finishes; the ciphertext remains until [revoke].
     */
    fun generate(credentialClass: CredentialClass, lengthBytes: Int = DEFAULT_GENERATED_BYTES): SecretBuffer {
        require(lengthBytes in MIN_GENERATED_BYTES..MAX_GENERATED_BYTES) {
            "Requested credential length is outside the supported range."
        }
        val bytes = ByteArray(lengthBytes).also { secureRandom.nextBytes(it) }
        val chars = generatedChars(bytes)
        bytes.fill(0)
        return try {
            blobs.store(aliasOf(credentialClass), chars)
            SecretBuffer(chars)
        } finally {
            chars.fill('\u0000')
        }
    }

    /**
     * Whether a credential is provisioned for [credentialClass].
     * Checks ciphertext presence only; never decrypts (RTB-31 plaintext lifetime).
     */
    fun isProvisioned(credentialClass: CredentialClass): Boolean =
        blobs.exists(aliasOf(credentialClass))

    override fun <T> withGitHubToken(block: (CharArray) -> T): T {
        val buffer = try {
            blobs.load(aliasOf(CredentialClass.GITHUB_PAT))
                ?: throw credentialUnavailable("No GitHub token is provisioned.")
        } catch (e: VaultException) {
            throw credentialUnavailable("GitHub token is unavailable.")
        }
        return buffer.use(block)
    }

    /**
     * Reads a copy of the stored secret for [credentialClass], or returns `null` when
     * missing or corrupted. Callers own the returned array and MUST wipe it immediately.
     */
    fun readForTransport(credentialClass: CredentialClass): CharArray? {
        val buffer = try {
            blobs.load(aliasOf(credentialClass))
        } catch (_: VaultException) {
            null
        } ?: return null
        return buffer.use { copy ->
            try {
                copy.copyOf()
            } finally {
                copy.fill('\u0000')
            }
        }
    }

    override fun verify(credentialClass: CredentialClass, presented: CharArray): Boolean {
        val buffer = try {
            blobs.load(aliasOf(credentialClass))
        } catch (e: VaultException) {
            return false
        } ?: return constantTimeAgainstDummy(presented)
        return try {
            buffer.use { stored ->
                try {
                    SecretBuffer.constantTimeEquals(stored, presented)
                } finally {
                    stored.fill('\u0000')
                }
            }
        } catch (e: VaultException) {
            false
        }
    }

    override fun revoke(credentialClass: CredentialClass) {
        blobs.delete(aliasOf(credentialClass))
    }

    /** Masked on purpose: never returns or logs any credential or ciphertext (RTB-54). */
    override fun toString(): String = "KeystoreCredentialVault(classes=${CredentialClass.entries.size})"

    private fun aliasOf(credentialClass: CredentialClass): String = credentialClass.name

    private fun credentialUnavailable(message: String): BridgeException = BridgeException(
        BridgeError(
            code = ErrorCode.AUTH_FAILED,
            category = ErrorCategory.AUTHENTICATION,
            httpStatus = 401,
            retryable = false,
            executionState = ExecutionState.NOT_STARTED,
            message = message,
        ),
    )

    /**
     * Burns the time a comparison against a stored credential would take, then fails closed:
     * a class that holds no credential never verifies, whatever the caller presents.
     */
    private fun constantTimeAgainstDummy(presented: CharArray): Boolean {
        SecretBuffer.constantTimeEquals(presented, DUMMY_SECRET)
        return false
    }

    companion object {
        const val DEFAULT_GENERATED_BYTES = 32
        const val MIN_GENERATED_BYTES = 16
        const val MAX_GENERATED_BYTES = 64

        /**
         * Same length as a typical generated credential, so a missing credential does not change
         * timing. It holds no credential's characters, so nothing can match it by accident.
         */
        private val DUMMY_SECRET = CharArray(DEFAULT_GENERATED_BYTES) { '\u0001' }

        /**
         * Base64url characters of [bytes], 43 characters for 32 bytes (local-client
         * bearer format, Path A) with no padding and no newline.
         */
        fun generatedChars(bytes: ByteArray): CharArray {
            val encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            return encoded.toCharArray()
        }
    }
}

/** Base type for vault-internal failures; always sanitized before leaving the module. */
open class VaultException(message: String, cause: Throwable?) : RuntimeException(message, cause)
