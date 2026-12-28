package com.inscopexlabs.gitana.rorg.ui

import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.provision.CredentialProvisioningService
import com.inscopexlabs.gitana.rorg.provision.client.GatewayProvisioningClient
import com.inscopexlabs.gitana.rorg.provision.client.ProvisioningClientResult
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialAssociation
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialStatus
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningError
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningErrorKind
import com.inscopexlabs.gitana.rorg.provision.model.RemoteCredentialView
import com.inscopexlabs.gitana.rorg.repo.CredentialRepository
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CredentialVaultViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeCredStore : CredentialStore() {
        val metas = linkedMapOf<String, CredentialMetadata>()
        val secrets = linkedMapOf<String, String>()
        override suspend fun listMetadata(): List<CredentialMetadata> = metas.values.toList()
        override suspend fun getMetadata(id: String): CredentialMetadata? = metas[id]
        override suspend fun readSecret(id: String): String? = secrets[id]
        override suspend fun revokeLocal(id: String): CredentialMetadata? {
            secrets.remove(id)
            val updated = metas[id]?.copy(status = CredentialStatus.REVOKED_LOCAL) ?: return null
            metas[id] = updated
            return updated
        }
        override suspend fun delete(id: String): Boolean {
            secrets.remove(id)
            return metas.remove(id) != null
        }
    }

    private class FakeRegStore : GatewayRegistrationStore() {
        private val grants = linkedMapOf<String, com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord>()
        override suspend fun listGrants(taskId: String?, gatewayId: String?) = grants.values.filter {
            (taskId == null || it.taskId == taskId) && (gatewayId == null || it.gatewayId == gatewayId)
        }
        override suspend fun saveGrant(grant: com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord) = grant.also { grants[it.grantId] = it }
        val regs = linkedMapOf<String, GatewayRegistration>()
        val assocs = linkedMapOf<Pair<String, String>, GatewayCredentialAssociation>()
        val keys = linkedMapOf<String, ByteArray>()
        override suspend fun listRegistrations(): List<GatewayRegistration> = regs.values.toList()
        override suspend fun getRegistration(gatewayId: String): GatewayRegistration? = regs[gatewayId]
        override suspend fun saveRegistration(registration: GatewayRegistration): GatewayRegistration {
            regs[registration.gatewayId] = registration
            return registration
        }
        override suspend fun readControlKey(gatewayId: String, controlKeyId: String): ByteArray? =
            keys["$gatewayId:$controlKeyId"]?.copyOf()
        override suspend fun listAssociations(gatewayId: String?): List<GatewayCredentialAssociation> =
            assocs.values.filter { gatewayId == null || it.gatewayId == gatewayId }
        override suspend fun getAssociation(gatewayId: String, credentialId: String) =
            assocs[gatewayId to credentialId]
        override suspend fun saveAssociation(association: GatewayCredentialAssociation): GatewayCredentialAssociation {
            assocs[association.gatewayId to association.credentialId] = association
            return association
        }
        override suspend fun revokeLocalGrantsForCredential(
            gatewayId: String,
            credentialId: String,
            onlyBelowVersion: Int?,
        ): Int = 0
    }

    @Test
    fun `Issue 6 - revokeLocal and delete revoke across online and offline gateways first`() = runTest {
        val credStore = FakeCredStore()
        credStore.metas["cred_1"] = CredentialMetadata(
            id = "cred_1",
            kind = CredentialKind.GITHUB_FINE_GRAINED_PAT,
            label = "PAT 1",
            repoId = "acme/repo",
            canonicalRepoId = "github:acme/repo",
            createdAtEpochMs = 1L,
        )
        credStore.secrets["cred_1"] = "github_pat_" + "A".repeat(40)

        val regStore = FakeRegStore()
        for (gwId in listOf("gw_online", "gw_offline")) {
            regStore.regs[gwId] = GatewayRegistration(
                gatewayId = gwId,
                displayName = gwId,
                baseUrl = "https://$gwId.example.workers.dev",
                cloudflareAccountId = "acc_1",
                cloudflareAccountHash = "hash_1",
                cloudflareCredentialId = "cf_1",
                workerName = gwId,
                d1DatabaseId = "d1_$gwId",
                d1DatabaseName = "db_$gwId",
                controlKeyId = "ck_$gwId",
                gatewayVersion = "v1",
                status = GatewayStatus.REGISTERED,
                ownershipVerified = true,
                snapshotsSupported = false,
                registeredAtEpochMs = 1L,
                lastVerifiedAtEpochMs = 1L,
            )
            regStore.keys["$gwId:ck_$gwId"] = ByteArray(32) { 1 }
            regStore.assocs[gwId to "cred_1"] = GatewayCredentialAssociation(
                gatewayId = gwId,
                credentialId = "cred_1",
                canonicalRepoId = "github:acme/repo",
                displayName = "PAT 1",
                transferId = "tx_$gwId",
                status = GatewayCredentialStatus.ACTIVE,
                createdAtEpochMs = 1L,
            )
        }

        val revokedUrls = mutableListOf<String>()
        val provClient = object : GatewayProvisioningClient() {
            override suspend fun revokeCredential(
                baseUrl: String,
                controlKeyId: String,
                controlKeyBytes: ByteArray,
                credentialId: String,
            ): ProvisioningClientResult<RemoteCredentialView> {
                revokedUrls += baseUrl
                return if (baseUrl.contains("gw_offline")) {
                    ProvisioningClientResult.Failure(
                        ProvisioningError(ProvisioningErrorKind.NETWORK_ERROR, "offline", retryable = true),
                    )
                } else {
                    ProvisioningClientResult.Success(
                        RemoteCredentialView(
                            credentialId = credentialId,
                            credentialVersion = 1,
                            canonicalRepoId = "github:acme/repo",
                            displayName = "PAT 1",
                            tokenType = "fine_grained_pat",
                            expectedPermissions = listOf("contents:read"),
                            status = "REVOKED",
                            probeStatus = "PASSED_PROBES",
                            createdAt = null,
                            updatedAt = null,
                            lastValidatedAt = null,
                            expiresAt = null,
                            revokedGrants = 1,
                        ),
                    )
                }
            }
        }

        val provService = CredentialProvisioningService(credStore, regStore, provClient)
        val vm = CredentialVaultViewModel(CredentialRepository(credStore), provService)
        advanceUntilIdle()

        vm.revokeLocal("cred_1")
        advanceUntilIdle()
        assertEquals(2, revokedUrls.size)
        assertEquals(CredentialStatus.REVOKED_LOCAL, credStore.metas["cred_1"]?.status)
        assertEquals(GatewayCredentialStatus.REVOKED, regStore.assocs["gw_online" to "cred_1"]?.status)
        assertEquals(GatewayCredentialStatus.REVOCATION_PENDING_SYNC, regStore.assocs["gw_offline" to "cred_1"]?.status)
        val banner = vm.state.value.banner as UiBanner.RevokedLocalWithGateways
        assertEquals(1, banner.revokedCount)
        assertEquals(1, banner.pendingCount)

        // Delete retries still-pending offline gateway before deleting local record
        vm.delete("cred_1")
        advanceUntilIdle()
        assertTrue(credStore.metas.isEmpty())
        val deleteBanner = vm.state.value.banner as UiBanner.DeletedWithGateways
        assertEquals(0, deleteBanner.revokedCount)
        assertEquals(1, deleteBanner.pendingCount)
    }
}
