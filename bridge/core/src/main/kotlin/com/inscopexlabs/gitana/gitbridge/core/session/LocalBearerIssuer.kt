// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/LocalBearerIssuer.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialIssue
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredential
import com.inscopexlabs.gitana.gitbridge.core.ports.SessionCredentialIssuer
import java.security.SecureRandom
import java.util.Base64

/**
 * Standard 1 – Stage 1: issues the Path A per-session bearer.
 * Standard 1 – Stage 2: the random source is injected.
 * Standard 1 – Stage 3: a failing random source yields a typed failure, never a weaker value.
 *
 * 32 secure random bytes, base64url without padding (`DV-RTB-TOKEN-ENTROPY-BITS`,
 * `DV-RTB-TOKEN-ENCODING`, `RTB-D20`). It lasts as long as its session.
 */
class LocalBearerIssuer(private val random: SecureRandom = SecureRandom()) : SessionCredentialIssuer {

    override fun issue(sessionExpiresAtMillis: Long): CredentialIssue =
        try {
            val bytes = ByteArray(BEARER_BYTES)
            random.nextBytes(bytes)
            val bearer = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            bytes.fill(0)
            CredentialIssue.Issued(SessionCredential(bearer, bearer, sessionExpiresAtMillis))
        } catch (e: RuntimeException) {
            CredentialIssue.Failed("No secure random value is available.", retryable = true)
        }

    private companion object {
        const val BEARER_BYTES = 32
    }
}
