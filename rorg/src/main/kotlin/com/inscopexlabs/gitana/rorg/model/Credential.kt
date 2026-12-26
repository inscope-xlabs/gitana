package com.inscopexlabs.gitana.rorg.model

import java.util.concurrent.TimeUnit

/**
 * Credential kinds managed by the RORG vault.
 *
 *  - [GITHUB_FINE_GRAINED_PAT] : repository-specific fine-grained GitHub PAT (`D-RORG-02`)
 *  - [CLOUDFLARE_API_TOKEN]    : scoped Cloudflare API token (`D-RORG-06`)
 */
enum class CredentialKind {
    GITHUB_FINE_GRAINED_PAT,
    CLOUDFLARE_API_TOKEN,
}

/**
 * Lifecycle state of a stored credential (aligned with P1.3 §2.1).
 *
 * ACTIVE             : stored, encrypted, and last validation passed
 * PENDING_VALIDATION : saved metadata awaiting remote validation
 * INVALID            : validation was attempted and failed
 * EXPIRING_SOON      : active credential expiring within [CredentialMetadata.EXPIRING_SOON_WINDOW_MS]
 * EXPIRED            : credential expiry timestamp has elapsed
 * REPLACED           : rotated to a newer credential (`replacedById` points to successor)
 * REVOKED_LOCAL      : secret deleted from device, marked revoked locally only (`RIR-011`)
 * REVOKED_UPSTREAM   : confirmed revoked at the provider
 */
enum class CredentialStatus {
    ACTIVE,
    PENDING_VALIDATION,
    INVALID,
    EXPIRING_SOON,
    EXPIRED,
    REPLACED,
    REVOKED_LOCAL,
    REVOKED_UPSTREAM,
}

/**
 * Metadata about the read-only probe performed against a credential.
 *
 * `RIR-006`: GitHub provides no endpoint that returns a fine-grained PAT's own
 * permission grant. Reachability probes therefore return [PARTIAL] until
 * real-token non-mutating write probes and repo-scope checks pass and the
 * owner accepts the documented limits.
 */
enum class ProbeStatus {
    NOT_RUN,
    PASSED,
    PARTIAL,
    FAILED,
    FAILED_WRITE_CAPABLE,
    AMBIGUOUS_REFUSED,
}

/**
 * Fail-closed transfer gate decision for a GitHub PAT (`D-RORG-10`, `ADD-RORG-001` §4).
 */
enum class TransferGateDecision {
    ELIGIBLE,
    BLOCKED_NOT_GITHUB_PAT,
    BLOCKED_STATUS,
    BLOCKED_RIR006_UNVERIFIED,
    BLOCKED_OWNER_ATTESTATION_REQUIRED,
}

/**
 * Selection outcome when resolving a credential for a canonical repository (P1.3 §5.3).
 */
sealed class CredentialSelectionResult {
    data class Selected(val metadata: CredentialMetadata) : CredentialSelectionResult()
    data class NoneFound(val canonicalRepoId: String) : CredentialSelectionResult()
    data class Ambiguous(
        val canonicalRepoId: String,
        val candidates: List<CredentialMetadata>,
    ) : CredentialSelectionResult()
    data class RepoMismatch(
        val requestedRepoId: String,
        val credentialRepoId: String?,
    ) : CredentialSelectionResult()
    data class NotActive(val metadata: CredentialMetadata) : CredentialSelectionResult()
}

/**
 * Non-secret metadata for a stored credential.
 *
 * The secret token value is NEVER stored in this class, NEVER logged, and
 * NEVER included in `toString()`. It lives strictly in encrypted Keystore-backed
 * storage under `noBackupFilesDir/rorg_vault`.
 */
