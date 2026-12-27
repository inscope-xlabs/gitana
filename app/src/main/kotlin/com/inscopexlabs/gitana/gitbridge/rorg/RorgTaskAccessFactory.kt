package com.inscopexlabs.gitana.gitbridge.rorg

import android.content.Context
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
import com.inscopexlabs.gitana.rorg.auth.model.GrantStatus
import com.inscopexlabs.gitana.rorg.client.RorgRepositoryAccessClient
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.provision.CredentialProvisioningService
import com.inscopexlabs.gitana.rorg.store.CredentialStore

/** Builds [RorgTaskAccess] from the encrypted RORG stores and the Build Branch graph. */
fun createRorgTaskAccess(context: Context, bbranch: BuildBranchGraph): RorgTaskAccess {
    val app = context.applicationContext
    val gatewayStore = GatewayRegistrationStore(app)
    val client = RorgRepositoryAccessClient(gatewayStore)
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
    )
}
