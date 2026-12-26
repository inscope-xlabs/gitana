package com.inscopexlabs.gitana.rorg.model

/**
 * Structured result of validating a credential.
 *
 * Validation has two independent layers:
 *   1. Local format / shape checks (offline).
 *   2. Remote probe against the provider (online).
 *
 * RIR-006: the remote probe for a GitHub fine-grained PAT can never prove
 * read-only scope, because GitHub exposes no endpoint that returns the token's
 * own permission set. The probe therefore returns [ProbeStatus.PARTIAL] and
 * transfers remain fail-closed until real-token write probes & repo-scope
 * checks pass and the owner accepts the remaining gap.
 */
sealed class ValidationResult {

    /** Validation passed (with optional resolved non-secret metadata). */
    data class Valid(
        val probeStatus: ProbeStatus,
        val rir006Gap: Boolean = false,
        val canonicalRepoId: String? = null,
        val githubAccountLogin: String? = null,
        val expiresAtEpochMs: Long? = null,
        val detectedScopes: List<String> = emptyList(),
    ) : ValidationResult()

    /** Local format checks failed; no network call was attempted. */
    data class FormatError(val reason: FormatErrorReason) : ValidationResult()

    /** Remote probe failed. */
    data class RemoteError(
        val kind: RemoteErrorKind,
        val httpCode: Int? = null,
        val detail: String? = null,
    ) : ValidationResult()
}

enum class FormatErrorReason {
    EMPTY,
    CLASSIC_PAT_REJECTED,
    PAT_PREFIX_INVALID,
    PAT_TOO_SHORT,
    REPO_ID_MALFORMED,
    CLOUDFLARE_TOKEN_EMPTY,
    DISPLAY_NAME_TOO_LONG,
    REPO_MISMATCH_IMMUTABLE,
}

enum class RemoteErrorKind {
    NETWORK,
    UNAUTHORIZED,
    FORBIDDEN,
    NOT_FOUND,
    RATE_LIMITED,
    REPO_MISMATCH,
    WRITE_CAPABLE_DETECTED,
    AMBIGUOUS_PROBE_RESPONSE,
    UNEXPECTED,
}
