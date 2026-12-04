package com.inscopexlabs.gitana.gitbridge.local

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.session.AgentAccess
import com.inscopexlabs.gitana.gitbridge.core.session.AgentAuthenticator
import com.inscopexlabs.gitana.gitbridge.core.session.PlanChannel
import java.net.URLDecoder

/**
 * Authenticates the per-session local bearer on every request, even on loopback (RTB-22,
 * RTB-23, RTB-04, `RTB-D20`), and resolves it to the session's guard.
 *
 * - Credential travels only in the `Authorization` header as `Bearer <43-char token>`.
 * - Token shape: 32 random bytes, base64url without padding → exactly 43 characters of `[A-Za-z0-9_-]`.
 * - Missing, malformed or unknown token → [AuthDecision.Unauthorized] (HTTP 401 / AUTH_FAILED).
 * - A known token whose session cannot act → [AuthDecision.Refused] with the session's error.
 * - Token present in the query string → [AuthDecision.TokenInQuery] (HTTP 400 / VALIDATION_FAILED).
 * - Health path (`/api/v1/health`) is exempt (OpenAPI `security: []`) and yields no guard.
 * - The presented token is never logged or retained.
 */
class LocalAuthPlugin(
    private val agents: AgentAuthenticator,
) {
    /**
     * @param path request path (e.g. `/api/v1/health` or `/api/v1/tools/read_file`)
     * @param authorizationHeaders every `Authorization` header value received
     * @param queryString raw query string, or null / empty when absent
     */
    fun authenticate(
        path: String,
        authorizationHeaders: List<String>,
        queryString: String?,
    ): AuthDecision {
        if (isHealthPath(path)) return AuthDecision.Exempt

        if (queryContainsToken(queryString)) return AuthDecision.TokenInQuery

        val header = authorizationHeaders.singleOrNull()
            ?: return AuthDecision.Unauthorized

        val token = parseBearerToken(header) ?: return AuthDecision.Unauthorized

        return when (val access = agents.authenticate(token, PlanChannel.LOCAL)) {
            is AgentAccess.Granted -> AuthDecision.Ok(access.guard)
            is AgentAccess.Refused -> if (access.errorCode == ErrorCode.AUTH_FAILED) {
                AuthDecision.Unauthorized
            } else {
                AuthDecision.Refused(access.errorCode)
            }
        }
    }

    /** An exact match, so that no longer path inherits the exemption. */
    private fun isHealthPath(path: String): Boolean =
        path.trimEnd('/').lowercase() == HEALTH_PATH

    private fun queryContainsToken(query: String?): Boolean {
        if (query.isNullOrEmpty()) return false
        // Any query parameter that looks like a bearer or raw token is rejected (RTB-23),
        // whether or not its name is percent-encoded.
        return QUERY_TOKEN_HINT.containsMatchIn(query) ||
            query.split('&').any { parameter ->
                '=' in parameter &&
                    QUERY_TOKEN_HINT.containsMatchIn(decodeName(parameter.substringBefore('=')) + "=")
            }
    }

    private fun decodeName(name: String): String = try {
        URLDecoder.decode(name, "UTF-8")
    } catch (_: IllegalArgumentException) {
        name // A malformed escape names no parameter; the raw text was already checked.
    }

    private fun parseBearerToken(header: String): String? {
        val match = BEARER_PATTERN.matchEntire(header.trim()) ?: return null
        return match.groupValues[1]
    }

    private companion object {
        const val HEALTH_PATH = "/api/v1/health"
        /** Exactly 43 base64url characters after the Bearer scheme (schema RequestHeaders). */
        val BEARER_PATTERN = Regex("""^Bearer ([A-Za-z0-9_-]{43})$""")
        /**
         * Detects tokens placed in the query string (e.g. `?token=…`, `?access_token=…`,
         * `?authorization=Bearer…`). Case-insensitive; does not require a full parse.
         */
        val QUERY_TOKEN_HINT = Regex(
            """(?:^|[&?])(?:token|access_token|authorization|auth|bearer)=""",
            RegexOption.IGNORE_CASE,
        )
    }
}

/** Outcome of local-client authentication. */
sealed interface AuthDecision {
    /** The path needs no credential. */
    data object Exempt : AuthDecision

    /** Credential accepted: its session is active, and [guard] limits what it may do. */
    data class Ok(val guard: RequestGuard) : AuthDecision

    /** Missing, malformed, or unknown credential → 401 AUTH_FAILED. */
    data object Unauthorized : AuthDecision

    /** The credential is known but its session cannot act (locked, suspended or expired). */
    data class Refused(val errorCode: ErrorCode) : AuthDecision

    /** Token appeared in the query string → 400 VALIDATION_FAILED. */
    data object TokenInQuery : AuthDecision
}
