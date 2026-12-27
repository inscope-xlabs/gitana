package com.inscopexlabs.gitana.rorg.provision

import com.inscopexlabs.gitana.rorg.auth.TaskAuthorizationService
import com.inscopexlabs.gitana.rorg.install.client.GatewayBootstrapClient
import com.inscopexlabs.gitana.rorg.install.client.GatewayClientResult
import com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.model.ProvisionedCredentialRef
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.model.CanonicalRepoId
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.TransferGateDecision
import com.inscopexlabs.gitana.rorg.provision.client.GatewayProvisioningClient
import com.inscopexlabs.gitana.rorg.provision.client.ProvisioningClientResult
import com.inscopexlabs.gitana.rorg.provision.model.CrossGatewayRevocationSummary
import com.inscopexlabs.gitana.rorg.provision.model.DecommissionOutcome
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialAssociation
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialStatus
import com.inscopexlabs.gitana.rorg.provision.model.OwnershipVerificationOutcome
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningError
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningErrorKind
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningOutcome
import com.inscopexlabs.gitana.rorg.provision.model.RemoteCredentialView
import com.inscopexlabs.gitana.rorg.provision.model.SyncCredentialsResult
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import java.time.Instant
import java.util.UUID

/**
 * Coordinates Phase 5 credential provisioning, rotation, validation, revocation,
 * metadata reconciliation, and gateway ownership verification (`P5.2`, `P5.3`, `P5.4`).
 *
 * Security invariants:
 *  - Strictly fail-closed `RIR-006` gate (`D-RORG-10`): refuses to read or transfer
 *    any PAT unless [CredentialMetadata.transferGateDecision] returns `ELIGIBLE`.
 *  - Explicit repository confirmation required before transfer; immutable
 *    `canonicalRepoId` binding enforced on both client and gateway.
 *  - Control HMAC keys are read transiently from Keystore and zeroed in `finally`.
 *  - Offline revocations are persisted as `REVOCATION_PENDING_SYNC` so Phase 6
 *    cannot mint new grants against them until synced (`P1.4` §5.4).
 */
