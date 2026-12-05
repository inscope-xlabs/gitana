package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Why a principal could not be produced from a relay assertion or session.
 */
enum class PrincipalMappingRejection {
    /** The assertion is missing when the frame type requires one. */
    MISSING_ASSERTION,

    /** The agent identifier is missing or does not match the contract. */
    MALFORMED_AGENT_ID,

    /** [asserted_by] is not the relay. */
    UNTRUSTED_ASSERTER,

    /** The assertion timestamp is missing, malformed, stale, or too far in the future. */
    MALFORMED_ASSERTED_AT,

    /** The scopes array violates schema element type, length, or uniqueness bounds. */
    MALFORMED_SCOPES,

    /** A navigation frame carried an assertion (forbidden by the contract). */
    ASSERTION_FORBIDDEN,

    /** The session record does not yield a usable principal identifier. */
    MISSING_SESSION_PRINCIPAL,
}

/**
 * The outcome of mapping a relay principal source to a canonical [Principal].
 */
sealed class PrincipalMappingResult {

    /**
     * A canonical principal was produced.
     *
     * The principal is an identity only. It is never a grant: the phone still
     * runs the policy engine (RTB-32). Scopes carried on the assertion are
     * advisory and are not copied into the principal.
     *
     * @property principal The canonical principal for this transport.
     * @property agentId The agent identifier that was mapped, when the source
     *   was an assertion. Null when the principal came from a session record.
     * @property advisoryScopes The scopes the relay asserted, when any. They
     *   are returned only so a caller can log or display them; they never
     *   authorize an operation.
     */
    data class Mapped(
        val principal: Principal,
        val agentId: String? = null,
        val advisoryScopes: List<String> = emptyList(),
    ) : PrincipalMappingResult()

    /**
     * The source could not be mapped.
     *
     * @property reason A sanitized explanation; it never quotes credentials
     *   or assertion bodies.
     * @property kind Why the mapping failed.
     */
    data class Rejected(
        val reason: String,
        val kind: PrincipalMappingRejection,
    ) : PrincipalMappingResult()
}

/**
 * Maps a relay principal source to a canonical [Principal].
 *
 * The mapper is the only place that turns a relay `principal_assertion` or a
 * session-derived identity into a [Principal]. The assertion is input only:
 * it never grants authorization. The phone re-runs the policy engine on every
 * request (RTB-32, 6b#24).
 *
 * Two sources are supported:
 *
 * 1. **Request frames** carry a [RelayPrincipalAssertion]. The mapper checks
 *    the assertion against the relay envelope contract and produces a
 *    principal whose id is `relay-agent:<agent_id>` and whose transport is
 *    [TransportKind.RELAY]. Scopes are returned as advisory only.
 * 2. **Navigation frames** carry no assertion (E5, RTB-D22). The phone
 *    supplies the principal id from its own session record; the mapper only
 *    validates that the id is usable and stamps the transport as RELAY.
 *
 * Standard 1 – Stage 1: A well-formed assertion maps to a relay principal;
 *                       a session id maps to a session principal.
 * Standard 1 – Stage 2: The id prefix, agent-id pattern, clock, and freshness
 *                       bounds are explicit constructor parameters, so the
 *                       mapping holds no hidden configuration and can be
 *                       exercised alone.
 * Standard 1 – Stage 3: A missing assertion, a malformed agent id, an
 *                       untrusted asserter, a malformed or stale timestamp,
 *                       invalid scopes, a forbidden assertion on a navigation
 *                       frame, and a missing session principal are all refused
 *                       before a principal is produced.
 *
 * Relay spec 6.2, 6.3, v2 spec 5.2 / 6.2 / 6.3, RTB-32, RTB-D22, XGN-02 §4.2,
 * and `schemas/relay-envelope.v1.json`.
 */
