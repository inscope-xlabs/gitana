package com.inscopexlabs.gitana.rorg.install.model

/**
 * Installation and provisioning domain models for RORG Phase 4 (P4.4).
 *
 * Aligns with `P1.4` §3 (8-step idempotent state machine), `P1.4` §6
 * (`GatewayRegistration` non-sensitive record), and `RIR-006` / `RIR-011`.
 *
 * Security invariant: NO model in this file stores `kek_v1`, `bootstrapToken`,
 * Cloudflare API tokens, or GitHub PATs.
 */

enum class InstallationStep(val order: Int) {
    CONNECT_ACCOUNT(1),
    CHECK_PREREQUISITES(2),
    GENERATE_SECRETS(3),
    DEPLOY_RESOURCES(4),
    REGISTER_GATEWAY(5),
    VERIFY_INSTALLATION(6),
    OPTIONAL_PAT_PROVISION(7),
    COMPLETE(8),
}

enum class GatewayStatus {
    REGISTERED,
    UNREACHABLE,
    ERROR,
    DECOMMISSIONED,
}

enum class InstallationErrorKind {
    CREDENTIAL_MISSING,
    CREDENTIAL_REVOKED_OR_INVALID,
    INVALID_CONFIG,
    BUNDLE_MISSING,
    CLOUDFLARE_UNAUTHORIZED,
    CLOUDFLARE_FORBIDDEN,
    CLOUDFLARE_RATE_LIMITED,
    CLOUDFLARE_API_ERROR,
    PREREQUISITE_FAILED,
    WORKER_NAME_TAKEN,
    NETWORK_ERROR,
    INSECURE_TRANSPORT,
    REGISTRATION_REJECTED,
    REGISTRATION_SIGNATURE_INVALID,
    OWNERSHIP_MISMATCH,
    HEALTH_CHECK_FAILED,
    UNEXPECTED,
}

data class InstallationError(
    val kind: InstallationErrorKind,
    val step: InstallationStep,
    val message: String,
    val httpCode: Int? = null,
    val retryable: Boolean = false,
)

data class CloudflareAccountInfo(
    val accountId: String,
    val accountName: String,
    val workersSubdomain: String? = null,
) {
    val accountIdHash: String
        get() = com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator.sha256Hex(accountId)
}

data class PrerequisiteCheckResult(
    val accountId: String,
    val workersSubdomain: String,
    val workerName: String,
    val d1DatabaseName: String,
    val workerAlreadyExists: Boolean,
)

data class InstallationConfig(
    val cloudflareCredentialId: String,
    val displayName: String,
    val workerName: String,
    val d1DatabaseName: String = DEFAULT_D1_DATABASE_NAME,
    val selectedAccountId: String? = null,
    val clientLabel: String = DEFAULT_CLIENT_LABEL,
    val selectedPatCredentialIds: List<String> = emptyList(),
    val confirmedPatRepos: Map<String, String> = emptyMap(),
) {
    companion object {
        const val DEFAULT_WORKER_NAME = "rorg-gateway"
        const val DEFAULT_D1_DATABASE_NAME = "rorg-state"
        const val DEFAULT_CLIENT_LABEL = "Gitana Android"
        const val HOSTING_PROVIDER_CLOUDFLARE = "cloudflare_workers"

        private val WORKER_NAME_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

        fun isValidWorkerName(name: String): Boolean = WORKER_NAME_REGEX.matches(name)
        fun isValidD1Name(name: String): Boolean = WORKER_NAME_REGEX.matches(name)
    }
}

data class ProvisionedCredentialRef(
    val credentialId: String,
    val canonicalRepoId: String,
    val status: String,
    val syncedAtEpochMs: Long,
)

/**
 * Non-sensitive persisted record of a deployed and verified RORG gateway (`P1.4` §6).
 *
 * The gateway's HMAC control key is stored separately inside the Android Keystore
 * store under an isolated alias; `kek_v1` and `bootstrapToken` are NEVER persisted.
 */
data class GatewayRegistration(
    val gatewayId: String,
    val displayName: String,
    val baseUrl: String,
    val hostingProvider: String = InstallationConfig.HOSTING_PROVIDER_CLOUDFLARE,
    val cloudflareAccountId: String,
    val cloudflareAccountHash: String,
    val cloudflareCredentialId: String?,
    val workerName: String,
    val d1DatabaseId: String,
    val d1DatabaseName: String,
    val controlKeyId: String,
    val gatewayVersion: String,
    val status: GatewayStatus,
    val ownershipVerified: Boolean,
    val snapshotsSupported: Boolean,
    val provisionedCredentials: List<ProvisionedCredentialRef> = emptyList(),
    val registeredAtEpochMs: Long,
    val lastVerifiedAtEpochMs: Long,
)

/**
 * Non-sensitive checkpoint of an in-progress or failed installation attempt so
 * retries resume safely with the same `installationAttemptId` (`P1.4` §3) without
 * minting duplicate gateways or storing `kek_v1` / `bootstrapToken` on disk.
 */
data class InstallationAttempt(
    val installationAttemptId: String,
    val config: InstallationConfig,
    val lastCompletedStep: InstallationStep? = null,
    val failedStep: InstallationStep? = null,
    val error: InstallationError? = null,
    val accountId: String? = null,
    val workersSubdomain: String? = null,
    val gatewayId: String? = null,
    val controlKeyId: String? = null,
    val d1DatabaseId: String? = null,
    val workerUrl: String? = null,
    val migrationApplied: Boolean = false,
    val workerUploaded: Boolean = false,
    val secretsUploaded: Boolean = false,
    val registered: Boolean = false,
    val patProvisionSkippedReason: String? = null,
    val startedAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

data class GatewayIdentityInfo(
    val gatewayId: String,
    val apiVersion: String,
    val cloudflareAccountHash: String?,
    val keyVersion: String,
    val controlKeyId: String,
    val readOnly: Boolean,
    val snapshotsSupported: Boolean,
    val routes: List<String>,
    val serverTime: String,
)

data class GatewayHealthInfo(
    val status: String,
    val apiVersion: String,
    val snapshotsSupported: Boolean,
)

data class InstallPatProvisionOutcome(
    val credentialId: String,
    val status: String,
    val message: String,
)

sealed class InstallationOutcome {
    data class Succeeded(
        val registration: GatewayRegistration,
        val attemptId: String,
        val patProvisionSkippedReason: String,
        val patProvisionOutcomes: List<InstallPatProvisionOutcome> = emptyList(),
        val codeOnlyRedeploy: Boolean = false,
    ) : InstallationOutcome()

    data class Failed(
        val attempt: InstallationAttempt,
        val error: InstallationError,
    ) : InstallationOutcome()
}
