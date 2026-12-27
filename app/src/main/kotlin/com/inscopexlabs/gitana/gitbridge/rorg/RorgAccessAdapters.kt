package com.inscopexlabs.gitana.gitbridge.rorg

import com.inscopexlabs.gitana.bbranch.rorg.BbranchAccessInstructions
import com.inscopexlabs.gitana.bbranch.rorg.BbranchAccessResult
import com.inscopexlabs.gitana.bbranch.rorg.BbranchRorgConfig
import com.inscopexlabs.gitana.bbranch.rorg.RepositoryAccessPort
import com.inscopexlabs.gitana.gitbridge.core.rorg.BridgeRorgReadGrant
import com.inscopexlabs.gitana.gitbridge.core.rorg.BridgeRorgReadRequest
import com.inscopexlabs.gitana.gitbridge.core.rorg.BridgeRorgReadResult
import com.inscopexlabs.gitana.gitbridge.core.rorg.RorgReadAccessPort
import com.inscopexlabs.gitana.rorg.client.AccessFailureReason
import com.inscopexlabs.gitana.rorg.client.RepositoryAccessOutcome
import com.inscopexlabs.gitana.rorg.client.RepositoryAccessRequest
import com.inscopexlabs.gitana.rorg.client.RorgRepositoryAccessClient

/**
 * Phase 7 host adapters that implement the Build Branch and GitBridge ports by
 * delegating to the shared [RorgRepositoryAccessClient].
 *
 * Lives in `:app` so neither `:bbranch` nor `:bridge:core` depends on `:rorg` internals.
 */

class RorgBackedRepositoryAccessPort(
    private val client: RorgRepositoryAccessClient,
) : RepositoryAccessPort {

    override suspend fun authorize(
        taskId: String,
        canonicalRepoId: String,
        baseSha: String,
        ref: String?,
        defaultPaths: List<String>,
        config: BbranchRorgConfig,
    ): BbranchAccessResult {
        if (!config.enabled) return BbranchAccessResult.NotConfigured

        val paths = (defaultPaths + config.extraAllowedPaths)
            .map { it.trim().trimStart('/') }
            .filter { it.isNotEmpty() }
            .distinct()

        val outcome = client.authorize(
            RepositoryAccessRequest(
                taskId = taskId,
                canonicalRepoId = canonicalRepoId,
                visibility = config.visibility,
                baseSha = baseSha,
                allowedPaths = paths,
                gatewayId = config.gatewayId,
                ref = ref,
                credentialSelection = config.credentialSelection,
                routeMode = config.routeMode,
                ttlSeconds = config.ttlSeconds,
            ),
        )

        return when (outcome) {
            is RepositoryAccessOutcome.Authorized -> {
                val i = outcome.instructions
                BbranchAccessResult.Authorized(
                    BbranchAccessInstructions(
                        grantId = i.grantId,
                        gatewayId = i.gatewayId,
                        gatewayBaseUrl = i.gatewayBaseUrl,
                        canonicalRepoId = i.canonicalRepoId,
                        repositoryUrl = i.repositoryUrl,
                        baseSha = i.baseSha,
                        allowedPaths = i.allowedPaths,
                        routeMode = i.routeMode,
                        expiresAtIso = i.expiresAtIso,
                        grantToken = i.grantToken,
                        linkBaseUrl = i.linkBaseUrl,
                        retrievalGuidance = i.retrievalGuidance,
                        primaryEndpoints = i.primaryEndpoints,
                    ),
                )
            }
            is RepositoryAccessOutcome.Unavailable ->
                BbranchAccessResult.Unavailable(
                    message = outcome.message,
                    retryable = outcome.retryable,
                )
        }
    }

    override suspend fun revokeForTask(taskId: String) {
        client.revokeTaskGrants(taskId)
    }
}

class RorgBackedReadAccessPort(
    private val client: RorgRepositoryAccessClient,
) : RorgReadAccessPort {

    override suspend fun authorizeRead(request: BridgeRorgReadRequest): BridgeRorgReadResult {
        val outcome = client.authorize(
            RepositoryAccessRequest(
                taskId = request.taskId,
                canonicalRepoId = request.canonicalRepoId,
                visibility = request.visibility,
                baseSha = request.baseSha,
                allowedPaths = request.allowedPaths,
                gatewayId = request.gatewayId,
                ref = request.ref,
                credentialSelection = request.credentialSelection,
                routeMode = request.routeMode,
                ttlSeconds = request.ttlSeconds,
            ),
        )
        return when (outcome) {
            is RepositoryAccessOutcome.Authorized -> {
                val i = outcome.instructions
                BridgeRorgReadResult.Granted(
                    BridgeRorgReadGrant(
                        grantId = i.grantId,
                        gatewayId = i.gatewayId,
                        gatewayBaseUrl = i.gatewayBaseUrl,
                        canonicalRepoId = i.canonicalRepoId,
                        baseSha = i.baseSha,
                        allowedPaths = i.allowedPaths,
                        routeMode = i.routeMode,
                        expiresAtIso = i.expiresAtIso,
                        grantToken = i.grantToken,
                        linkBaseUrl = i.linkBaseUrl,
                        primaryEndpoints = i.primaryEndpoints,
                    ),
                )
            }
            is RepositoryAccessOutcome.Unavailable -> when (outcome.reason) {
                AccessFailureReason.NO_GATEWAY,
                AccessFailureReason.GATEWAY_AMBIGUOUS,
                AccessFailureReason.GATEWAY_NOT_VERIFIED,
                -> BridgeRorgReadResult.NotAvailable
                else -> BridgeRorgReadResult.Denied(
                    message = outcome.message,
                    retryable = outcome.retryable,
                )
            }
        }
    }

    override suspend fun revokeTask(taskId: String) {
        client.revokeTaskGrants(taskId)
    }
}
