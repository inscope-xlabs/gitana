package com.inscopexlabs.gitana.gitbridge.core.rorg

/**
 * Phase 7 GitBridge integration surface for RORG (`P7.3`).
 *
 * GitBridge continues to own GitHub **write** operations through its existing tool surface.
 * RORG is used only for controlled **read** access when a session/task has been authorized
 * through the shared repository-access client.
 *
 * This package defines the contract only. The host (`:app`) wires an implementation that
 * delegates to `com.inscopexlabs.gitana.rorg.client.RorgRepositoryAccessClient`.
 */

data class BridgeRorgReadRequest(
    val taskId: String,
    val canonicalRepoId: String,
    val baseSha: String,
    val allowedPaths: List<String>,
    val visibility: String = "public",
    val gatewayId: String? = null,
    val ref: String? = null,
    val credentialSelection: String = "none",
    val routeMode: String = "direct",
    val ttlSeconds: Int? = null,
)

/**
 * Read-access instructions returned to GitBridge for agent/session use.
 * Never contains a GitHub PAT.
 */
data class BridgeRorgReadGrant(
    val grantId: String,
    val gatewayId: String,
    val gatewayBaseUrl: String,
    val canonicalRepoId: String,
    val baseSha: String,
    val allowedPaths: List<String>,
    val routeMode: String,
    val expiresAtIso: String,
    val grantToken: String? = null,
    val linkBaseUrl: String? = null,
    val primaryEndpoints: List<String> = emptyList(),
) {
    override fun toString(): String =
        "BridgeRorgReadGrant(grantId=$grantId, gatewayId=$gatewayId, routeMode=$routeMode, " +
            "grantToken=<REDACTED>, linkBaseUrl=<REDACTED>)"
}

sealed class BridgeRorgReadResult {
    data class Granted(val grant: BridgeRorgReadGrant) : BridgeRorgReadResult()
    data class Denied(val message: String, val retryable: Boolean = false) : BridgeRorgReadResult()
    data object NotAvailable : BridgeRorgReadResult()
}

interface RorgReadAccessPort {
    suspend fun authorizeRead(request: BridgeRorgReadRequest): BridgeRorgReadResult

    suspend fun revokeTask(taskId: String) { /* optional */ }
}

object NoOpRorgReadAccessPort : RorgReadAccessPort {
    override suspend fun authorizeRead(request: BridgeRorgReadRequest): BridgeRorgReadResult =
        BridgeRorgReadResult.NotAvailable
}
