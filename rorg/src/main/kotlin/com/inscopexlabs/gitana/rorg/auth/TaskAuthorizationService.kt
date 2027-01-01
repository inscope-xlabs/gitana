package com.inscopexlabs.gitana.rorg.auth

import com.inscopexlabs.gitana.rorg.auth.client.GatewayGrantClient
import com.inscopexlabs.gitana.rorg.auth.client.GrantClientResult
import com.inscopexlabs.gitana.rorg.auth.client.GrantValidationResult
import com.inscopexlabs.gitana.rorg.auth.model.CredentialResolutionResult
import com.inscopexlabs.gitana.rorg.auth.model.CredentialSelection
import com.inscopexlabs.gitana.rorg.auth.model.GatewaySelectionResult
import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import com.inscopexlabs.gitana.rorg.auth.model.GrantStatus
import com.inscopexlabs.gitana.rorg.auth.model.GrantVisibility
import com.inscopexlabs.gitana.rorg.auth.model.IssuedGrantSecret
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthError
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthErrorKind
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthOutcome
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantBatchResult
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRequest
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.model.CanonicalRepoId
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialStatus
import kotlinx.coroutines.CancellationException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Phase 6 Task Authorization Service (`P6.1`, `P6.3`, `P6.4`).
 *
 * Enforces:
 * - No `agentIdentity` binding (`D-RORG-07`).
 * - Read-only permissions strictly (`["read"]`).
 * - Explicit gateway selection or unambiguous single verified gateway fallback.
 * - Explicit or unambiguous inherited credential selection (`P1.3` §5.3); public
 *   repositories use anonymous `mode = "none"`.
 * - Strict `baseSha` (40-hex lowercase), canonical `allowedPaths`, and `routeMode` TTL
 *   limits (`<= 86_400 s` for `link`, `<= 86_400 s` for `direct`, `D-RORG-12`).
 * - Complete grant lifecycle (validate, suspend, resume, revoke, bulk task lifecycle,
 *   offline `revocationPendingSync` retry, and zero-secret metadata persistence).
 * - Transient control-key reads always zeroed in `finally`.
 */
