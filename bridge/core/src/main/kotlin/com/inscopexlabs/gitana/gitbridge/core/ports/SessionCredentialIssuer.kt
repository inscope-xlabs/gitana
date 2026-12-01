// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/ports/SessionCredentialIssuer.kt
package com.inscopexlabs.gitana.gitbridge.core.ports

/**
 * A newly issued session credential, handed to the operator once.
 *
 * @property secret what the agent presents: the local bearer, or the relay capability.
 * @property handover what the operator passes to the agent: the bearer, or the session URL.
 * @property expiresAtMillis when this credential stops working, at or before the session ends.
 */
class SessionCredential(
    val secret: String,
    val handover: String,
    val expiresAtMillis: Long,
) {
    /** Both values are credentials and never appear in a log line (RTB-23, RTB-54). */
    override fun toString(): String = "SessionCredential(expiresAtMillis=$expiresAtMillis, <redacted>)"
}

/** Result of [SessionCredentialIssuer.issue]. */
sealed class CredentialIssue {
    data class Issued(val credential: SessionCredential) : CredentialIssue()

    /** Nothing usable was issued. [reason] is sanitized. */
    data class Failed(val reason: String, val retryable: Boolean) : CredentialIssue()
}

/** Issues the credential of one path (v2 §8.5, `RTB-D20`). It does not decide who may use it. */
interface SessionCredentialIssuer {
    /** Issues a credential that lasts no later than [sessionExpiresAtMillis]. Never throws. */
    fun issue(sessionExpiresAtMillis: Long): CredentialIssue
}
