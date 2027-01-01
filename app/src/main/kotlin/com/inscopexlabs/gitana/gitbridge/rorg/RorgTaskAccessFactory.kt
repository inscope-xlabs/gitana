package com.inscopexlabs.gitana.gitbridge.rorg

import android.content.Context
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
import com.inscopexlabs.gitana.bbranch.rorg.BbranchAccessResult
import com.inscopexlabs.gitana.bbranch.rorg.BbranchRorgConfig
import com.inscopexlabs.gitana.bbranch.rorg.RepositoryAccessPort
import com.inscopexlabs.gitana.rorg.access.AgentAccessDeliveryService
import com.inscopexlabs.gitana.rorg.access.model.AccessDeliveryOutcome
import com.inscopexlabs.gitana.rorg.auth.TaskAuthorizationService
import com.inscopexlabs.gitana.rorg.auth.model.CredentialSelection
import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import com.inscopexlabs.gitana.rorg.auth.model.GrantStatus
import com.inscopexlabs.gitana.rorg.auth.model.GrantVisibility
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthOutcome
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRequest
import com.inscopexlabs.gitana.rorg.client.RorgRepositoryAccessClient
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.provision.CredentialProvisioningService
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * The port Build Branch uses to add access to handoffs. The encrypted store is opened on first
 * use, so building the graph never depends on it.
 */
fun createRorgRepositoryAccessPort(context: Context): RepositoryAccessPort {
    val app = context.applicationContext
    val delegate by lazy {
        RorgBackedRepositoryAccessPort(RorgRepositoryAccessClient(GatewayRegistrationStore(app)))
    }
    return object : RepositoryAccessPort {
        override suspend fun authorize(
            taskId: String,
            canonicalRepoId: String,
            baseSha: String,
            ref: String?,
            defaultPaths: List<String>,
            config: BbranchRorgConfig,
        ): BbranchAccessResult =
            delegate.authorize(taskId, canonicalRepoId, baseSha, ref, defaultPaths, config)

        override suspend fun revokeForTask(taskId: String) = delegate.revokeForTask(taskId)
    }
}

/** Builds [RorgTaskAccess] from the encrypted RORG stores and the Build Branch graph. */
fun createRorgTaskAccess(context: Context, bbranch: BuildBranchGraph): RorgTaskAccess {
    val app = context.applicationContext
    val gatewayStore = GatewayRegistrationStore(app)
    val client = RorgRepositoryAccessClient(gatewayStore)
    val authorization = TaskAuthorizationService(gatewayStore)
    val delivery = AgentAccessDeliveryService()
    val provisioning = CredentialProvisioningService(CredentialStore(app), gatewayStore)
    return RorgTaskAccess(
        taskPort = RorgBackedRepositoryAccessPort(client),
        sessionPort = RorgBackedReadAccessPort(client),
        gateways = { client.listGateways().map { AccessChoice(it.gatewayId, it.displayName ?: it.gatewayId) } },
        credentials = { gatewayId, repository ->
            provisioning.listEligibleAssociationsForRepo(gatewayId, "github:$repository")
                .map { AccessChoice(it.credentialId, it.displayName) }
        },
        branchHead = bbranch::branchHead,
        bbranchTarget = { taskId ->
            bbranch.taskAccessInfo(taskId)?.let { AccessTarget(taskId, it.repository, it.branch, it.readPaths) }
        },
        liveGrants = {
            gatewayStore.listGrants()
                .filter { it.status == GrantStatus.ACTIVE || it.status == GrantStatus.SUSPENDED }
                .map { LiveGrant(it.taskId, it.status == GrantStatus.SUSPENDED) }
        },
        bbranchState = { taskId ->
            if (bbranch.isTaskEnded(taskId)) TaskAccessState.ENDED else TaskAccessState.ACTIVE
        },
        suspendGrants = { client.suspendTaskGrants(it) },
        resumeGrants = { client.resumeTaskGrants(it) },
        retryPending = { provisioning.retryAllPendingRevocations() },
        pasteBundle = { fetchPasteBundle(it, gatewayStore, authorization, delivery) },
    )
}

/** Reads the files with a grant that never leaves the device and is revoked straight afterwards. */
private suspend fun fetchPasteBundle(
    request: PasteRequest,
    gatewayStore: GatewayRegistrationStore,
    authorization: TaskAuthorizationService,
    delivery: AgentAccessDeliveryService,
): AccessIssue {
    val visibility = GrantVisibility.fromWire(request.visibility)
        ?: return AccessIssue.Refused("Unknown repository visibility.")
    val selection = when {
        request.credentialSelection == "none" -> CredentialSelection.None
        request.credentialSelection == "inherit" -> CredentialSelection.Inherit
        else -> CredentialSelection.Explicit(request.credentialSelection.substringAfter(':'))
    }
    val outcome = authorization.authorizeTask(
        TaskGrantRequest(
            taskId = request.taskKey,
            canonicalRepoId = request.canonicalRepoId,
            visibility = visibility,
            credentialSelection = selection,
            gatewayId = request.gatewayId,
            ref = request.ref,
            baseSha = request.baseSha,
            allowedPaths = request.files,
            routeMode = GrantRouteMode.DIRECT,
            ttlSeconds = GrantRouteMode.DIRECT.defaultTtlSeconds,
        ),
    )
    val secret = when (outcome) {
        is TaskAuthOutcome.Succeeded -> outcome.value
        is TaskAuthOutcome.PendingOfflineSync -> return AccessIssue.Refused(outcome.error.message)
        is TaskAuthOutcome.Failed -> return AccessIssue.Refused(outcome.error.message)
    }
    return try {
        val gateway = gatewayStore.getRegistration(secret.record.gatewayId)
            ?: return AccessIssue.Refused("The gateway is no longer registered.")
        when (val result = delivery.buildPasteBundle(gateway.baseUrl, secret, request.files)) {
            is AccessDeliveryOutcome.Succeeded ->
                AccessIssue.Issued(instructions = result.value.toFramedText(), token = null)
            is AccessDeliveryOutcome.Unsupported -> AccessIssue.Refused(result.message)
            is AccessDeliveryOutcome.Failed -> AccessIssue.Refused(result.error.message)
        }
    } finally {
        withContext(NonCancellable) { authorization.revokeGrant(secret.record.grantId) }
    }
}