open class TaskAuthorizationService(
    private val gatewayStore: GatewayRegistrationStore,
    private val grantClient: GatewayGrantClient = GatewayGrantClient(),
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        private val SHA_REGEX = Regex("^[0-9a-f]{40}$")
        private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,128}$")
        private val SAFE_REF_FORBIDDEN = Regex("%2f|%5c|%2e|%00", RegexOption.IGNORE_CASE)
        private const val MAX_PATH_BYTES = 1024
        private const val MAX_PATH_SEGMENTS = 32
    }

    /**
     * Selects the target gateway for a task (`P6.1`):
     * - If [preferredGatewayId] is provided, requires that exact verified gateway.
     * - If omitted, succeeds only when **exactly one** verified gateway is registered.
     */
    open suspend fun selectGateway(preferredGatewayId: String? = null): GatewaySelectionResult {
        val all = gatewayStore.listRegistrations()
        if (!preferredGatewayId.isNullOrBlank()) {
            val match = all.firstOrNull { it.gatewayId == preferredGatewayId }
                ?: return GatewaySelectionResult.Failed(
                    TaskAuthError(
                        kind = TaskAuthErrorKind.GATEWAY_NOT_FOUND,
                        message = "Requested gateway is not registered on this device.",
                    ),
                )
            if (match.status != GatewayStatus.REGISTERED || !match.ownershipVerified) {
                return GatewaySelectionResult.Failed(
                    TaskAuthError(
                        kind = TaskAuthErrorKind.GATEWAY_NOT_VERIFIED,
                        message = "Requested gateway has not passed ownership verification.",
                    ),
                )
            }
            return GatewaySelectionResult.Selected(match)
        }

        val verified = all.filter { it.status == GatewayStatus.REGISTERED && it.ownershipVerified }
        return when (verified.size) {
            0 -> GatewaySelectionResult.Failed(
                TaskAuthError(
                    kind = TaskAuthErrorKind.GATEWAY_NOT_FOUND,
                    message = "No verified RORG gateway is registered on this device.",
                ),
            )
            1 -> GatewaySelectionResult.Selected(verified.first())
            else -> GatewaySelectionResult.Failed(
                TaskAuthError(
                    kind = TaskAuthErrorKind.GATEWAY_AMBIGUOUS,
                    message = "Multiple verified gateways are registered; select a gateway explicitly.",
                ),
            )
        }
    }

    /**
     * Resolves credential eligibility and inheritance on [gatewayId] (`P6.3`, `P1.3` §5.3).
     * Never silently chooses between multiple eligible credentials.
     */
    open suspend fun resolveCredentialSelection(
        gatewayId: String,
        canonicalRepoId: String,
        visibility: GrantVisibility,
        selection: CredentialSelection,
    ): CredentialResolutionResult {
        val nowMs = clockEpochMs()
        val parsedRepo = CanonicalRepoId.parse(canonicalRepoId)
            ?: return CredentialResolutionResult.Failed(
                TaskAuthError(
                    kind = TaskAuthErrorKind.INVALID_REQUEST,
                    message = "Invalid canonical repository identifier.",
                ),
            )

        if (visibility == GrantVisibility.PUBLIC) {
            if (selection !is CredentialSelection.None) {
                return CredentialResolutionResult.Failed(
                    TaskAuthError(
                        kind = TaskAuthErrorKind.INVALID_REQUEST,
                        message = "Public repositories use unauthenticated access (no credential).",
                    ),
                )
            }
            return CredentialResolutionResult.NonePublic
        }

        val associations = gatewayStore.listAssociations(gatewayId)
        return when (selection) {
            is CredentialSelection.None -> CredentialResolutionResult.Failed(
                TaskAuthError(
                    kind = TaskAuthErrorKind.INVALID_REQUEST,
                    message = "Private repositories require explicit or inherited credential selection.",
                ),
            )
            is CredentialSelection.Explicit -> {
                if (!SAFE_ID_REGEX.matches(selection.credentialId)) {
                    return CredentialResolutionResult.Failed(
                        TaskAuthError(
                            kind = TaskAuthErrorKind.INVALID_REQUEST,
                            message = "Invalid credential identifier format.",
                        ),
                    )
                }
                val assoc = associations.firstOrNull { it.credentialId == selection.credentialId }
                    ?: return CredentialResolutionResult.Failed(
                        TaskAuthError(
                            kind = TaskAuthErrorKind.NO_ELIGIBLE_CREDENTIAL,
                            message = "Selected credential is not provisioned on this gateway.",
                        ),
                    )
                if (assoc.canonicalRepoId != parsedRepo.value) {
                    return CredentialResolutionResult.Failed(
                        TaskAuthError(
                            kind = TaskAuthErrorKind.REPO_MISMATCH,
                            message = "Selected credential is bound to a different repository.",
                        ),
                    )
                }
                if (assoc.status != GatewayCredentialStatus.ACTIVE) {
                    return CredentialResolutionResult.Failed(
                        TaskAuthError(
                            kind = TaskAuthErrorKind.NO_ELIGIBLE_CREDENTIAL,
                            message = "Selected credential is not active on this gateway.",
                        ),
                    )
                }
                if (assoc.expiresAtEpochMs != null && nowMs >= assoc.expiresAtEpochMs) {
                    return CredentialResolutionResult.Failed(
                        TaskAuthError(
                            kind = TaskAuthErrorKind.CREDENTIAL_EXPIRED,
                            message = "Selected credential has expired.",
                        ),
                    )
                }
                CredentialResolutionResult.Resolved(
                    credentialId = assoc.credentialId,
                    credentialVersion = assoc.credentialVersion,
                )
            }
            is CredentialSelection.Inherit -> {
                val eligible = associations.filter { assoc ->
                    assoc.canonicalRepoId == parsedRepo.value &&
                        assoc.status == GatewayCredentialStatus.ACTIVE &&
                        (assoc.expiresAtEpochMs == null || nowMs < assoc.expiresAtEpochMs)
                }
                when (eligible.size) {
                    0 -> CredentialResolutionResult.Failed(
                        TaskAuthError(
                            kind = TaskAuthErrorKind.NO_ELIGIBLE_CREDENTIAL,
                            message = "No active unexpired credential is provisioned for this repository on the gateway.",
                        ),
                    )
                    1 -> CredentialResolutionResult.Resolved(
                        credentialId = eligible.first().credentialId,
                        credentialVersion = eligible.first().credentialVersion,
                    )
                    else -> CredentialResolutionResult.Failed(
                        TaskAuthError(
                            kind = TaskAuthErrorKind.CREDENTIAL_AMBIGUOUS,
                            message = "Multiple active credentials match this repository; specify credentialId explicitly.",
                        ),
                    )
                }
            }
        }
    }

    /**
     * Validates inputs, resolves gateway + credential selection, mints the task grant on
     * the gateway, persists non-sensitive grant metadata locally, and returns the
     * one-time [IssuedGrantSecret] (`P6.1`–`P6.4`).
     */
    open suspend fun authorizeTask(request: TaskGrantRequest): TaskAuthOutcome<IssuedGrantSecret> {
        val validationError = validateRequest(request)
        if (validationError != null) return TaskAuthOutcome.Failed(validationError)

        val parsedRepo = CanonicalRepoId.parse(request.canonicalRepoId)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.INVALID_REQUEST, "Invalid canonical repository identifier."),
            )
        val normalizedPaths = normalizeAllowedPaths(request.allowedPaths)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.PATH_FORBIDDEN, "allowedPaths contains an invalid or forbidden path."),
            )

        val gateway = when (val gSel = selectGateway(request.gatewayId)) {
            is GatewaySelectionResult.Selected -> gSel.registration
            is GatewaySelectionResult.Failed -> return TaskAuthOutcome.Failed(gSel.error)
        }

        val resolvedSelection = when (
            val cSel = resolveCredentialSelection(
                gatewayId = gateway.gatewayId,
                canonicalRepoId = parsedRepo.value,
                visibility = request.visibility,
                selection = request.credentialSelection,
            )
        ) {
            is CredentialResolutionResult.NonePublic -> CredentialSelection.None
            is CredentialResolutionResult.Resolved -> CredentialSelection.Explicit(cSel.credentialId)
            is CredentialResolutionResult.Failed -> return TaskAuthOutcome.Failed(cSel.error)
        }

        val normalizedRequest = request.copy(
            canonicalRepoId = parsedRepo.value,
            gatewayId = gateway.gatewayId,
            credentialSelection = resolvedSelection,
            allowedPaths = normalizedPaths,
            permissions = listOf(TaskGrantRequest.READ_PERMISSION),
        )

        val controlKey = readControlKeyOrError(gateway)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(
                    kind = TaskAuthErrorKind.CONTROL_KEY_MISSING,
                    message = "Gateway control key is unavailable in local secure storage.",
                ),
            )
        return try {
            when (
                val res = grantClient.createGrant(
                    baseUrl = gateway.baseUrl,
                    controlKeyId = gateway.controlKeyId,
                    controlKeyBytes = controlKey,
                    request = normalizedRequest,
                )
            ) {
                is GrantClientResult.Success -> {
                    val saved = gatewayStore.saveGrant(res.value.record)
                    TaskAuthOutcome.Succeeded(
                        IssuedGrantSecret(
                            record = saved,
                            grantToken = res.value.grantToken,
                            linkBaseUrl = res.value.linkBaseUrl,
                        ),
                    )
                }
                is GrantClientResult.Failure -> TaskAuthOutcome.Failed(res.error)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TaskAuthOutcome.Failed(
                TaskAuthError(
                    kind = TaskAuthErrorKind.UNEXPECTED,
                    message = e.message ?: "Unexpected failure while creating task grant.",
                ),
            )
        } finally {
            controlKey.fill(0)
        }
    }

    /** Calls `POST /v1/admin/grants/{grantId}/validate` and updates stored metadata. */
    open suspend fun validateGrant(grantId: String): TaskAuthOutcome<GrantValidationResult> {
        val local = gatewayStore.getGrant(grantId)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.GRANT_NOT_FOUND, "Grant not found in local store."),
            )
        val gateway = gatewayStore.getRegistration(local.gatewayId)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.GATEWAY_NOT_FOUND, "Gateway for grant is not registered."),
            )
        val controlKey = readControlKeyOrError(gateway)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.CONTROL_KEY_MISSING, "Gateway control key missing."),
            )
        return try {
            when (
                val res = grantClient.validateGrant(
                    baseUrl = gateway.baseUrl,
                    controlKeyId = gateway.controlKeyId,
                    controlKeyBytes = controlKey,
                    grantId = grantId,
                )
            ) {
                is GrantClientResult.Success -> {
                    val preservedPending = local.revocationPendingSync &&
                        res.value.record.status != GrantStatus.REVOKED
                    val merged = res.value.record.copy(
                        status = if (preservedPending) GrantStatus.REVOKED else res.value.record.status,
                        revocationPendingSync = preservedPending,
                        suspensionPendingSync = !preservedPending && local.suspensionPendingSync &&
                            res.value.record.status == GrantStatus.ACTIVE,
                    )
                    gatewayStore.saveGrant(merged)
                    TaskAuthOutcome.Succeeded(
                        GrantValidationResult(
                            record = merged,
                            valid = res.value.valid && !preservedPending,
                        ),
                    )
                }
                is GrantClientResult.Failure -> TaskAuthOutcome.Failed(res.error)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.UNEXPECTED, e.message ?: "Unexpected validation error."),
            )
        } finally {
            controlKey.fill(0)
        }
    }

    /** Suspends an active grant (`ACTIVE -> SUSPENDED`). */
    open suspend fun suspendGrant(grantId: String): TaskAuthOutcome<TaskGrantRecord> =
        executeLifecycleAction(grantId, LifecycleAction.SUSPEND)

    /** Resumes a suspended grant (`SUSPENDED -> ACTIVE`) if still valid on gateway. */
    open suspend fun resumeGrant(grantId: String): TaskAuthOutcome<TaskGrantRecord> =
        executeLifecycleAction(grantId, LifecycleAction.RESUME)

    /**
     * Permanently revokes a grant (`P6.4`). On transient network failure, marks local
     * metadata `REVOKED` with `revocationPendingSync = true` so callers know to retry.
     */
    open suspend fun revokeGrant(grantId: String): TaskAuthOutcome<TaskGrantRecord> {
        val local = gatewayStore.getGrant(grantId)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.GRANT_NOT_FOUND, "Grant not found in local store."),
            )
        val gateway = gatewayStore.getRegistration(local.gatewayId)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.GATEWAY_NOT_FOUND, "Gateway for grant is not registered."),
            )
        val controlKey = readControlKeyOrError(gateway)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.CONTROL_KEY_MISSING, "Gateway control key missing."),
            )
        return try {
            when (
                val res = grantClient.revokeGrant(
                    baseUrl = gateway.baseUrl,
                    controlKeyId = gateway.controlKeyId,
                    controlKeyBytes = controlKey,
                    grantId = grantId,
                )
            ) {
                is GrantClientResult.Success -> {
                    val saved = gatewayStore.saveGrant(
                        res.value.copy(revocationPendingSync = false, suspensionPendingSync = false, lastError = null),
                    )
                    TaskAuthOutcome.Succeeded(saved)
                }
                is GrantClientResult.Failure -> {
                    if (res.error.kind == TaskAuthErrorKind.GRANT_NOT_FOUND) {
                        // The gateway holds no such grant, so there is nothing left to revoke.
                        TaskAuthOutcome.Succeeded(
                            gatewayStore.saveGrant(
                                local.copy(
                                    status = GrantStatus.REVOKED,
                                    revocationPendingSync = false,
                                    suspensionPendingSync = false,
                                ),
                            ),
                        )
                    } else {
                        // Anything short of a confirmation is retried, whatever the gateway called it.
                        queueRevocation(local, res.error)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            queueRevocation(
                local,
                TaskAuthError(TaskAuthErrorKind.UNEXPECTED, e.message ?: "Unexpected revoke failure."),
            )
        } finally {
            controlKey.fill(0)
        }
    }

    private suspend fun queueRevocation(
        local: TaskGrantRecord,
        error: TaskAuthError,
    ): TaskAuthOutcome<TaskGrantRecord> {
        val pending = gatewayStore.saveGrant(
            local.copy(
                status = GrantStatus.REVOKED,
                revocationPendingSync = true,
                suspensionPendingSync = false,
                lastError = error.message,
            ),
        )
        return TaskAuthOutcome.PendingOfflineSync(pending, error)
    }

    /** Revokes every grant on [gatewayId] that may still work. Returns how many are unconfirmed. */
    open suspend fun revokeGatewayGrants(gatewayId: String): Int =
        gatewayStore.listGrants(gatewayId = gatewayId)
            .filter { it.mayStillWork() }
            .count { revokeGrant(it.grantId) !is TaskAuthOutcome.Succeeded }

    private fun TaskGrantRecord.mayStillWork(): Boolean =
        status == GrantStatus.ACTIVE || status == GrantStatus.SUSPENDED || revocationPendingSync

    /** Suspends all active grants bound to [taskId]. */
    open suspend fun suspendTaskGrants(taskId: String): TaskGrantBatchResult =
        runBatchForTask(taskId, statuses = setOf(GrantStatus.ACTIVE)) { suspendGrant(it.grantId) }

    /** Resumes all suspended grants bound to [taskId]. */
    open suspend fun resumeTaskGrants(taskId: String): TaskGrantBatchResult =
        runBatchForTask(taskId, statuses = setOf(GrantStatus.SUSPENDED)) { resumeGrant(it.grantId) }

    /**
     * Revokes all active/suspended/pending-sync grants bound to [taskId] on task
     * completion, cancellation, or failure (mandatory for `RORG-LINK`, `D-RORG-12`).
     */
    open suspend fun revokeTaskGrants(taskId: String): TaskGrantBatchResult {
        val targets = gatewayStore.listGrants(taskId = taskId).filter {
            it.status == GrantStatus.ACTIVE ||
                it.status == GrantStatus.SUSPENDED ||
                it.revocationPendingSync
        }
        val updated = mutableListOf<TaskGrantRecord>()
        val pending = mutableListOf<TaskGrantRecord>()
        val errors = mutableListOf<TaskAuthError>()
        for (grant in targets) {
            when (val res = revokeGrant(grant.grantId)) {
                is TaskAuthOutcome.Succeeded -> updated.add(res.value)
                is TaskAuthOutcome.PendingOfflineSync -> {
                    pending.add(res.value)
                    errors.add(res.error)
                }
                is TaskAuthOutcome.Failed -> errors.add(res.error)
            }
        }
        return TaskGrantBatchResult(updated = updated, pendingSync = pending, errors = errors)
    }

    /** Retries all local grants marked `revocationPendingSync = true`. */
    open suspend fun retryPendingGrantRevocations(gatewayId: String? = null): TaskGrantBatchResult {
        val targets = gatewayStore.listGrants(gatewayId = gatewayId)
            .filter { it.revocationPendingSync || it.suspensionPendingSync }
        val updated = mutableListOf<TaskGrantRecord>()
        val pending = mutableListOf<TaskGrantRecord>()
        val errors = mutableListOf<TaskAuthError>()
        for (grant in targets) {
            val res = if (grant.revocationPendingSync) revokeGrant(grant.grantId) else suspendGrant(grant.grantId)
            when (res) {
                is TaskAuthOutcome.Succeeded -> updated.add(res.value)
                is TaskAuthOutcome.PendingOfflineSync -> {
                    pending.add(res.value)
                    errors.add(res.error)
                }
                is TaskAuthOutcome.Failed -> errors.add(res.error)
            }
        }
        return TaskGrantBatchResult(updated = updated, pendingSync = pending, errors = errors)
    }

    /** Pulls grant metadata from [gatewayId], preserving local `revocationPendingSync` flags. */
    open suspend fun syncGrantsForGateway(
        gatewayId: String,
        taskId: String? = null,
    ): TaskAuthOutcome<List<TaskGrantRecord>> {
        val gateway = gatewayStore.getRegistration(gatewayId)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.GATEWAY_NOT_FOUND, "Gateway not registered."),
            )
        val controlKey = readControlKeyOrError(gateway)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.CONTROL_KEY_MISSING, "Gateway control key missing."),
            )
        return try {
            when (
                val res = grantClient.listGrants(
                    baseUrl = gateway.baseUrl,
                    controlKeyId = gateway.controlKeyId,
                    controlKeyBytes = controlKey,
                    taskId = taskId,
                )
            ) {
                is GrantClientResult.Success -> {
                    val saved = res.value.map { remote ->
                        val local = gatewayStore.getGrant(remote.grantId)
                        val keepPending = local?.revocationPendingSync == true &&
                            remote.status != GrantStatus.REVOKED
                        val keepPause = !keepPending && local?.suspensionPendingSync == true &&
                            remote.status == GrantStatus.ACTIVE
                        val merged = remote.copy(
                            status = when {
                                keepPending -> GrantStatus.REVOKED
                                keepPause -> GrantStatus.SUSPENDED
                                else -> remote.status
                            },
                            revocationPendingSync = keepPending,
                            suspensionPendingSync = keepPause,
                            lastError = if (keepPending || keepPause) local?.lastError else null,
                        )
                        gatewayStore.saveGrant(merged)
                    }
                    TaskAuthOutcome.Succeeded(saved)
                }
                is GrantClientResult.Failure -> TaskAuthOutcome.Failed(res.error)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.UNEXPECTED, e.message ?: "Unexpected grant sync error."),
            )
        } finally {
            controlKey.fill(0)
        }
    }

    /** Lists locally stored non-sensitive grant metadata. */
    open suspend fun listLocalGrants(
        taskId: String? = null,
        gatewayId: String? = null,
    ): List<TaskGrantRecord> = gatewayStore.listGrants(taskId = taskId, gatewayId = gatewayId)

    private enum class LifecycleAction { SUSPEND, RESUME }

    private suspend fun executeLifecycleAction(
        grantId: String,
        action: LifecycleAction,
    ): TaskAuthOutcome<TaskGrantRecord> {
        val local = gatewayStore.getGrant(grantId)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.GRANT_NOT_FOUND, "Grant not found in local store."),
            )
        val gateway = gatewayStore.getRegistration(local.gatewayId)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.GATEWAY_NOT_FOUND, "Gateway for grant is not registered."),
            )
        val controlKey = readControlKeyOrError(gateway)
            ?: return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.CONTROL_KEY_MISSING, "Gateway control key missing."),
            )
        // A revocation that is still queued must never be overwritten by a pause or resume.
        if (local.revocationPendingSync) {
            controlKey.fill(0)
            return TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.GRANT_REVOKED, "Grant is being revoked."),
            )
        }
        if (action == LifecycleAction.RESUME && local.credentialId != null) {
            val association = gatewayStore.listAssociations(local.gatewayId)
                .firstOrNull { it.credentialId == local.credentialId }
            if (association != null && association.status != GatewayCredentialStatus.ACTIVE) {
                controlKey.fill(0)
                return TaskAuthOutcome.Failed(
                    TaskAuthError(TaskAuthErrorKind.GRANT_REVOKED, "The grant's credential is no longer active."),
                )
            }
        }
        return try {
            if (action == LifecycleAction.RESUME && local.suspensionPendingSync) {
                // Settle the queued pause first; the resume below decides the final state.
                grantClient.suspendGrant(gateway.baseUrl, gateway.controlKeyId, controlKey, grantId)
            }
            val res = when (action) {
                LifecycleAction.SUSPEND -> grantClient.suspendGrant(
                    baseUrl = gateway.baseUrl,
                    controlKeyId = gateway.controlKeyId,
                    controlKeyBytes = controlKey,
                    grantId = grantId,
                )
                LifecycleAction.RESUME -> grantClient.resumeGrant(
                    baseUrl = gateway.baseUrl,
                    controlKeyId = gateway.controlKeyId,
                    controlKeyBytes = controlKey,
                    grantId = grantId,
                )
            }
            when (res) {
                is GrantClientResult.Success -> {
                    val saved = gatewayStore.saveGrant(res.value)
                    TaskAuthOutcome.Succeeded(saved)
                }
                is GrantClientResult.Failure -> {
                    val definite = res.error.kind in setOf(
                        TaskAuthErrorKind.GRANT_NOT_FOUND,
                        TaskAuthErrorKind.GRANT_REVOKED,
                        TaskAuthErrorKind.GRANT_EXPIRED,
                    )
                    if (action == LifecycleAction.SUSPEND && !definite) {
                        queueSuspension(local, res.error)
                    } else {
                        TaskAuthOutcome.Failed(res.error)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error =
                TaskAuthError(TaskAuthErrorKind.UNEXPECTED, e.message ?: "Unexpected grant lifecycle error.")
            if (action == LifecycleAction.SUSPEND) queueSuspension(local, error) else TaskAuthOutcome.Failed(error)
        } finally {
            controlKey.fill(0)
        }
    }

    private suspend fun queueSuspension(
        local: TaskGrantRecord,
        error: TaskAuthError,
    ): TaskAuthOutcome<TaskGrantRecord> {
        val pending = gatewayStore.saveGrant(
            local.copy(status = GrantStatus.SUSPENDED, suspensionPendingSync = true, lastError = error.message),
        )
        return TaskAuthOutcome.PendingOfflineSync(pending, error)
    }

    private suspend fun runBatchForTask(
        taskId: String,
        statuses: Set<GrantStatus>,
        action: suspend (TaskGrantRecord) -> TaskAuthOutcome<TaskGrantRecord>,
    ): TaskGrantBatchResult {
        val targets = gatewayStore.listGrants(taskId = taskId).filter { it.status in statuses }
        val updated = mutableListOf<TaskGrantRecord>()
        val pending = mutableListOf<TaskGrantRecord>()
        val errors = mutableListOf<TaskAuthError>()
        for (grant in targets) {
            when (val res = action(grant)) {
                is TaskAuthOutcome.Succeeded -> updated.add(res.value)
                is TaskAuthOutcome.PendingOfflineSync -> {
                    pending.add(res.value)
                    errors.add(res.error)
                }
                is TaskAuthOutcome.Failed -> errors.add(res.error)
            }
        }
        return TaskGrantBatchResult(updated = updated, pendingSync = pending, errors = errors)
    }

    private suspend fun readControlKeyOrError(gateway: GatewayRegistration): ByteArray? =
        gatewayStore.readControlKey(gateway.gatewayId, gateway.controlKeyId)

    private fun validateRequest(request: TaskGrantRequest): TaskAuthError? {
        if (!SAFE_ID_REGEX.matches(request.taskId)) {
            return TaskAuthError(TaskAuthErrorKind.INVALID_REQUEST, "Invalid taskId format.")
        }
        if (request.permissions.size != 1 || request.permissions[0] != TaskGrantRequest.READ_PERMISSION) {
            return TaskAuthError(
                TaskAuthErrorKind.WRITE_NOT_PERMITTED,
                "Only [\"read\"] permissions are permitted on RORG grants.",
            )
        }
        if (!SHA_REGEX.matches(request.baseSha)) {
            return TaskAuthError(
                TaskAuthErrorKind.INVALID_REQUEST,
                "baseSha must be a 40-character lowercase hex commit SHA.",
            )
        }
        val maxTtl = request.routeMode.maxTtlSeconds
        if (request.ttlSeconds < 1 || request.ttlSeconds > maxTtl) {
            return TaskAuthError(
                TaskAuthErrorKind.INVALID_REQUEST,
                "ttlSeconds for routeMode \"${request.routeMode.wireValue}\" must be between 1 and $maxTtl.",
            )
        }
        if (!request.ref.isNullOrBlank()) {
            val ref = request.ref
            if (ref.length > 256 || ref.contains("..") || ref.contains('\\') || ref.contains(' ') ||
                ref.startsWith('/') || ref.endsWith('/') || SAFE_REF_FORBIDDEN.containsMatchIn(ref) ||
                ref.any { it.code < 0x20 || it.code == 0x7f }
            ) {
                return TaskAuthError(TaskAuthErrorKind.INVALID_REQUEST, "Invalid Git reference format.")
            }
        }
        if (request.allowedPaths.isEmpty()) {
            return TaskAuthError(TaskAuthErrorKind.PATH_FORBIDDEN, "allowedPaths must not be empty.")
        }
        return null
    }

    private fun normalizeAllowedPaths(rawPaths: List<String>): List<String>? {
        if (rawPaths.isEmpty()) return null
        if (rawPaths.size == 1 && rawPaths[0] == "*") return listOf("*")
        val out = linkedSetOf<String>()
        for (entry in rawPaths) {
            if (entry == "*") return null // "*" cannot be mixed with other prefixes.
            if (entry.isEmpty() || entry.startsWith('/') || entry.endsWith('/')) return null
            if (entry.contains('\\') || entry.any { it.code < 0x20 || it.code == 0x7f }) return null
            if (SAFE_REF_FORBIDDEN.containsMatchIn(entry)) return null
            val decoded = try {
                URLDecoder.decode(entry, StandardCharsets.UTF_8.name())
            } catch (_: Exception) {
                return null
            }
            if (decoded != entry && (
                    decoded.contains('\\') || decoded.contains('/') || decoded.contains("..") ||
                        SAFE_REF_FORBIDDEN.containsMatchIn(decoded) ||
                        decoded.any { it.code < 0x20 || it.code == 0x7f }
                    )
            ) {
                return null
            }
            if (entry.toByteArray(StandardCharsets.UTF_8).size > MAX_PATH_BYTES) return null
            val segments = entry.split('/')
            if (segments.size > MAX_PATH_SEGMENTS) return null
            if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
            out.add(entry)
        }
        return out.toList()
    }
}
