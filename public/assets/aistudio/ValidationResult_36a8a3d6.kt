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
 * own permission set. The probe therefore returns PARTIAL and the owner must
 * accept the gap before any transfer operation is unblocked.
 */
sealed class ValidationResult {

    /** Everything passed and the credential is usable. */
    data class Valid(
        val probeStatus: ProbeStatus,
        val rir006Gap: Boolean = false
    ) : ValidationResult()

    /** Local format checks failed; no network call was attempted. */
    data class FormatError(val reason: FormatErrorReason) : ValidationResult()

    /** Remote probe failed. */
    data class RemoteError(
        val kind: RemoteErrorKind,
        val httpCode: Int? = null
    ) : ValidationResult()
}

enum class FormatErrorReason {
    EMPTY,
    CLASSIC_PAT_REJECTED,
    PAT_PREFIX_INVALID,
    PAT_TOO_SHORT,
    REPO_ID_MALFORMED,
    CLOUDFLARE_TOKEN_EMPTY
}

enum class RemoteErrorKind {
    NETWORK,
    UNAUTHORIZED,
    FORBIDDEN,
    NOT_FOUND,
    RATE_LIMITED,
    UNEXPECTED
}