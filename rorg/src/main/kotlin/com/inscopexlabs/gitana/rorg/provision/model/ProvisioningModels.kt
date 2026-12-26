package com.inscopexlabs.gitana.rorg.provision.model

import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.model.TransferGateDecision

/**
 * Non-sensitive Phase 5 models for credential provisioning, gateway-to-credential
 * associations, and ownership verification (`P5.1`–`P5.4`).
 *
 * Security invariant: NO model in this file holds raw GitHub PATs, `kek_v1`,
 * `bootstrapToken`, Cloudflare API tokens, or HMAC control keys.
 */

enum class GatewayCredentialStatus {
    PENDING_TRANSFER,
    ACTIVE,
    VALIDATION_FAILED,
    REVOCATION_PENDING_SYNC,
    REVOKED,
}

enum class ProvisioningErrorKind {
    GATEWAY_NOT_FOUND,
    GATEWAY_NOT_REGISTERED,
    GATEWAY_OWNERSHIP_UNVERIFIED,
    CONTROL_KEY_MISSING,
    INSECURE_TRANSPORT,
    CREDENTIAL_NOT_FOUND,
    CREDENTIAL_NOT_GITHUB_PAT,
    CREDENTIAL_NOT_USABLE,
    RIR006_UNVERIFIED,
    OWNER_ATTESTATION_REQUIRED,
    REPO_CONFIRMATION_REQUIRED,
    REPO_MISMATCH,
    CLASSIC_PAT_REJECTED,
    CREDENTIAL_EXISTS,
    PAT_VALIDATION_FAILED,
    AUTH_INVALID,
    GRANT_REVOKED,
    RATE_LIMITED,
    PAYLOAD_TOO_LARGE,
    NETWORK_ERROR,
    GATEWAY_ERROR,
    UNEXPECTED,
}

data class ProvisioningError(
    val kind: ProvisioningErrorKind,
    val message: String,
    val errorCode: String? = null,
    val httpCode: Int? = null,
    val retryable: Boolean = false,
)

/**
 * Non-sensitive binding `(gatewayId, credentialId) -> canonicalRepoId` (`P1.3` §3.2, `P5.4`).
 *
 * `canonicalRepoId` is immutable once created. A credential association makes a PAT
 * *available* to that gateway only — it NEVER authorizes any task without an explicit
 * Phase 6 task grant.
 */
data class GatewayCredentialAssociation(
    val gatewayId: String,
    val credentialId: String,
    val canonicalRepoId: String,
    val displayName: String,
    val tokenType: String = TOKEN_TYPE_FINE_GRAINED_PAT,
    val expectedPermissions: List<String> = listOf(SCOPE_CONTENTS_READ),
    val credentialVersion: Int = 1,
    val transferId: String,
    val status: GatewayCredentialStatus,
    val probeStatus: String = PROBE_UNVERIFIED,
    val createdAtEpochMs: Long,
    val syncedAtEpochMs: Long? = null,
    val lastValidatedAtEpochMs: Long? = null,
    val expiresAtEpochMs: Long? = null,
    val lastError: String? = null,
    val lastRevokedGrantsCount: Int = 0,
) {
    val isActiveForGrants: Boolean
        get() = status == GatewayCredentialStatus.ACTIVE

    companion object {
        const val TOKEN_TYPE_FINE_GRAINED_PAT = "fine_grained_pat"
        const val SCOPE_CONTENTS_READ = "contents:read"
        const val PROBE_UNVERIFIED = "UNVERIFIED"
        const val PROBE_PASSED = "PASSED_PROBES"
        const val PROBE_AMBIGUOUS_REFUSED = "AMBIGUOUS_REFUSED"
    }
}

/**
 * Non-sensitive credential metadata returned by the gateway `/v1/admin/credentials*` API.
 */
data class RemoteCredentialView(
    val credentialId: String,
    val credentialVersion: Int,
    val canonicalRepoId: String,
    val displayName: String,
    val tokenType: String,
    val expectedPermissions: List<String>,
    val status: String,
    val probeStatus: String,
    val createdAt: String?,
    val updatedAt: String?,
    val lastValidatedAt: String?,
    val expiresAt: String?,
    val revokedGrants: Int = 0,
)

sealed class ProvisioningOutcome {
    data class Succeeded(
        val association: GatewayCredentialAssociation,
        val revokedGrants: Int = 0,
    ) : ProvisioningOutcome()

    data class Blocked(
        val gateDecision: TransferGateDecision?,
        val error: ProvisioningError,
    ) : ProvisioningOutcome()

    data class PendingOfflineSync(
        val association: GatewayCredentialAssociation,
        val error: ProvisioningError,
    ) : ProvisioningOutcome()

    data class Failed(
        val error: ProvisioningError,
        val association: GatewayCredentialAssociation? = null,
    ) : ProvisioningOutcome()
}

data class SyncCredentialsResult(
    val associations: List<GatewayCredentialAssociation>,
    val error: ProvisioningError? = null,
)

sealed class OwnershipVerificationOutcome {
    data class Verified(val registration: GatewayRegistration) : OwnershipVerificationOutcome()
    data class Failed(
        val registration: GatewayRegistration?,
        val error: ProvisioningError,
    ) : OwnershipVerificationOutcome()
}

data class CrossGatewayRevocationSummary(
    val attemptedGateways: Int,
    val revokedCount: Int,
    val pendingSyncCount: Int,
    val failedCount: Int,
)

sealed class DecommissionOutcome {
    data class Removed(
        val gatewayId: String,
        val workerName: String,
        val d1DatabaseName: String,
        val revokedCount: Int,
        val pendingCount: Int,
        val forcedLocalRemoval: Boolean,
    ) : DecommissionOutcome()

    data class PendingRevocations(
        val gatewayId: String,
        val workerName: String,
        val d1DatabaseName: String,
        val revokedCount: Int,
        val pendingCount: Int,
        val failedCount: Int,
    ) : DecommissionOutcome()

    data object NotFound : DecommissionOutcome()
}
