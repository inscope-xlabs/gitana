package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.FormatErrorReason
import com.inscopexlabs.gitana.rorg.model.ValidationResult

/**
 * Offline format validation for GitHub fine-grained personal access tokens
 * and Cloudflare API tokens.
 *
 * This class performs no network I/O. It exists so that obviously bad input
 * is rejected before any remote probe is attempted.
 *
 * GitHub token prefix reference:
 *   github_pat_  -> fine-grained PAT   (ACCEPTED)
 *   ghp_         -> classic PAT        (REJECTED for RORG)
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

        // Format checks passed; remote probe is still required.
        return ValidationResult.Valid(
            probeStatus = com.inscopexlabs.gitana.rorg.model.ProbeStatus.NOT_RUN,
            rir006Gap = false
        )
    }

    /** Validate an owner/repo identifier. */
    fun validateRepoId(raw: String?): ValidationResult {
        if (raw.isNullOrBlank()) {
            return ValidationResult.FormatError(FormatErrorReason.REPO_ID_MALFORMED)
        }
        val parts = raw.trim().split("/")
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return ValidationResult.FormatError(FormatErrorReason.REPO_ID_MALFORMED)
        }
        return ValidationResult.Valid(
            probeStatus = com.inscopexlabs.gitana.rorg.model.ProbeStatus.NOT_RUN,
            rir006Gap = false
        )
    }

    /**
     * Validate a Cloudflare API token.
     *
     * Cloudflare tokens have no stable public prefix, so only emptiness is
     * checked offline. Scope correctness is the owner's responsibility
     * (see RIR-011 in strings.xml).
     */
    fun validateCloudflareToken(raw: String): ValidationResult {
        val token = raw.trim()
        if (token.isEmpty()) {
            return ValidationResult.FormatError(FormatErrorReason.CLOUDFLARE_TOKEN_EMPTY)
        }
        return ValidationResult.Valid(
            probeStatus = com.inscopexlabs.gitana.rorg.model.ProbeStatus.NOT_RUN,
            rir006Gap = false
        )
    }
}