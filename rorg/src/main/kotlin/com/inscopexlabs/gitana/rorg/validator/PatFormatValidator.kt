package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.CanonicalRepoId
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.FormatErrorReason
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.ValidationResult

/**
 * Offline format validation for GitHub fine-grained personal access tokens,
 * Cloudflare API tokens, repository identifiers, and display labels.
 *
 * Performs no network I/O so invalid input is rejected before any remote call.
 *
 * GitHub token prefix reference (`D-RORG-02`):
 *   github_pat_  -> fine-grained PAT   (ACCEPTED for remote validation)
 *   ghp_         -> classic PAT        (REJECTED)
 *   gho_         -> OAuth              (REJECTED)
 *   ghu_         -> user-to-server     (REJECTED)
 *   ghs_         -> server-to-server   (REJECTED)
 *   ghr_         -> refresh            (REJECTED)
 */
object PatFormatValidator {

    private const val FINE_GRAINED_PREFIX = "github_pat_"
    private const val FINE_GRAINED_MIN_LEN = 22 + FINE_GRAINED_PREFIX.length

    private val CLASSIC_PREFIXES = listOf("ghp_", "gho_", "ghu_", "ghs_", "ghr_")

    /** Validate a GitHub fine-grained PAT. */
    fun validateGitHubPat(raw: String): ValidationResult {
        val token = raw.trim()

        if (token.isEmpty()) {
            return ValidationResult.FormatError(FormatErrorReason.EMPTY)
        }

        if (CLASSIC_PREFIXES.any { token.startsWith(it) }) {
            return ValidationResult.FormatError(FormatErrorReason.CLASSIC_PAT_REJECTED)
        }

        if (!token.startsWith(FINE_GRAINED_PREFIX)) {
            return ValidationResult.FormatError(FormatErrorReason.PAT_PREFIX_INVALID)
        }

        if (token.length < FINE_GRAINED_MIN_LEN) {
            return ValidationResult.FormatError(FormatErrorReason.PAT_TOO_SHORT)
        }

        if (token.any { it.isWhitespace() || it.code < 0x20 }) {
            return ValidationResult.FormatError(FormatErrorReason.PAT_PREFIX_INVALID)
        }

        return ValidationResult.Valid(
            probeStatus = ProbeStatus.NOT_RUN,
            rir006Gap = false,
        )
    }

    /**
     * Validate an `owner/repo` or `github:owner/repo` identifier using
     * [CanonicalRepoId.parse].
     */
    fun validateRepoId(raw: String?): ValidationResult {
        val canonical = CanonicalRepoId.parse(raw)
            ?: return ValidationResult.FormatError(FormatErrorReason.REPO_ID_MALFORMED)
        return ValidationResult.Valid(
            probeStatus = ProbeStatus.NOT_RUN,
            rir006Gap = false,
            canonicalRepoId = canonical.value,
        )
    }

    /**
     * Validate a Cloudflare API token.
     *
     * Cloudflare tokens have no stable public prefix, so emptiness and
     * whitespace/control chars are checked offline. Scope correctness is the
     * owner's responsibility (`RIR-011`).
     */
    fun validateCloudflareToken(raw: String): ValidationResult {
        val token = raw.trim()
        if (token.isEmpty() || token.any { it.isWhitespace() || it.code < 0x20 }) {
            return ValidationResult.FormatError(FormatErrorReason.CLOUDFLARE_TOKEN_EMPTY)
        }
        return ValidationResult.Valid(
            probeStatus = ProbeStatus.NOT_RUN,
            rir006Gap = false,
        )
    }

    /** Validate an optional credential display label (max 64 chars per P1.3 §2.1). */
    fun validateDisplayName(label: String): ValidationResult {
        if (label.trim().length > CredentialMetadata.MAX_LABEL_LENGTH) {
            return ValidationResult.FormatError(FormatErrorReason.DISPLAY_NAME_TOO_LONG)
        }
        return ValidationResult.Valid(
            probeStatus = ProbeStatus.NOT_RUN,
            rir006Gap = false,
        )
    }
}