open class RelayPrincipalMapper(
    private val principalIdPrefix: String = DEFAULT_PRINCIPAL_ID_PREFIX,
    private val agentIdPattern: Regex = DEFAULT_AGENT_ID_PATTERN,
    private val clock: ClockPort = object : ClockPort {
        override fun nowMillis(): Long = System.currentTimeMillis()
    },
    private val maxAssertionAgeMillis: Long = DEFAULT_MAX_ASSERTION_AGE_MILLIS,
    private val maxFutureSkewMillis: Long = DEFAULT_MAX_FUTURE_SKEW_MILLIS,
) {

    /**
     * Maps a [RelayPrincipalAssertion] from a request frame to a canonical
     * [Principal].
     *
     * The assertion must name a well-formed agent, must be asserted by the
     * relay, and must carry a fresh RFC 3339 UTC (`Z`) asserted-at timestamp.
     * Scopes are accepted as advisory metadata and are never used to authorize.
     *
     * @return [PrincipalMappingResult.Mapped] or [PrincipalMappingResult.Rejected].
     *   Never throws.
     */
    open fun mapFromAssertion(assertion: RelayPrincipalAssertion?): PrincipalMappingResult {
        if (assertion == null) {
            return reject(
                "The request has no principal assertion",
                PrincipalMappingRejection.MISSING_ASSERTION,
            )
        }

        val agentId = assertion.agentId
        if (agentId.isEmpty() || !agentIdPattern.matches(agentId)) {
            return reject(
                "The principal assertion has a malformed agent identifier",
                PrincipalMappingRejection.MALFORMED_AGENT_ID,
            )
        }

        val assertedBy = assertion.assertedBy
        if (assertedBy != REQUIRED_ASSERTED_BY) {
            return reject(
                "The principal assertion is not asserted by the relay",
                PrincipalMappingRejection.UNTRUSTED_ASSERTER,
            )
        }

        val assertedAtMillis = parseUtcTimestampMillis(assertion.assertedAt)
            ?: return reject(
                "The principal assertion has an invalid asserted-at timestamp",
                PrincipalMappingRejection.MALFORMED_ASSERTED_AT,
            )

        val nowMillis = clock.nowMillis()
        if (nowMillis - assertedAtMillis > maxAssertionAgeMillis) {
            return reject(
                "The principal assertion timestamp has expired",
                PrincipalMappingRejection.MALFORMED_ASSERTED_AT,
            )
        }
        if (assertedAtMillis - nowMillis > maxFutureSkewMillis) {
            return reject(
                "The principal assertion timestamp is too far in the future",
                PrincipalMappingRejection.MALFORMED_ASSERTED_AT,
            )
        }

        if (assertion.scopes.any { it.length > MAX_SCOPE_LENGTH }) {
            return reject(
                "The principal assertion carries an oversized scope",
                PrincipalMappingRejection.MALFORMED_SCOPES,
            )
        }
        if (assertion.scopes.toSet().size != assertion.scopes.size) {
            return reject(
                "The principal assertion carries duplicate scopes",
                PrincipalMappingRejection.MALFORMED_SCOPES,
            )
        }

        // Scopes are advisory only. They are returned so a caller can record
        // them, but they never authorize an operation.
        val scopes = assertion.scopes.toList()

        return PrincipalMappingResult.Mapped(
            principal = Principal(
                id = principalIdPrefix + agentId,
                transport = TransportKind.RELAY,
            ),
            agentId = agentId,
            advisoryScopes = scopes,
        )
    }

    /**
     * Derives the principal for a navigation frame from the phone's own
     * session record.
     *
     * Navigation frames must not carry a principal assertion (RTB-D22). The
     * phone is the authority for who is acting; the agent and the relay
     * supply none of principal, session, request id or timestamps.
     *
     * @param sessionPrincipalId The principal identifier stored on the
     *   session record. It is not taken from the frame.
     * @param assertionIfPresent The assertion that arrived on the frame, if
     *   any. A non-null value is always rejected: navigation frames forbid it.
     * @return [PrincipalMappingResult.Mapped] or [PrincipalMappingResult.Rejected].
     *   Never throws.
     */
    open fun mapFromSession(
        sessionPrincipalId: String?,
        assertionIfPresent: RelayPrincipalAssertion? = null,
    ): PrincipalMappingResult {
        if (assertionIfPresent != null) {
            return reject(
                "The navigation frame carries a principal assertion",
                PrincipalMappingRejection.ASSERTION_FORBIDDEN,
            )
        }

        val id = sessionPrincipalId?.trim().orEmpty()
        if (id.isEmpty() || id.length > MAX_PRINCIPAL_ID_LENGTH) {
            return reject(
                "The session record has no usable principal identifier",
                PrincipalMappingRejection.MISSING_SESSION_PRINCIPAL,
            )
        }

        return PrincipalMappingResult.Mapped(
            principal = Principal(
                id = id,
                transport = TransportKind.RELAY,
            ),
        )
    }

    private fun parseUtcTimestampMillis(raw: String): Long? {
        if (raw.isBlank() || !TIMESTAMP_PATTERN.matches(raw)) return null
        return try {
            Instant.parse(raw).toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun reject(
        reason: String,
        kind: PrincipalMappingRejection,
    ): PrincipalMappingResult.Rejected =
        PrincipalMappingResult.Rejected(reason = reason, kind = kind)

    companion object {
        /**
         * The id prefix used when mapping an agent assertion, matching the
         * example in the Cloudflare relay specification §6.2.
         */
        const val DEFAULT_PRINCIPAL_ID_PREFIX: String = "relay-agent:"

        /** Maximum length of a principal identifier produced or accepted. */
        const val MAX_PRINCIPAL_ID_LENGTH: Int = 160

        /** Maximum length of an individual scope string (`relay-envelope.v1.json`). */
        const val MAX_SCOPE_LENGTH: Int = 64

        /** Maximum age of an assertion (`DV-RTB-RELAY-EXPIRY-S`). */
        const val DEFAULT_MAX_ASSERTION_AGE_MILLIS: Long =
            FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L

        /** Clock skew allowance for assertions slightly ahead of local time (`limits.ts`). */
        const val DEFAULT_MAX_FUTURE_SKEW_MILLIS: Long = 60_000L

        /** The only permitted value of `asserted_by` on a relay assertion. */
        const val REQUIRED_ASSERTED_BY: String = "relay"

        /**
         * Agent identifiers as the relay envelope contract defines them
         * (`^agent_[A-Za-z0-9_-]{1,128}$`).
         */
        val DEFAULT_AGENT_ID_PATTERN: Regex =
            Regex("^agent_[A-Za-z0-9_-]{1,128}$")

        /**
         * RFC 3339 UTC timestamp pattern (`common.v1.json#/$defs/Timestamp`).
         */
        val TIMESTAMP_PATTERN: Regex =
            Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]+)?Z$")
    }
}
