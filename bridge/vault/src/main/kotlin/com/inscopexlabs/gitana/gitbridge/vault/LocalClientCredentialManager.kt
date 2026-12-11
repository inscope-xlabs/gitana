package com.inscopexlabs.gitana.gitbridge.vault

import java.security.SecureRandom

/**
 * Pairing, scoping, rotation and revocation of the local-client credential (Path A).
 *
 * Per spec 6.1 and A10 the per-session bearer is held in memory on the phone
 * (RTB-07): it is generated here, kept only as a char array owned by this manager,
 * and never written to disk. Issuing replaces the previous bearer (rotation);
 * revocation wipes it, after which every verification fails closed.
 *
 * Standard 1 – Stage 3: verification is constant-time and per class only; a revoked or
 *                       absent bearer verifies as false with comparable timing;
 *                       `toString` never exposes the bearer.
 * Standard 2 – Stage 4: all reads, rotations, and revocations of the in-memory bearer synchronize
 *                       under an internal lock so concurrent Ktor handlers never observe a
 *                       half-wiped array.
 * Standard 2 – Stage 5: pure JVM manager with constructor-injected [SecureRandom].
 */
class LocalClientCredentialManager(
    private val random: SecureRandom = SecureRandom(),
) {

    private val lock = Any()

    /** Owned by this manager; wiped on rotate and revoke. Never persisted. */
    private var bearer: CharArray? = null

    /**
     * Scope tag recorded at pairing time (session or grant identifier). Not a secret.
     * `null` until a bearer is issued.
     */
    @Volatile
    var scope: String? = null
        private set

    /**
     * Issues (or rotates) the local-client bearer for [scope]: 32 random bytes as
     * 43 base64url characters, no padding, no newline. The caller receives a
     * [SecretBuffer] that wipes itself when [SecretBuffer.use] finishes; the manager
     * keeps its own copy for verification until the next issue or [revoke].
     */
    fun issue(scope: String): SecretBuffer {
        require(scope.isNotBlank()) { "Local-client credential scope must not be blank." }
        val bytes = ByteArray(GENERATED_BYTES).also { random.nextBytes(it) }
        val chars = KeystoreCredentialVault.generatedChars(bytes)
        bytes.fill(0)
        return synchronized(lock) {
            wipeBearer()
            bearer = chars
            this.scope = scope.trim()
            SecretBuffer(chars)
        }
    }

    /** Constant-time check of a presented bearer against the issued one only. */
    fun verify(presented: CharArray): Boolean = synchronized(lock) {
        val current = bearer ?: return@synchronized againstDummy(presented)
        SecretBuffer.constantTimeEquals(current, presented)
    }

    /** Wipes the issued bearer; verification fails closed afterwards. */
    fun revoke() = synchronized(lock) {
        wipeBearer()
        scope = null
    }

    /** Masked on purpose: never returns or logs the bearer (RTB-54). */
    override fun toString(): String = synchronized(lock) {
        "LocalClientCredentialManager(scope=${scope ?: "none"}, issued=${bearer != null})"
    }

    private fun wipeBearer() {
        bearer?.fill('\u0000')
        bearer = null
    }

    private fun againstDummy(presented: CharArray): Boolean =
        SecretBuffer.constantTimeEquals(presented, DUMMY)

    companion object {
        const val GENERATED_BYTES = 32
        private const val GENERATED_BASE64URL_CHARS = 43
        private val DUMMY = CharArray(GENERATED_BASE64URL_CHARS)
    }
}
