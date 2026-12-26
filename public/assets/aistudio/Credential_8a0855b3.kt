package com.inscopexlabs.gitana.rorg.model

import kotlinx.serialization.Serializable

/**
 * Credential kinds managed by the RORG vault.
 *
 * Only the two kinds required for M1 are modelled:
 *  - GITHUB_FINE_GRAINED_PAT : fine-grained personal access token
 *  - CLOUDFLARE_API_TOKEN     : scoped Cloudflare API token
 */
@Serializable
enum class CredentialKind {
    GITHUB_FINE_GRAINED_PAT,
    CLOUDFLARE_API_TOKEN
}

/**
 * Lifecycle state of a stored credential.
 *
 * ACTIVE            : stored, encrypted, and (for GitHub) passed format checks
 * INVALID           : validation was attempted and failed
 * REVOKED_LOCAL     : deleted from device, marked revoked locally only
 * REVOKED_UPSTREAM  : confirmed revoked at the provider
 */
@Serializable
enum class CredentialStatus {
    ACTIVE,
    INVALID,
    REVOKED_LOCAL,
    REVOKED_UPSTREAM
}

/**
 * Metadata about the read-only probe performed against a credential.
 *
 * RIR-006 records that a GitHub token cannot prove its own scope set,
 * so the probe result is always PARTIAL until the owner accepts the gap.
 */
@Serializable
enum class ProbeStatus {
    NOT_RUN,
    PASSED,
    PARTIAL,
    FAILED
}

/**
 * Non-secret metadata for a stored credential.
 *
 * The secret itself (the token string) is never part of this model; it is
 * held only in encrypted storage and surfaced transiently to validators.
 */
@Serializable
data class CredentialMetadata(
    val id: String,
    val kind: CredentialKind,
    val label: String,
    val repoId: String? = null,
    val status: CredentialStatus = CredentialStatus.ACTIVE,
    val probeStatus: ProbeStatus = ProbeStatus.NOT_RUN,
    val rir006Accepted: Boolean = false,
    val createdAtEpochMs: Long,
    val lastValidatedEpochMs: Long? = null
)