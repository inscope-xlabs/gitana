package com.inscopexlabs.gitana.rorg.auth.model

import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration

/**
 * Phase 6 Task-Scoped Authorization models (`P6.1`–`P6.4`).
 *
 * Security invariants:
 * - No `agentIdentity` binding (`D-RORG-07`, `ADD-RORG-001` §5).
 * - `permissions` is strictly fixed to `["read"]`.
 * - [TaskGrantRecord] persists non-sensitive metadata only; NEVER stores `grantToken`
 *   or `linkToken` / `linkBaseUrl`.
 * - [IssuedGrantSecret] carries the one-time token/URL transiently and redacts both in
 *   [toString].
 */

enum class GrantVisibility(val wireValue: String) {
    PUBLIC("public"),
    PRIVATE("private"),
    ;

    companion object {
        fun fromWire(raw: String): GrantVisibility? =
            entries.firstOrNull { it.wireValue.equals(raw, ignoreCase = true) }
    }
}

enum class GrantRouteMode(val wireValue: String) {
    DIRECT("direct"),
    LINK("link"),
    ;

    val maxTtlSeconds: Int
        get() = when (this) {
            DIRECT -> DIRECT_MAX_TTL_SECONDS
            LINK -> LINK_MAX_TTL_SECONDS
        }

    val defaultTtlSeconds: Int
        get() = when (this) {
            DIRECT -> DIRECT_DEFAULT_TTL_SECONDS
            LINK -> LINK_DEFAULT_TTL_SECONDS
        }

    companion object {
        const val DIRECT_MAX_TTL_SECONDS = 86_400
        const val DIRECT_DEFAULT_TTL_SECONDS = 3_600
        const val LINK_MAX_TTL_SECONDS = 86_400
        const val LINK_DEFAULT_TTL_SECONDS = 900

        fun fromWire(raw: String): GrantRouteMode? =
            entries.firstOrNull { it.wireValue.equals(raw, ignoreCase = true) }
    }
}

enum class GrantStatus(val wireValue: String) {
    ACTIVE("active"),
    SUSPENDED("suspended"),
    REVOKED("revoked"),
    EXPIRED("expired"),
    ;

    companion object {
        fun fromWire(raw: String): GrantStatus =
            entries.firstOrNull { it.wireValue.equals(raw, ignoreCase = true) } ?: REVOKED
    }
}

/**
 * Credential selection mode for a task authorization request (`P1.3` §5.3).
 */
sealed class CredentialSelection {
    data object None : CredentialSelection()
    data class Explicit(val credentialId: String) : CredentialSelection()
    data object Inherit : CredentialSelection()
}

/**
 * Request to mint a task-scoped read-only grant (`P1.2` §4.1).
 * Contains NO `agentIdentity` field (`D-RORG-07`).
 */
data class TaskGrantRequest(
    val taskId: String,
    val canonicalRepoId: String,
    val visibility: GrantVisibility,
    val credentialSelection: CredentialSelection = when (visibility) {
        GrantVisibility.PUBLIC -> CredentialSelection.None
        GrantVisibility.PRIVATE -> CredentialSelection.Inherit
    },
    val gatewayId: String? = null,
    val ref: String? = null,
    val baseSha: String,
    val allowedPaths: List<String>,
    val routeMode: GrantRouteMode,
    val ttlSeconds: Int = routeMode.defaultTtlSeconds,
    val permissions: List<String> = listOf(READ_PERMISSION),
) {
    companion object {
        const val READ_PERMISSION = "read"
    }
}

/**
 * Non-sensitive persisted grant metadata stored in `GatewayRegistrationStore`.
 * Never holds `grantToken`, `linkToken`, or `linkBaseUrl`.
 */