data class CredentialMetadata(
    val id: String,
    val kind: CredentialKind,
    val label: String,
    val repoId: String? = null,
    val status: CredentialStatus = CredentialStatus.ACTIVE,
    val probeStatus: ProbeStatus = ProbeStatus.NOT_RUN,
    val rir006Accepted: Boolean = false,
    val createdAtEpochMs: Long,
    val lastValidatedEpochMs: Long? = null,
    val provider: String = when (kind) {
        CredentialKind.GITHUB_FINE_GRAINED_PAT -> CanonicalRepoId.PROVIDER_GITHUB
        CredentialKind.CLOUDFLARE_API_TOKEN -> PROVIDER_CLOUDFLARE
    },
    val canonicalRepoId: String? = repoId?.let { CanonicalRepoId.parse(it)?.value },
    val tokenType: String = when (kind) {
        CredentialKind.GITHUB_FINE_GRAINED_PAT -> TOKEN_TYPE_FINE_GRAINED_PAT
        CredentialKind.CLOUDFLARE_API_TOKEN -> TOKEN_TYPE_CLOUDFLARE_API_TOKEN
    },
    val githubAccountLogin: String? = null,
    val permissionScope: List<String> = when (kind) {
        CredentialKind.GITHUB_FINE_GRAINED_PAT -> listOf(SCOPE_CONTENTS_READ)
        CredentialKind.CLOUDFLARE_API_TOKEN -> emptyList()
    },
    val expiresAtEpochMs: Long? = null,
    val replacedById: String? = null,
    val replacesId: String? = null,
    val rir006ProbesVerified: Boolean = false,
) {
    /**
     * Effective lifecycle status considering [expiresAtEpochMs] relative to [nowEpochMs].
     * Terminal states ([REVOKED_LOCAL], [REVOKED_UPSTREAM], [REPLACED], [INVALID]) are preserved.
     */
    fun effectiveStatus(nowEpochMs: Long = System.currentTimeMillis()): CredentialStatus {
        if (status != CredentialStatus.ACTIVE && status != CredentialStatus.EXPIRING_SOON) {
            return status
        }
        val expiry = expiresAtEpochMs ?: return status
        return when {
            nowEpochMs >= expiry -> CredentialStatus.EXPIRED
            expiry - nowEpochMs <= EXPIRING_SOON_WINDOW_MS -> CredentialStatus.EXPIRING_SOON
            else -> CredentialStatus.ACTIVE
        }
    }

    /** True if this credential can still be selected for repository operations. */
    fun isUsable(nowEpochMs: Long = System.currentTimeMillis()): Boolean =
        when (effectiveStatus(nowEpochMs)) {
            CredentialStatus.ACTIVE, CredentialStatus.EXPIRING_SOON -> true
            else -> false
        }

    /**
     * Evaluate the mandatory fail-closed transfer gate (`D-RORG-10`, `RIR-006`).
     *
     * Live PAT transfer stays blocked until:
     *  1. The credential is a usable GitHub fine-grained PAT.
     *  2. Real-token non-mutating write probes & repo-scope checks pass (`rir006ProbesVerified`).
     *  3. The owner has explicitly accepted the stated probe limits (`rir006Accepted`).
     */
    fun transferGateDecision(nowEpochMs: Long = System.currentTimeMillis()): TransferGateDecision {
        if (kind != CredentialKind.GITHUB_FINE_GRAINED_PAT) {
            return TransferGateDecision.BLOCKED_NOT_GITHUB_PAT
        }
        if (!isUsable(nowEpochMs)) {
            return TransferGateDecision.BLOCKED_STATUS
        }
        if (!rir006ProbesVerified) {
            return TransferGateDecision.BLOCKED_RIR006_UNVERIFIED
        }
        if (!rir006Accepted) {
            return TransferGateDecision.BLOCKED_OWNER_ATTESTATION_REQUIRED
        }
        return TransferGateDecision.ELIGIBLE
    }

    companion object {
        const val MAX_LABEL_LENGTH = 64
        const val PROVIDER_CLOUDFLARE = "cloudflare"
        const val TOKEN_TYPE_FINE_GRAINED_PAT = "fine_grained_pat"
        const val TOKEN_TYPE_CLOUDFLARE_API_TOKEN = "api_token"
        const val SCOPE_CONTENTS_READ = "contents:read"
        const val MASKED_DISPLAY_VALUE = "••••••••••••••••"
        val EXPIRING_SOON_WINDOW_MS: Long = TimeUnit.DAYS.toMillis(14)
    }
}