class CredentialProvisioningService(
    private val credentialStore: CredentialStore,
    private val registrationStore: GatewayRegistrationStore,
    private val provisioningClient: GatewayProvisioningClient = GatewayProvisioningClient(),
    private val bootstrapClient: GatewayBootstrapClient = GatewayBootstrapClient(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val transferIdProvider: () -> String = { "tx_${UUID.randomUUID().toString().replace("-", "")}" },
    /** Revokes a gateway's task grants and returns how many could not be confirmed. */
    private val revokeGatewayGrants: suspend (String) -> Int = { gatewayId ->
        TaskAuthorizationService(registrationStore).revokeGatewayGrants(gatewayId)
    },
    /** Retries a gateway's queued grant revocations and pauses. */
    private val retryPendingGrants: suspend (String) -> Unit = { gatewayId ->
        TaskAuthorizationService(registrationStore).retryPendingGrantRevocations(gatewayId)
    },
) {
    /** Return only `ACTIVE` associations matching [canonicalRepoId] (usable by Phase 6). */
    suspend fun listEligibleAssociationsForRepo(
        gatewayId: String,
        canonicalRepoId: String,
    ): List<GatewayCredentialAssociation> {
        val canonical = CanonicalRepoId.parse(canonicalRepoId)?.value ?: return emptyList()
        return registrationStore.listAssociations(gatewayId).filter {
            it.canonicalRepoId == canonical && it.isActiveForGrants
        }
    }

    suspend fun listAssociations(gatewayId: String): List<GatewayCredentialAssociation> =
        registrationStore.listAssociations(gatewayId)

    /**
     * Provisions a Vault fine-grained PAT to a registered, ownership-verified gateway (`P1.4` §5.1–§5.3).
     *
     * Idempotent by persisted `transferId` when retrying a `PENDING_TRANSFER` association.
     */
    suspend fun provisionCredential(
        gatewayId: String,
        credentialId: String,
        confirmedCanonicalRepoId: String,
        expectedPermissions: List<String> = listOf(GatewayCredentialAssociation.SCOPE_CONTENTS_READ),
    ): ProvisioningOutcome {
        val gateway = loadVerifiedGateway(gatewayId)
        if (gateway is GatewayLookup.Error) return ProvisioningOutcome.Failed(gateway.error)
        val reg = (gateway as GatewayLookup.Ready).registration

        val meta = credentialStore.getMetadata(credentialId)
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.CREDENTIAL_NOT_FOUND,
                    message = "Selected credential was not found in the Credential Vault.",
                ),
            )

        // Check mandatory fail-closed transfer gate BEFORE reading secret or making network calls.
        val gateError = checkTransferGate(meta)
        if (gateError != null) {
            return ProvisioningOutcome.Blocked(
                gateDecision = gateError.first,
                error = gateError.second,
            )
        }

        val canonical = CanonicalRepoId.parse(confirmedCanonicalRepoId)?.value
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.REPO_CONFIRMATION_REQUIRED,
                    message = "Confirm a valid canonical repository ID (github:owner/repo).",
                ),
            )
        val boundRepo = meta.canonicalRepoId
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.REPO_MISMATCH,
                    message = "Credential has no canonical repository binding.",
                ),
            )
        if (canonical != boundRepo) {
            return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.REPO_MISMATCH,
                    message = "Confirmed repository does not match the credential's immutable binding ($boundRepo).",
                ),
            )
        }

        // Prevent overwriting active associations or reassigning repo bindings.
        val existingAssoc = registrationStore.getAssociation(gatewayId, credentialId)
        if (existingAssoc != null) {
            if (existingAssoc.canonicalRepoId != boundRepo) {
                return ProvisioningOutcome.Failed(
                    ProvisioningError(
                        kind = ProvisioningErrorKind.REPO_MISMATCH,
                        message = "Existing gateway association is bound to a different repository.",
                    ),
                )
            }
            if (existingAssoc.status == GatewayCredentialStatus.ACTIVE) {
                return ProvisioningOutcome.Failed(
                    ProvisioningError(
                        kind = ProvisioningErrorKind.CREDENTIAL_EXISTS,
                        message = "This credential is already active on this gateway. Use replace/rotate instead.",
                    ),
                    association = existingAssoc,
                )
            }
            if (existingAssoc.status == GatewayCredentialStatus.REVOCATION_PENDING_SYNC) {
                return ProvisioningOutcome.Failed(
                    ProvisioningError(
                        kind = ProvisioningErrorKind.GRANT_REVOKED,
                        message = "Revocation sync is still pending for this credential. Sync revocation before reusing.",
                    ),
                    association = existingAssoc,
                )
            }
        }

        val patSecret = credentialStore.readSecret(credentialId)?.takeIf { it.isNotBlank() }
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.CREDENTIAL_NOT_USABLE,
                    message = "Encrypted credential secret is unavailable on device.",
                ),
            )

        val now = clock()
        // Reuse prior transferId when retrying an unfinished PENDING_TRANSFER attempt.
        val transferId = existingAssoc
            ?.takeIf { it.status == GatewayCredentialStatus.PENDING_TRANSFER }
            ?.transferId
            ?: transferIdProvider()

        val pendingAssoc = GatewayCredentialAssociation(
            gatewayId = gatewayId,
            credentialId = credentialId,
            canonicalRepoId = boundRepo,
            displayName = meta.label,
            tokenType = meta.tokenType,
            expectedPermissions = expectedPermissions.ifEmpty {
                listOf(GatewayCredentialAssociation.SCOPE_CONTENTS_READ)
            },
            credentialVersion = existingAssoc?.credentialVersion ?: 1,
            transferId = transferId,
            status = GatewayCredentialStatus.PENDING_TRANSFER,
            probeStatus = GatewayCredentialAssociation.PROBE_UNVERIFIED,
            createdAtEpochMs = existingAssoc?.createdAtEpochMs ?: now,
            expiresAtEpochMs = meta.expiresAtEpochMs,
        )
        registrationStore.saveAssociation(pendingAssoc)

        val controlKey = registrationStore.readControlKey(reg.gatewayId, reg.controlKeyId)
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.CONTROL_KEY_MISSING,
                    message = "Gateway control signing key is missing from Android Keystore.",
                ),
                association = pendingAssoc,
            )

        val result = try {
            provisioningClient.provisionCredential(
                baseUrl = reg.baseUrl,
                controlKeyId = reg.controlKeyId,
                controlKeyBytes = controlKey,
                credentialId = credentialId,
                canonicalRepoId = boundRepo,
                displayName = meta.label,
                tokenType = meta.tokenType,
                patValue = patSecret,
                expectedPermissions = pendingAssoc.expectedPermissions,
                expiresAtIso = meta.expiresAtEpochMs?.let { Instant.ofEpochMilli(it).toString() },
                transferId = transferId,
            )
        } finally {
            controlKey.fill(0)
        }

        return when (result) {
            is ProvisioningClientResult.Success -> {
                val synced = mergeRemoteView(
                    existing = pendingAssoc,
                    remote = result.value,
                    nowEpochMs = clock(),
                )
                registrationStore.saveAssociation(synced)
                refreshGatewayCredentialSummary(reg.gatewayId)
                ProvisioningOutcome.Succeeded(synced)
            }
            is ProvisioningClientResult.Failure -> {
                val failedStatus = when (result.error.kind) {
                    ProvisioningErrorKind.PAT_VALIDATION_FAILED,
                    ProvisioningErrorKind.CLASSIC_PAT_REJECTED,
                    -> GatewayCredentialStatus.VALIDATION_FAILED
                    else -> GatewayCredentialStatus.PENDING_TRANSFER
                }
                val updated = pendingAssoc.copy(
                    status = failedStatus,
                    lastError = result.error.message,
                )
                registrationStore.saveAssociation(updated)
                ProvisioningOutcome.Failed(result.error, association = updated)
            }
        }
    }

    /**
     * Replaces/rotates an existing gateway credential (`PUT /v1/admin/credentials/{targetCredentialId}`).
     * Increments `credentialVersion` on the gateway and revokes grants bound to older versions.
     * Leaves the existing association untouched if pre-conditions or remote validation fail.
     */
    suspend fun replaceCredential(
        gatewayId: String,
        targetCredentialId: String,
        replacementCredentialId: String,
        confirmedCanonicalRepoId: String,
        expectedPermissions: List<String> = listOf(GatewayCredentialAssociation.SCOPE_CONTENTS_READ),
    ): ProvisioningOutcome {
        val gateway = loadVerifiedGateway(gatewayId)
        if (gateway is GatewayLookup.Error) return ProvisioningOutcome.Failed(gateway.error)
        val reg = (gateway as GatewayLookup.Ready).registration

        val targetAssoc = registrationStore.getAssociation(gatewayId, targetCredentialId)
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.CREDENTIAL_NOT_FOUND,
                    message = "Target gateway credential association was not found.",
                ),
            )
        if (targetAssoc.status == GatewayCredentialStatus.REVOCATION_PENDING_SYNC ||
            targetAssoc.status == GatewayCredentialStatus.REVOKED
        ) {
            return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.GRANT_REVOKED,
                    message = "Cannot replace a revoked or pending-revocation credential.",
                ),
                association = targetAssoc,
            )
        }

        val meta = credentialStore.getMetadata(replacementCredentialId)
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.CREDENTIAL_NOT_FOUND,
                    message = "Replacement credential was not found in the Credential Vault.",
                ),
            )

        val gateError = checkTransferGate(meta)
        if (gateError != null) {
            return ProvisioningOutcome.Blocked(
                gateDecision = gateError.first,
                error = gateError.second,
            )
        }

        val canonical = CanonicalRepoId.parse(confirmedCanonicalRepoId)?.value
        if (canonical != targetAssoc.canonicalRepoId || meta.canonicalRepoId != targetAssoc.canonicalRepoId) {
            return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.REPO_MISMATCH,
                    message = "Replacement PAT must match the target credential's immutable repository (${targetAssoc.canonicalRepoId}).",
                ),
                association = targetAssoc,
            )
        }

        val patSecret = credentialStore.readSecret(replacementCredentialId)?.takeIf { it.isNotBlank() }
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.CREDENTIAL_NOT_USABLE,
                    message = "Encrypted replacement secret is unavailable on device.",
                ),
                association = targetAssoc,
            )

        val controlKey = registrationStore.readControlKey(reg.gatewayId, reg.controlKeyId)
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.CONTROL_KEY_MISSING,
                    message = "Gateway control signing key is missing from Android Keystore.",
                ),
                association = targetAssoc,
            )

        val transferId = transferIdProvider()
        val result = try {
            provisioningClient.replaceCredential(
                baseUrl = reg.baseUrl,
                controlKeyId = reg.controlKeyId,
                controlKeyBytes = controlKey,
                credentialId = targetCredentialId,
                canonicalRepoId = targetAssoc.canonicalRepoId,
                displayName = meta.label,
                tokenType = meta.tokenType,
                patValue = patSecret,
                expectedPermissions = expectedPermissions.ifEmpty { targetAssoc.expectedPermissions },
                expiresAtIso = meta.expiresAtEpochMs?.let { Instant.ofEpochMilli(it).toString() },
                transferId = transferId,
            )
        } finally {
            controlKey.fill(0)
        }

        return when (result) {
            is ProvisioningClientResult.Success -> {
                val updated = mergeRemoteView(
                    existing = targetAssoc.copy(transferId = transferId),
                    remote = result.value,
                    nowEpochMs = clock(),
                )
                registrationStore.saveAssociation(updated)
                registrationStore.revokeLocalGrantsForCredential(
                    gatewayId = reg.gatewayId,
                    credentialId = targetCredentialId,
                    onlyBelowVersion = updated.credentialVersion,
                )
                refreshGatewayCredentialSummary(reg.gatewayId)
                ProvisioningOutcome.Succeeded(updated, revokedGrants = result.value.revokedGrants)
            }
            is ProvisioningClientResult.Failure -> {
                // Keep old association version/status active on failed replacement.
                ProvisioningOutcome.Failed(result.error, association = targetAssoc)
            }
        }
    }

    /** Re-runs gateway-side validation (`POST /v1/admin/credentials/{id}/validate`). */
    suspend fun validateRemoteCredential(
        gatewayId: String,
        credentialId: String,
    ): ProvisioningOutcome {
        val gateway = loadVerifiedGateway(gatewayId)
        if (gateway is GatewayLookup.Error) return ProvisioningOutcome.Failed(gateway.error)
        val reg = (gateway as GatewayLookup.Ready).registration

        val assoc = registrationStore.getAssociation(gatewayId, credentialId)
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.CREDENTIAL_NOT_FOUND,
                    message = "Gateway credential association not found.",
                ),
            )

        val controlKey = registrationStore.readControlKey(reg.gatewayId, reg.controlKeyId)
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.CONTROL_KEY_MISSING,
                    message = "Gateway control signing key is missing from Android Keystore.",
                ),
                association = assoc,
            )

        val result = try {
            provisioningClient.validateCredential(
                baseUrl = reg.baseUrl,
                controlKeyId = reg.controlKeyId,
                controlKeyBytes = controlKey,
                credentialId = credentialId,
            )
        } finally {
            controlKey.fill(0)
        }

        return when (result) {
            is ProvisioningClientResult.Success -> {
                val updated = mergeRemoteView(assoc, result.value, clock())
                registrationStore.saveAssociation(updated)
                refreshGatewayCredentialSummary(gatewayId)
                ProvisioningOutcome.Succeeded(updated)
            }
            is ProvisioningClientResult.Failure -> {
                val updated = if (result.error.kind == ProvisioningErrorKind.PAT_VALIDATION_FAILED) {
                    assoc.copy(
                        status = GatewayCredentialStatus.VALIDATION_FAILED,
                        lastValidatedAtEpochMs = clock(),
                        lastError = result.error.message,
                    ).also {
                        registrationStore.saveAssociation(it)
                        registrationStore.revokeLocalGrantsForCredential(gatewayId, assoc.credentialId)
                        refreshGatewayCredentialSummary(gatewayId)
                    }
                } else {
                    assoc
                }
                ProvisioningOutcome.Failed(result.error, association = updated)
            }
        }
    }

    /**
     * Revokes a credential on the gateway (`POST /v1/admin/credentials/{id}/revoke`).
     *
     * Per `P1.4` §5.4: if the gateway is unreachable or returns a retryable error,
     * marks the local association `REVOCATION_PENDING_SYNC` so new grants are blocked
     * and the UI prompts the operator to retry when online.
     */
    suspend fun revokeCredential(
        gatewayId: String,
        credentialId: String,
    ): ProvisioningOutcome {
        val reg = registrationStore.getRegistration(gatewayId)
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.GATEWAY_NOT_FOUND,
                    message = "Gateway registration not found.",
                ),
            )
        val assoc = registrationStore.getAssociation(gatewayId, credentialId)
            ?: return ProvisioningOutcome.Failed(
                ProvisioningError(
                    kind = ProvisioningErrorKind.CREDENTIAL_NOT_FOUND,
                    message = "Gateway credential association not found.",
                ),
            )

        val controlKey = registrationStore.readControlKey(reg.gatewayId, reg.controlKeyId)
            ?: return markPendingRevocationSync(
                assoc,
                ProvisioningError(
                    kind = ProvisioningErrorKind.CONTROL_KEY_MISSING,
                    message = "Gateway control signing key missing; marked REVOCATION_PENDING_SYNC locally.",
                ),
            )

        val result = try {
            provisioningClient.revokeCredential(
                baseUrl = reg.baseUrl,
                controlKeyId = reg.controlKeyId,
                controlKeyBytes = controlKey,
                credentialId = credentialId,
            )
        } finally {
            controlKey.fill(0)
        }

        return when (result) {
            is ProvisioningClientResult.Success -> {
                val updated = mergeRemoteView(assoc, result.value, clock()).copy(
                    status = GatewayCredentialStatus.REVOKED,
                    lastError = null,
                )
                registrationStore.saveAssociation(updated)
                registrationStore.revokeLocalGrantsForCredential(gatewayId, credentialId)
                refreshGatewayCredentialSummary(gatewayId)
                ProvisioningOutcome.Succeeded(updated, revokedGrants = result.value.revokedGrants)
            }
            is ProvisioningClientResult.Failure -> {
                if (result.error.retryable || result.error.kind == ProvisioningErrorKind.NETWORK_ERROR) {
                    markPendingRevocationSync(assoc, result.error)
                } else {
                    ProvisioningOutcome.Failed(result.error, association = assoc)
                }
            }
        }
    }

    /** Retries revocation sync for every `REVOCATION_PENDING_SYNC` credential on [gatewayId]. */
    suspend fun retryPendingRevocations(gatewayId: String): List<ProvisioningOutcome> {
        retryPendingGrants(gatewayId)
        val pending = registrationStore.listAssociations(gatewayId)
            .filter { it.status == GatewayCredentialStatus.REVOCATION_PENDING_SYNC }
        return pending.map { revokeCredential(gatewayId, it.credentialId) }
    }

    /** Retries pending revocations across all registered gateways (`Issue 11`). */
    suspend fun retryAllPendingRevocations(): List<ProvisioningOutcome> =
        registrationStore.listRegistrations().flatMap { reg -> retryPendingRevocations(reg.gatewayId) }

    /**
     * Revokes [credentialId] on every registered gateway that holds a non-revoked association
     * before a Vault local-revoke or delete completes (`Issue 6`).
     */
    suspend fun revokeCredentialAcrossGateways(credentialId: String): CrossGatewayRevocationSummary {
        var attempted = 0
        var revoked = 0
        var pending = 0
        var failed = 0
        for (reg in registrationStore.listRegistrations()) {
            val assoc = registrationStore.getAssociation(reg.gatewayId, credentialId) ?: continue
            if (assoc.status == GatewayCredentialStatus.REVOKED) continue
            attempted++
            when (revokeCredential(reg.gatewayId, credentialId)) {
                is ProvisioningOutcome.Succeeded -> revoked++
                is ProvisioningOutcome.PendingOfflineSync -> pending++
                is ProvisioningOutcome.Failed -> {
                    // The local secret is about to go: keep a record so this revocation is retried.
                    markPendingRevocationSync(
                        assoc,
                        ProvisioningError(
                            kind = ProvisioningErrorKind.UNEXPECTED,
                            message = "Gateway rejected the revocation; marked REVOCATION_PENDING_SYNC.",
                        ),
                    )
                    failed++
                }
                else -> failed++
            }
        }
        return CrossGatewayRevocationSummary(
            attemptedGateways = attempted,
            revokedCount = revoked,
            pendingSyncCount = pending,
            failedCount = failed,
        )
    }

    /**
     * Revoke-first local gateway removal (`Issue 7`).
     *
     * Attempts to revoke every non-`REVOKED` credential on [gatewayId] before deleting
     * its HMAC control key and registration record. If any revocation fails/stays offline
     * and [forceLocalRemoval] is `false`, preserves local records so the owner can retry
     * or explicitly force local removal after reviewing the warning.
     */
    suspend fun decommissionGateway(
        gatewayId: String,
        forceLocalRemoval: Boolean = false,
    ): DecommissionOutcome {
        val reg = registrationStore.getRegistration(gatewayId) ?: return DecommissionOutcome.NotFound
        val activeAssocs = registrationStore.listAssociations(gatewayId)
            .filter { it.status != GatewayCredentialStatus.REVOKED }

        var revokedCount = 0
        // Grants first: public-repository grants have no credential whose revocation would end them.
        var pendingCount = revokeGatewayGrants(gatewayId)
        var failedCount = 0
        for (assoc in activeAssocs) {
            when (revokeCredential(gatewayId, assoc.credentialId)) {
                is ProvisioningOutcome.Succeeded -> revokedCount++
                is ProvisioningOutcome.PendingOfflineSync -> pendingCount++
                else -> failedCount++
            }
        }

        if ((pendingCount > 0 || failedCount > 0) && !forceLocalRemoval) {
            return DecommissionOutcome.PendingRevocations(
                gatewayId = reg.gatewayId,
                workerName = reg.workerName,
                d1DatabaseName = reg.d1DatabaseName,
                revokedCount = revokedCount,
                pendingCount = pendingCount,
                failedCount = failedCount,
            )
        }

        registrationStore.deleteRegistration(reg.gatewayId)
        return DecommissionOutcome.Removed(
            gatewayId = reg.gatewayId,
            workerName = reg.workerName,
            d1DatabaseName = reg.d1DatabaseName,
            revokedCount = revokedCount,
            pendingCount = pendingCount + failedCount,
            forcedLocalRemoval = forceLocalRemoval && (pendingCount > 0 || failedCount > 0),
        )
    }

    /**
     * Reconciles local non-sensitive association records against `GET /v1/admin/credentials`.
     * Preserves local `REVOCATION_PENDING_SYNC` markers so offline revocations are never lost.
     */
    suspend fun syncCredentialsFromGateway(gatewayId: String): SyncCredentialsResult {
        val gateway = loadVerifiedGateway(gatewayId)
        if (gateway is GatewayLookup.Error) {
            return SyncCredentialsResult(
                associations = registrationStore.listAssociations(gatewayId),
                error = gateway.error,
            )
        }
        val reg = (gateway as GatewayLookup.Ready).registration
        val controlKey = registrationStore.readControlKey(reg.gatewayId, reg.controlKeyId)
            ?: return SyncCredentialsResult(
                associations = registrationStore.listAssociations(gatewayId),
                error = ProvisioningError(
                    kind = ProvisioningErrorKind.CONTROL_KEY_MISSING,
                    message = "Gateway control signing key is missing from Android Keystore.",
                ),
            )

        val remoteRes = try {
            provisioningClient.listCredentials(reg.baseUrl, reg.controlKeyId, controlKey)
        } finally {
            controlKey.fill(0)
        }

        if (remoteRes is ProvisioningClientResult.Failure) {
            return SyncCredentialsResult(
                associations = registrationStore.listAssociations(gatewayId),
                error = remoteRes.error,
            )
        }

        val now = clock()
        val remoteList = (remoteRes as ProvisioningClientResult.Success).value
        for (remote in remoteList) {
            val local = registrationStore.getAssociation(gatewayId, remote.credentialId)
            val merged = if (local != null) {
                val keepPendingRevoke = local.status == GatewayCredentialStatus.REVOCATION_PENDING_SYNC &&
                    !remote.status.equals("REVOKED", ignoreCase = true)
                val updated = mergeRemoteView(local, remote, now)
                if (keepPendingRevoke) {
                    updated.copy(status = GatewayCredentialStatus.REVOCATION_PENDING_SYNC)
                } else {
                    updated
                }
            } else {
                GatewayCredentialAssociation(
                    gatewayId = gatewayId,
                    credentialId = remote.credentialId,
                    canonicalRepoId = remote.canonicalRepoId,
                    displayName = remote.displayName.ifEmpty { remote.credentialId },
                    tokenType = remote.tokenType,
                    expectedPermissions = remote.expectedPermissions.ifEmpty {
                        listOf(GatewayCredentialAssociation.SCOPE_CONTENTS_READ)
                    },
                    credentialVersion = remote.credentialVersion,
                    transferId = "synced_${remote.credentialId}_v${remote.credentialVersion}",
                    status = mapRemoteStatus(remote.status),
                    probeStatus = remote.probeStatus,
                    createdAtEpochMs = parseIsoOrDefault(remote.createdAt, now),
                    syncedAtEpochMs = now,
                    lastValidatedAtEpochMs = remote.lastValidatedAt?.let { parseIsoOrDefault(it, now) },
                    expiresAtEpochMs = remote.expiresAt?.let { parseIsoOrDefault(it, now) },
                )
            }
            registrationStore.saveAssociation(merged)
        }
        refreshGatewayCredentialSummary(gatewayId)
        return SyncCredentialsResult(associations = registrationStore.listAssociations(gatewayId))
    }

    /**
     * Verifies gateway ownership and contract compliance via `/v1/health` and signed
     * `/v1/admin/identity` (`P5.3`, `P1.4` §4.2).
     */
    suspend fun verifyGatewayOwnership(gatewayId: String): OwnershipVerificationOutcome {
        val reg = registrationStore.getRegistration(gatewayId)
            ?: return OwnershipVerificationOutcome.Failed(
                registration = null,
                error = ProvisioningError(
                    kind = ProvisioningErrorKind.GATEWAY_NOT_FOUND,
                    message = "Gateway registration not found.",
                ),
            )
        val health = bootstrapClient.checkHealth(reg.baseUrl)
        if (health is GatewayClientResult.Failure) {
            val updated = reg.copy(status = GatewayStatus.UNREACHABLE)
            registrationStore.saveRegistration(updated)
            return OwnershipVerificationOutcome.Failed(
                registration = updated,
                error = ProvisioningError(
                    kind = ProvisioningErrorKind.NETWORK_ERROR,
                    message = health.message,
                    httpCode = health.httpCode,
                    retryable = health.retryable,
                ),
            )
        }
        val controlKey = registrationStore.readControlKey(reg.gatewayId, reg.controlKeyId)
            ?: return OwnershipVerificationOutcome.Failed(
                registration = reg.copy(status = GatewayStatus.ERROR).also {
                    registrationStore.saveRegistration(it)
                },
                error = ProvisioningError(
                    kind = ProvisioningErrorKind.CONTROL_KEY_MISSING,
                    message = "Gateway control signing key is missing from Android Keystore.",
                ),
            )
        val identity = try {
            bootstrapClient.verifyIdentity(reg.baseUrl, reg.controlKeyId, controlKey)
        } finally {
            controlKey.fill(0)
        }
        return when (identity) {
            is GatewayClientResult.Failure -> {
                val updated = reg.copy(
                    status = if (identity.kind.name == "NETWORK_ERROR") {
                        GatewayStatus.UNREACHABLE
                    } else {
                        GatewayStatus.ERROR
                    },
                )
                registrationStore.saveRegistration(updated)
                OwnershipVerificationOutcome.Failed(
                    registration = updated,
                    error = ProvisioningError(
                        kind = ProvisioningErrorKind.GATEWAY_OWNERSHIP_UNVERIFIED,
                        message = identity.message,
                        httpCode = identity.httpCode,
                        retryable = identity.retryable,
                    ),
                )
            }
            is GatewayClientResult.Success -> {
                val id = identity.value
                val expectedHash = InstallationSecretsGenerator.sha256Hex(reg.cloudflareAccountId)
                val valid = InstallationSecretsGenerator.constantTimeEquals(id.gatewayId, reg.gatewayId) &&
                    InstallationSecretsGenerator.constantTimeEquals(id.controlKeyId, reg.controlKeyId) &&
                    id.cloudflareAccountHash != null &&
                    InstallationSecretsGenerator.constantTimeEquals(id.cloudflareAccountHash, reg.cloudflareAccountHash) &&
                    InstallationSecretsGenerator.constantTimeEquals(id.cloudflareAccountHash, expectedHash) &&
                    !id.snapshotsSupported &&
                    id.readOnly
                if (!valid) {
                    val updated = reg.copy(status = GatewayStatus.ERROR, ownershipVerified = false)
                    registrationStore.saveRegistration(updated)
                    OwnershipVerificationOutcome.Failed(
                        registration = updated,
                        error = ProvisioningError(
                            kind = ProvisioningErrorKind.GATEWAY_OWNERSHIP_UNVERIFIED,
                            message = "Signed gateway identity failed ownership or v1 read-only contract check.",
                        ),
                    )
                } else {
                    val updated = reg.copy(
                        status = GatewayStatus.REGISTERED,
                        ownershipVerified = true,
                        gatewayVersion = id.apiVersion,
                        snapshotsSupported = false,
                        lastVerifiedAtEpochMs = clock(),
                    )
                    registrationStore.saveRegistration(updated)
                    OwnershipVerificationOutcome.Verified(updated)
                }
            }
        }
    }

    private suspend fun markPendingRevocationSync(
        assoc: GatewayCredentialAssociation,
        error: ProvisioningError,
    ): ProvisioningOutcome.PendingOfflineSync {
        val updated = assoc.copy(
            status = GatewayCredentialStatus.REVOCATION_PENDING_SYNC,
            lastError = error.message,
        )
        registrationStore.saveAssociation(updated)
        registrationStore.markGrantsPendingForCredential(assoc.gatewayId, assoc.credentialId)
        refreshGatewayCredentialSummary(assoc.gatewayId)
        return ProvisioningOutcome.PendingOfflineSync(updated, error)
    }

    private suspend fun refreshGatewayCredentialSummary(gatewayId: String) {
        val reg = registrationStore.getRegistration(gatewayId) ?: return
        val assocs = registrationStore.listAssociations(gatewayId)
        val refs = assocs.map {
            ProvisionedCredentialRef(
                credentialId = it.credentialId,
                canonicalRepoId = it.canonicalRepoId,
                status = it.status.name,
                syncedAtEpochMs = it.syncedAtEpochMs ?: it.createdAtEpochMs,
            )
        }
        registrationStore.saveRegistration(reg.copy(provisionedCredentials = refs))
    }

    private fun mergeRemoteView(
        existing: GatewayCredentialAssociation,
        remote: RemoteCredentialView,
        nowEpochMs: Long,
    ): GatewayCredentialAssociation = existing.copy(
        displayName = remote.displayName.ifEmpty { existing.displayName },
        expectedPermissions = remote.expectedPermissions.ifEmpty { existing.expectedPermissions },
        credentialVersion = remote.credentialVersion,
        status = mapRemoteStatus(remote.status),
        probeStatus = remote.probeStatus,
        syncedAtEpochMs = nowEpochMs,
        lastValidatedAtEpochMs = remote.lastValidatedAt?.let { parseIsoOrDefault(it, nowEpochMs) }
            ?: existing.lastValidatedAtEpochMs,
        expiresAtEpochMs = remote.expiresAt?.let { parseIsoOrDefault(it, nowEpochMs) }
            ?: existing.expiresAtEpochMs,
        lastError = null,
        lastRevokedGrantsCount = remote.revokedGrants,
    )

    private fun mapRemoteStatus(raw: String): GatewayCredentialStatus =
        when (raw.uppercase()) {
            "ACTIVE" -> GatewayCredentialStatus.ACTIVE
            "REVOKED" -> GatewayCredentialStatus.REVOKED
            "VALIDATION_FAILED" -> GatewayCredentialStatus.VALIDATION_FAILED
            else -> GatewayCredentialStatus.VALIDATION_FAILED
        }

    private fun checkTransferGate(meta: CredentialMetadata): Pair<TransferGateDecision, ProvisioningError>? =
        when (val decision = meta.transferGateDecision(clock())) {
            TransferGateDecision.ELIGIBLE -> null
            TransferGateDecision.BLOCKED_NOT_GITHUB_PAT -> decision to ProvisioningError(
                kind = ProvisioningErrorKind.CREDENTIAL_NOT_GITHUB_PAT,
                message = "Only GitHub fine-grained PATs may be provisioned to a gateway.",
            )
            TransferGateDecision.BLOCKED_STATUS -> decision to ProvisioningError(
                kind = ProvisioningErrorKind.CREDENTIAL_NOT_USABLE,
                message = "Credential status (${meta.effectiveStatus(clock())}) cannot be transferred.",
            )
            TransferGateDecision.BLOCKED_RIR006_UNVERIFIED -> decision to ProvisioningError(
                kind = ProvisioningErrorKind.RIR006_UNVERIFIED,
                message = "Live PAT transfer is blocked fail-closed until RIR-006 real-token write probes and repo-scope checks pass.",
            )
            TransferGateDecision.BLOCKED_OWNER_ATTESTATION_REQUIRED -> decision to ProvisioningError(
                kind = ProvisioningErrorKind.OWNER_ATTESTATION_REQUIRED,
                message = "Owner acknowledgement of RIR-006 probe limits is required before transfer.",
            )
        }

    private suspend fun loadVerifiedGateway(gatewayId: String): GatewayLookup {
        val reg = registrationStore.getRegistration(gatewayId)
            ?: return GatewayLookup.Error(
                ProvisioningError(
                    kind = ProvisioningErrorKind.GATEWAY_NOT_FOUND,
                    message = "Gateway registration not found.",
                ),
            )
        if (reg.status != GatewayStatus.REGISTERED) {
            return GatewayLookup.Error(
                ProvisioningError(
                    kind = ProvisioningErrorKind.GATEWAY_NOT_REGISTERED,
                    message = "Gateway must be REGISTERED before provisioning credentials (current: ${reg.status}).",
                ),
            )
        }
        if (!reg.ownershipVerified) {
            return GatewayLookup.Error(
                ProvisioningError(
                    kind = ProvisioningErrorKind.GATEWAY_OWNERSHIP_UNVERIFIED,
                    message = "Gateway account ownership must be verified before provisioning credentials.",
                ),
            )
        }
        return GatewayLookup.Ready(reg)
    }

    private fun parseIsoOrDefault(iso: String?, fallback: Long): Long =
        if (iso.isNullOrBlank()) fallback else runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(fallback)

    private sealed class GatewayLookup {
        data class Ready(val registration: GatewayRegistration) : GatewayLookup()
        data class Error(val error: ProvisioningError) : GatewayLookup()
    }
}
