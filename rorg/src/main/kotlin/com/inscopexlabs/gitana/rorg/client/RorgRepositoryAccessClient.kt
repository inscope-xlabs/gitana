package com.inscopexlabs.gitana.rorg.client

import com.inscopexlabs.gitana.rorg.auth.TaskAuthorizationService
import com.inscopexlabs.gitana.rorg.auth.model.CredentialSelection
import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import com.inscopexlabs.gitana.rorg.auth.model.GrantVisibility
import com.inscopexlabs.gitana.rorg.auth.model.IssuedGrantSecret
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthError
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthErrorKind
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthOutcome
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRequest
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore

/**
 * Phase 7 shared Gitana repository-access client (`P7.1`).
 *
 * This is the **only** integration surface Build Branch, GitBridge, and future modules
 * should use. It:
 * - Discovers registered gateways
 * - Mints task-scoped read-only grants via [TaskAuthorizationService]
 * - Builds handoff-safe [RepositoryAccessInstructions]
 * - Maps all failures into module-neutral [RepositoryAccessOutcome] values
 *
 * Consumers never see PATs, control keys, or RORG internal storage.
 */
open class RorgRepositoryAccessClient(
    private val gatewayStore: GatewayRegistrationStore,
    private val authorizationService: TaskAuthorizationService =
        TaskAuthorizationService(gatewayStore),
) {

    /**
     * Lists verified, registered gateways suitable for task selection UIs.
     */
    open suspend fun listGateways(): List<GatewaySummary> {
        return gatewayStore.listRegistrations()
            .filter { it.status == GatewayStatus.REGISTERED && it.ownershipVerified }
            .map {
                GatewaySummary(
                    gatewayId = it.gatewayId,
                    baseUrl = it.baseUrl,
                    status = it.status.name,
                    ownershipVerified = it.ownershipVerified,
                    displayName = it.displayName,
                )
            }
    }

    /**
     * Authorizes task-scoped repository access and returns handoff instructions.
     *
     * On success the returned [RepositoryAccessInstructions] contain the short-lived
     * grant token or link URL **once**. Callers must deliver them through a protected
     * channel and must not persist or log them.
     */
    open suspend fun authorize(request: RepositoryAccessRequest): RepositoryAccessOutcome {
        val visibility = GrantVisibility.fromWire(request.visibility)
            ?: return RepositoryAccessOutcome.Unavailable(
                AccessFailureReason.INVALID_REQUEST,
                "visibility must be 'public' or 'private'.",
            )
        val routeMode = GrantRouteMode.fromWire(request.routeMode)
            ?: return RepositoryAccessOutcome.Unavailable(
                AccessFailureReason.INVALID_REQUEST,
                "routeMode must be 'direct' or 'link'.",
            )
        val credentialSelection = parseCredentialSelection(request.credentialSelection)
            ?: return RepositoryAccessOutcome.Unavailable(
                AccessFailureReason.INVALID_REQUEST,
                "credentialSelection must be 'none', 'inherit', or 'explicit:<id>'.",
            )
        if (request.allowedPaths.isEmpty()) {
            return RepositoryAccessOutcome.Unavailable(
                AccessFailureReason.INVALID_REQUEST,
                "allowedPaths must contain at least one path prefix.",
            )
        }
        if (request.baseSha.length != 40 || !request.baseSha.all { it in '0'..'9' || it in 'a'..'f' }) {
            return RepositoryAccessOutcome.Unavailable(
                AccessFailureReason.INVALID_REQUEST,
                "baseSha must be a 40-character lowercase hex commit SHA.",
            )
        }

        val grantRequest = TaskGrantRequest(
            taskId = request.taskId,
            canonicalRepoId = request.canonicalRepoId,
            visibility = visibility,
            credentialSelection = credentialSelection,
            gatewayId = request.gatewayId,
            ref = request.ref,
            baseSha = request.baseSha,
            allowedPaths = request.allowedPaths,
            routeMode = routeMode,
            ttlSeconds = request.ttlSeconds ?: routeMode.defaultTtlSeconds,
        )

        return when (val outcome = authorizationService.authorizeTask(grantRequest)) {
            is TaskAuthOutcome.Succeeded -> {
                val secret = outcome.value
                val registration = gatewayStore.getRegistration(secret.record.gatewayId)
                    ?: return RepositoryAccessOutcome.Unavailable(
                        AccessFailureReason.NO_GATEWAY,
                        "Gateway disappeared after grant issuance.",
                    )
                RepositoryAccessOutcome.Authorized(
                    buildInstructions(secret, registration.baseUrl, request.ref),
                )
            }
            is TaskAuthOutcome.PendingOfflineSync -> mapError(outcome.error)
            is TaskAuthOutcome.Failed -> mapError(outcome.error)
        }
    }

    /**
     * Revokes all grants for [taskId]. Returns only the confirmed count; unconfirmed
     * revocations stay queued and are retried with the gateway's pending revocations.
     */
    open suspend fun revokeTaskGrants(taskId: String): Int {
        return authorizationService.revokeTaskGrants(taskId).updated.size
    }

    /** Suspends all grants for [taskId] (best-effort). */
    open suspend fun suspendTaskGrants(taskId: String): Int {
        val result = authorizationService.suspendTaskGrants(taskId)
        return result.updated.size + result.pendingSync.size
    }

    /** Resumes previously suspended grants for [taskId] (best-effort). */
    open suspend fun resumeTaskGrants(taskId: String): Int {
        val result = authorizationService.resumeTaskGrants(taskId)
        return result.updated.size + result.pendingSync.size
    }

    private fun buildInstructions(
        secret: IssuedGrantSecret,
        gatewayBaseUrl: String,
        ref: String?,
    ): RepositoryAccessInstructions {
        val record = secret.record
        val base = gatewayBaseUrl.trimEnd('/')
        val endpoints = when (record.routeMode) {
            GrantRouteMode.DIRECT -> listOf(
                "GET $base/v1/repo/file?path={path}",
                "GET $base/v1/repo/tree?path={path}",
                "GET $base/v1/repo/info",
            )
            GrantRouteMode.LINK -> listOf(
                "GET ${secret.linkBaseUrl ?: "$base/v1/l/{token}"}/file?path={path}",
                "GET ${secret.linkBaseUrl ?: "$base/v1/l/{token}"}/tree?path={path}",
                "GET ${secret.linkBaseUrl ?: "$base/v1/l/{token}"}/info",
            )
        }
        val guidance = buildString {
            appendLine("Use RORG (Repository Operations Gateway) for all repository reads.")
            appendLine("Repository: ${record.canonicalRepoId}")
            appendLine("Base commit SHA (immutable): ${record.baseSha}")
            if (!ref.isNullOrBlank()) appendLine("Reference: $ref")
            appendLine("Permitted paths: ${record.allowedPaths.joinToString(", ")}")
            appendLine("Grant expires at: ${record.expiresAtIso}")
            appendLine("Do not request or use any GitHub Personal Access Token.")
            appendLine("Do not write, push, or mutate the repository through RORG.")
            when (record.routeMode) {
                GrantRouteMode.DIRECT -> {
                    appendLine("Authenticate every request with header: Authorization: Bearer <grant-token>")
                    appendLine("The grant token is task-scoped, short-lived, and revocable.")
                }
                GrantRouteMode.LINK -> {
                    appendLine("Use only the supplied link base URL, with any GET tool. Open LINK/help for usage.")
                    appendLine("The link is task-scoped, short-lived, and single-purpose.")
                }
            }
            appendLine("If the grant is expired, revoked, or path-denied, stop and report the error.")
        }.trimEnd()

        val slug = record.canonicalRepoId.substringAfter(':').ifBlank { record.canonicalRepoId }
        val repoUrl = "https://github.com/$slug"

        return RepositoryAccessInstructions(
            taskId = record.taskId,
            grantId = record.grantId,
            gatewayId = record.gatewayId,
            gatewayBaseUrl = base,
            canonicalRepoId = record.canonicalRepoId,
            repositoryUrl = repoUrl,
            ref = ref ?: record.ref,
            baseSha = record.baseSha,
            allowedPaths = record.allowedPaths,
            routeMode = record.routeMode.wireValue,
            expiresAtIso = record.expiresAtIso,
            grantToken = secret.grantToken,
            linkBaseUrl = secret.linkBaseUrl,
            retrievalGuidance = guidance,
            primaryEndpoints = endpoints,
        )
    }

    private fun parseCredentialSelection(raw: String): CredentialSelection? {
        val trimmed = raw.trim()
        return when {
            trimmed.equals("none", ignoreCase = true) -> CredentialSelection.None
            trimmed.equals("inherit", ignoreCase = true) -> CredentialSelection.Inherit
            trimmed.startsWith("explicit:", ignoreCase = true) -> {
                val id = trimmed.substringAfter(':').trim()
                if (id.isEmpty()) null else CredentialSelection.Explicit(id)
            }
            else -> null
        }
    }

    private fun mapError(error: TaskAuthError): RepositoryAccessOutcome.Unavailable {
        val reason = when (error.kind) {
            TaskAuthErrorKind.GATEWAY_NOT_FOUND -> AccessFailureReason.NO_GATEWAY
            TaskAuthErrorKind.GATEWAY_AMBIGUOUS -> AccessFailureReason.GATEWAY_AMBIGUOUS
            TaskAuthErrorKind.GATEWAY_NOT_VERIFIED -> AccessFailureReason.GATEWAY_NOT_VERIFIED
            TaskAuthErrorKind.INVALID_REQUEST,
            TaskAuthErrorKind.WRITE_NOT_PERMITTED,
            TaskAuthErrorKind.PATH_FORBIDDEN,
            -> AccessFailureReason.INVALID_REQUEST
            TaskAuthErrorKind.NO_ELIGIBLE_CREDENTIAL -> AccessFailureReason.NO_CREDENTIAL
            TaskAuthErrorKind.CREDENTIAL_EXPIRED -> AccessFailureReason.CREDENTIAL_EXPIRED
            TaskAuthErrorKind.CREDENTIAL_AMBIGUOUS -> AccessFailureReason.CREDENTIAL_AMBIGUOUS
            TaskAuthErrorKind.NETWORK_ERROR -> AccessFailureReason.NETWORK
            TaskAuthErrorKind.RATE_LIMITED -> AccessFailureReason.RATE_LIMITED
            TaskAuthErrorKind.INSECURE_TRANSPORT -> AccessFailureReason.INSECURE_TRANSPORT
            TaskAuthErrorKind.GRANT_EXPIRED,
            TaskAuthErrorKind.GRANT_REVOKED,
            TaskAuthErrorKind.GRANT_SUSPENDED,
            TaskAuthErrorKind.GRANT_NOT_FOUND,
            TaskAuthErrorKind.AUTH_INVALID,
            TaskAuthErrorKind.GATEWAY_ERROR,
            TaskAuthErrorKind.CONTROL_KEY_MISSING,
            TaskAuthErrorKind.REPO_MISMATCH,
            TaskAuthErrorKind.UNEXPECTED,
            -> AccessFailureReason.GRANT_REJECTED
        }
        return RepositoryAccessOutcome.Unavailable(
            reason = reason,
            message = error.message,
            retryable = error.retryable,
        )
    }
}
