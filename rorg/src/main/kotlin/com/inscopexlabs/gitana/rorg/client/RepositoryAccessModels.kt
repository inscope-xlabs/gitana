package com.inscopexlabs.gitana.rorg.client

/**
 * Phase 7 common repository-access models (`P7.1`–`P7.3`).
 *
 * These types form the consumer-facing contract for Build Branch, GitBridge, and future
 * modules. They intentionally expose **no** PAT material, no control keys, and no RORG
 * internal storage details.
 */

/**
 * How a consuming module asks RORG for task-scoped repository access.
 */
data class RepositoryAccessRequest(
    /** Stable task identity supplied by the consuming module. */
    val taskId: String,
    /** Canonical repository identity in `provider:owner/name` or `github:owner/name` form. */
    val canonicalRepoId: String,
    /** `public` or `private`. Public repos use unauthenticated GitHub access by default. */
    val visibility: String,
    /** Exact base commit SHA (40 lowercase hex). Required for immutable pinning. */
    val baseSha: String,
    /** Permitted path prefixes (canonical, repository-relative). Empty = refuse. */
    val allowedPaths: List<String>,
    /** Optional preferred gateway id. When null, succeeds only if exactly one verified gateway exists. */
    val gatewayId: String? = null,
    /** Optional branch or tag reference for documentation in the handoff. */
    val ref: String? = null,
    /**
     * Credential selection:
     * - `"none"` — public repositories only
     * - `"inherit"` — single matching active credential on the gateway (private)
     * - `"explicit:<credentialId>"` — named credential
     */
    val credentialSelection: String = if (visibility.equals("public", ignoreCase = true)) "none" else "inherit",
    /** `"direct"` (bearer grant token) or `"link"` (Class-B short-lived link). */
    val routeMode: String = "direct",
    /** TTL in seconds; clamped to route-mode maxima by the authorization service. */
    val ttlSeconds: Int? = null,
)

/**
 * Non-sensitive description of a registered gateway for discovery UIs.
 */
data class GatewaySummary(
    val gatewayId: String,
    val baseUrl: String,
    val status: String,
    val ownershipVerified: Boolean,
    val displayName: String? = null,
)

/**
 * Access instructions safe to place in an agent handoff.
 *
 * **Never** contains a GitHub PAT. The [grantToken] / [linkBaseUrl] fields are short-lived
 * RORG credentials and must be delivered through a protected channel (clipboard marked
 * sensitive, or connector-mediated delivery). Callers must not log them.
 */
data class RepositoryAccessInstructions(
    val taskId: String,
    val grantId: String,
    val gatewayId: String,
    val gatewayBaseUrl: String,
    val canonicalRepoId: String,
    val repositoryUrl: String,
    val ref: String?,
    val baseSha: String,
    val allowedPaths: List<String>,
    val routeMode: String,
    val expiresAtIso: String,
    /** Present only for `direct` route mode. One-time / short-lived. */
    val grantToken: String? = null,
    /** Present only for `link` route mode. */
    val linkBaseUrl: String? = null,
    /** Human-readable retrieval guidance for the agent handoff. */
    val retrievalGuidance: String,
    /** Primary API paths the agent may call. */
    val primaryEndpoints: List<String>,
) {
    override fun toString(): String =
        "RepositoryAccessInstructions(taskId=$taskId, grantId=$grantId, gatewayId=$gatewayId, " +
            "routeMode=$routeMode, grantToken=<REDACTED>, linkBaseUrl=<REDACTED>)"
}

/**
 * Outcome of a repository-access authorization attempt.
 */
sealed class RepositoryAccessOutcome {
    data class Authorized(val instructions: RepositoryAccessInstructions) : RepositoryAccessOutcome()

    data class Unavailable(
        val reason: AccessFailureReason,
        val message: String,
        val retryable: Boolean = false,
    ) : RepositoryAccessOutcome()
}

enum class AccessFailureReason {
    NO_GATEWAY,
    GATEWAY_AMBIGUOUS,
    GATEWAY_NOT_VERIFIED,
    INVALID_REQUEST,
    NO_CREDENTIAL,
    CREDENTIAL_EXPIRED,
    CREDENTIAL_AMBIGUOUS,
    GRANT_REJECTED,
    NETWORK,
    RATE_LIMITED,
    INSECURE_TRANSPORT,
    UNEXPECTED,
}

/**
 * Module-neutral configuration a task may carry for RORG-backed reads.
 * Stored as plain strings so Build Branch domain models stay free of RORG types.
 */
data class TaskRepositoryAccessConfig(
    val enabled: Boolean = false,
    val gatewayId: String? = null,
    val visibility: String = "public",
    val credentialSelection: String = "none",
    val allowedPaths: List<String> = emptyList(),
    val routeMode: String = "direct",
    val ttlSeconds: Int? = null,
)