data class TaskGrantRecord(
    val grantId: String,
    val gatewayId: String,
    val taskId: String,
    val canonicalRepoId: String,
    val visibility: GrantVisibility,
    val credentialId: String? = null,
    val credentialVersion: Int? = null,
    val ref: String? = null,
    val baseSha: String,
    val allowedPaths: List<String>,
    val permissions: List<String> = listOf(TaskGrantRequest.READ_PERMISSION),
    val routeMode: GrantRouteMode,
    val status: GrantStatus,
    val createdAtIso: String,
    val expiresAtIso: String,
    val revocationPendingSync: Boolean = false,
    /** A pause the gateway has not confirmed; the grant may still work remotely. */
    val suspensionPendingSync: Boolean = false,
    val lastError: String? = null,
) {
    fun isEffectivelyExpired(nowIsoEpochMs: Long, expiresAtEpochMs: Long?): Boolean =
        expiresAtEpochMs != null && nowIsoEpochMs >= expiresAtEpochMs

    fun effectiveStatus(nowEpochMs: Long, expiresAtEpochMs: Long?): GrantStatus =
        if ((status == GrantStatus.ACTIVE || status == GrantStatus.SUSPENDED) &&
            isEffectivelyExpired(nowEpochMs, expiresAtEpochMs)
        ) {
            GrantStatus.EXPIRED
        } else {
            status
        }
}

/**
 * Transient one-time response from `POST /v1/admin/grants` (`P1.2` §4.2).
 * Callers must deliver [grantToken] or [linkBaseUrl] through the route-appropriate
 * protected channel and MUST NOT log or persist them.
 */
class IssuedGrantSecret(
    val record: TaskGrantRecord,
    val grantToken: String? = null,
    val linkBaseUrl: String? = null,
) {
    override fun toString(): String =
        "IssuedGrantSecret(grantId=${record.grantId}, taskId=${record.taskId}, " +
            "routeMode=${record.routeMode.wireValue}, grantToken=<REDACTED>, linkBaseUrl=<REDACTED>)"
}

enum class TaskAuthErrorKind {
    INVALID_REQUEST,
    WRITE_NOT_PERMITTED,
    PATH_FORBIDDEN,
    GATEWAY_NOT_FOUND,
    GATEWAY_AMBIGUOUS,
    GATEWAY_NOT_VERIFIED,
    CONTROL_KEY_MISSING,
    NO_ELIGIBLE_CREDENTIAL,
    CREDENTIAL_AMBIGUOUS,
    CREDENTIAL_EXPIRED,
    REPO_MISMATCH,
    GRANT_NOT_FOUND,
    GRANT_EXPIRED,
    GRANT_REVOKED,
    GRANT_SUSPENDED,
    AUTH_INVALID,
    INSECURE_TRANSPORT,
    RATE_LIMITED,
    NETWORK_ERROR,
    GATEWAY_ERROR,
    UNEXPECTED,
}

data class TaskAuthError(
    val kind: TaskAuthErrorKind,
    val message: String,
    val errorCode: String? = null,
    val httpCode: Int? = null,
    val retryable: Boolean = false,
)

sealed class GatewaySelectionResult {
    data class Selected(val registration: GatewayRegistration) : GatewaySelectionResult()
    data class Failed(val error: TaskAuthError) : GatewaySelectionResult()
}

sealed class CredentialResolutionResult {
    data object NonePublic : CredentialResolutionResult()
    data class Resolved(
        val credentialId: String,
        val credentialVersion: Int,
    ) : CredentialResolutionResult()

    data class Failed(val error: TaskAuthError) : CredentialResolutionResult()
}

sealed class TaskAuthOutcome<out T> {
    data class Succeeded<T>(val value: T) : TaskAuthOutcome<T>()
    data class PendingOfflineSync<T>(val value: T, val error: TaskAuthError) : TaskAuthOutcome<T>()
    data class Failed<T>(val error: TaskAuthError) : TaskAuthOutcome<T>()
}

data class TaskGrantBatchResult(
    val updated: List<TaskGrantRecord>,
    val pendingSync: List<TaskGrantRecord>,
    val errors: List<TaskAuthError>,
)
