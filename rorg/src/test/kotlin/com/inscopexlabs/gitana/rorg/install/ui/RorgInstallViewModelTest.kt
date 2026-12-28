package com.inscopexlabs.gitana.rorg.install.ui

import com.inscopexlabs.gitana.rorg.install.InstallationOrchestrator
import com.inscopexlabs.gitana.rorg.install.client.GatewayBootstrapClient
import com.inscopexlabs.gitana.rorg.install.client.GatewayClientResult
import com.inscopexlabs.gitana.rorg.install.client.RegistrationReceipt
import com.inscopexlabs.gitana.rorg.install.cloudflare.CloudflareDeploymentClient
import com.inscopexlabs.gitana.rorg.install.cloudflare.CloudflareResult
import com.inscopexlabs.gitana.rorg.install.cloudflare.WorkerBundle
import com.inscopexlabs.gitana.rorg.install.cloudflare.WorkerBundleLoader
import com.inscopexlabs.gitana.rorg.install.cloudflare.WorkerDeploymentMetadata
import com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator
import com.inscopexlabs.gitana.rorg.install.model.CloudflareAccountInfo
import com.inscopexlabs.gitana.rorg.install.model.GatewayHealthInfo
import com.inscopexlabs.gitana.rorg.install.model.GatewayIdentityInfo
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.model.InstallationAttempt
import com.inscopexlabs.gitana.rorg.install.model.InstallationConfig
import com.inscopexlabs.gitana.rorg.install.model.InstallationStep
import com.inscopexlabs.gitana.rorg.install.network.NetworkConnectivityMonitor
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RorgInstallViewModelTest {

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
        var throwOnList = false
        override suspend fun listMetadata(): List<CredentialMetadata> {
            if (throwOnList) throw RuntimeException("Keystore unavailable")
            return metas.values.toList()
        }
        override suspend fun getMetadata(id: String): CredentialMetadata? = metas[id]
        override suspend fun readSecret(id: String): String? = secrets[id]
    }

    private class FakeRegStore : GatewayRegistrationStore() {
        private val grants = linkedMapOf<String, com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord>()
        override suspend fun listGrants(taskId: String?, gatewayId: String?) = grants.values.filter {
            (taskId == null || it.taskId == taskId) && (gatewayId == null || it.gatewayId == gatewayId)
        }
        override suspend fun saveGrant(grant: com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord) = grant.also { grants[it.grantId] = it }
        val regs = linkedMapOf<String, GatewayRegistration>()
        val attempts = linkedMapOf<String, InstallationAttempt>()
        val assocs = linkedMapOf<Pair<String, String>, GatewayCredentialAssociation>()
        val keys = linkedMapOf<String, ByteArray>()

        override suspend fun listRegistrations(): List<GatewayRegistration> = regs.values.toList()
        override suspend fun getRegistration(gatewayId: String): GatewayRegistration? = regs[gatewayId]
        override suspend fun saveRegistration(registration: GatewayRegistration): GatewayRegistration {
            regs[registration.gatewayId] = registration
            return registration
        }
        override suspend fun deleteRegistration(gatewayId: String): Boolean {
            assocs.keys.removeAll { it.first == gatewayId }
            return regs.remove(gatewayId) != null
        }
        override suspend fun listAttempts(): List<InstallationAttempt> = attempts.values.toList()
        override suspend fun saveAttempt(attempt: InstallationAttempt): InstallationAttempt {
            attempts[attempt.installationAttemptId] = attempt
            return attempt
        }
        override suspend fun deleteAttempt(attemptId: String): Boolean = attempts.remove(attemptId) != null
        override suspend fun saveControlKey(gatewayId: String, controlKeyId: String, controlKeyBytes: ByteArray) {
            keys["$gatewayId:$controlKeyId"] = controlKeyBytes.copyOf()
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

    private class FakeCfClient : CloudflareDeploymentClient() {
        var uploadedWorkerNames = mutableListOf<String>()
        override suspend fun listAccounts(apiToken: String) =
            CloudflareResult.Success(listOf(CloudflareAccountInfo("acc_1", "Acct")))
        override suspend fun getWorkersSubdomain(apiToken: String, accountId: String) =
            CloudflareResult.Success("sub")
        override suspend fun workerExists(apiToken: String, accountId: String, scriptName: String) =
            CloudflareResult.Success(false)
        override suspend fun createOrFindD1Database(apiToken: String, accountId: String, databaseName: String) =
            CloudflareResult.Success("d1_1")
        override suspend fun hasRegisteredGateway(apiToken: String, accountId: String, databaseId: String) =
            CloudflareResult.Success(false)
        override suspend fun executeD1Migration(apiToken: String, accountId: String, databaseId: String, statements: List<String>) =
            CloudflareResult.Success(Unit)
        override suspend fun uploadWorkerModule(apiToken: String, accountId: String, scriptName: String, d1DatabaseId: String, bundle: WorkerBundle): CloudflareResult<Unit> {
            uploadedWorkerNames += scriptName
            return CloudflareResult.Success(Unit)
        }
        override suspend fun enableWorkersDevSubdomain(apiToken: String, accountId: String, scriptName: String) =
            CloudflareResult.Success(Unit)
        override suspend fun uploadWorkerSecret(apiToken: String, accountId: String, scriptName: String, secretName: String, secretValue: String) =
            CloudflareResult.Success(Unit)
        override suspend fun getWorkerDeploymentMetadata(apiToken: String, accountId: String, scriptName: String, expectedWorkersSubdomain: String?) =
            CloudflareResult.Success(
                WorkerDeploymentMetadata(
                    scriptName = scriptName,
                    hasD1Binding = true,
                    d1DatabaseId = "d1_1",
                    compatibilityDate = "2026-12-01",
                    workersDevEnabled = true,
                    expectedWorkersDevUrl = expectedWorkersSubdomain?.let { buildWorkersDevUrl(scriptName, it) },
                ),
            )
    }

    private class FakeGwClient : GatewayBootstrapClient() {
        var lastGwId = "gw_1"
        var lastKeyId = "ck_1"
        override suspend fun checkHealth(baseUrl: String) =
            GatewayClientResult.Success(GatewayHealthInfo("ok", "v1", snapshotsSupported = false))
        override suspend fun registerGateway(baseUrl: String, gatewayId: String, controlKeyId: String, controlKeyBytes: ByteArray, bootstrapToken: String, clientLabel: String, registrationNonce: String): GatewayClientResult<RegistrationReceipt> {
            lastGwId = gatewayId
            lastKeyId = controlKeyId
            return GatewayClientResult.Success(RegistrationReceipt(gatewayId, controlKeyId, "v1", "2026-12-26T00:00:00Z"))
        }
        override suspend fun verifyIdentity(baseUrl: String, controlKeyId: String, controlKeyBytes: ByteArray) =
            GatewayClientResult.Success(
                GatewayIdentityInfo(
                    gatewayId = lastGwId,
                    apiVersion = "v1",
                    cloudflareAccountHash = InstallationSecretsGenerator.sha256Hex("acc_1"),
                    keyVersion = "v1",
                    controlKeyId = lastKeyId,
                    readOnly = true,
                    snapshotsSupported = false,
                    routes = listOf("direct", "link"),
                    serverTime = "2026-12-26T00:00:00Z",
                ),
            )
    }

    private fun seedCf(store: FakeCredStore) {
        store.metas["cf_1"] = CredentialMetadata(
            id = "cf_1",
            kind = CredentialKind.CLOUDFLARE_API_TOKEN,
            label = "CF Token",
            status = CredentialStatus.ACTIVE,
            createdAtEpochMs = 1L,
        )
        store.secrets["cf_1"] = "cf-secret"
    }

    @Test
    fun `Issue 1 - canRetryDirectly is true for registered attempt pending verification`() = runTest {
        val credStore = FakeCredStore().also { seedCf(it) }
        val regStore = FakeRegStore()
        regStore.attempts["att_1"] = InstallationAttempt(
            installationAttemptId = "att_1",
            config = InstallationConfig("cf_1", "GW", "rorg-gw"),
            lastCompletedStep = InstallationStep.REGISTER_GATEWAY,
            failedStep = InstallationStep.VERIFY_INSTALLATION,
            accountId = "acc_1",
            workersSubdomain = "sub",
            gatewayId = "gw_1",
            controlKeyId = "ck_1",
            d1DatabaseId = "d1_1",
            workerUrl = "https://rorg-gw.sub.workers.dev",
            migrationApplied = true,
            workerUploaded = true,
            secretsUploaded = true,
            registered = true,
            startedAtEpochMs = 1L,
            updatedAtEpochMs = 1L,
        )
        val orch = InstallationOrchestrator(
            credStore,
            regStore,
            FakeCfClient(),
            FakeGwClient(),
            object : WorkerBundleLoader() {
                override fun load() = WorkerBundle(mapOf("worker.mjs" to "x"), "SELECT 1;")
            },
        )
        val vm = RorgInstallViewModel(CredentialRepository(credStore), regStore, orch)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.canRetryDirectly)
    }

    @Test
    fun `Issue 3 - refresh reloads newly added vault tokens without clobbering user edits`() = runTest {
        val credStore = FakeCredStore()
        val regStore = FakeRegStore()
        val orch = InstallationOrchestrator(
            credStore,
            regStore,
            FakeCfClient(),
            FakeGwClient(),
            object : WorkerBundleLoader() {
                override fun load() = WorkerBundle(mapOf("worker.mjs" to "x"), "SELECT 1;")
            },
        )
        val vm = RorgInstallViewModel(CredentialRepository(credStore), regStore, orch)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.cloudflareCredentials.isEmpty())

        vm.updateWorkerName("custom-gw")
        seedCf(credStore)
        vm.refresh()
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.cloudflareCredentials.size)
        assertEquals("cf_1", vm.uiState.value.selectedCredentialId)
        assertEquals("custom-gw", vm.uiState.value.workerName)
    }

    @Test
    fun `Issue 7 - confirmRemoveGateway enforces revoke-first and allows forced local removal`() = runTest {
        val credStore = FakeCredStore().also { seedCf(it) }
        val regStore = FakeRegStore()
        val gw = GatewayRegistration(
            gatewayId = "gw_rm",
            displayName = "Remove Me",
            baseUrl = "https://gw-rm.sub.workers.dev",
            cloudflareAccountId = "acc_1",
            cloudflareAccountHash = "h",
            cloudflareCredentialId = "cf_1",
            workerName = "gw-rm",
            d1DatabaseId = "d1_rm",
            d1DatabaseName = "db-rm",
            controlKeyId = "ck_rm",
            gatewayVersion = "v1",
            status = GatewayStatus.REGISTERED,
            ownershipVerified = true,
            snapshotsSupported = false,
            registeredAtEpochMs = 1L,
            lastVerifiedAtEpochMs = 1L,
        )
        regStore.regs["gw_rm"] = gw
        regStore.keys["gw_rm:ck_rm"] = ByteArray(32) { 1 }
        regStore.assocs["gw_rm" to "cred_p"] = GatewayCredentialAssociation(
            gatewayId = "gw_rm",
            credentialId = "cred_p",
            canonicalRepoId = "github:acme/repo",
            displayName = "P",
            transferId = "tx_1",
            status = GatewayCredentialStatus.ACTIVE,
            createdAtEpochMs = 1L,
        )
        val offlineClient = object : GatewayProvisioningClient() {
            override suspend fun revokeCredential(baseUrl: String, controlKeyId: String, controlKeyBytes: ByteArray, credentialId: String) =
                ProvisioningClientResult.Failure<RemoteCredentialView>(
                    ProvisioningError(ProvisioningErrorKind.NETWORK_ERROR, "offline", retryable = true),
                )
        }
        val provSvc = CredentialProvisioningService(credStore, regStore, offlineClient)
        val orch = InstallationOrchestrator(
            credStore,
            regStore,
            FakeCfClient(),
            FakeGwClient(),
            object : WorkerBundleLoader() {
                override fun load() = WorkerBundle(mapOf("worker.mjs" to "x"), "SELECT 1;")
            },
            provisioningService = provSvc,
        )
        val vm = RorgInstallViewModel(CredentialRepository(credStore), regStore, orch, provSvc)
        advanceUntilIdle()

        vm.requestRemoveGateway(gw)
        vm.confirmRemoveGateway(forceLocalRemoval = false)
        advanceUntilIdle()
        // Refused local removal until forced
        assertNotNull(regStore.regs["gw_rm"])
        assertNotNull(vm.uiState.value.removePendingWarning)

        vm.confirmRemoveGateway(forceLocalRemoval = true)
        advanceUntilIdle()
        assertNull(regStore.regs["gw_rm"])
        assertTrue(vm.uiState.value.infoBanner.orEmpty().contains("gw-rm"))
    }

    @Test
    fun `Issue 9 - exceptions in storage do not crash and reset loading state`() = runTest {
        val credStore = FakeCredStore().apply { throwOnList = true }
        val regStore = FakeRegStore()
        val orch = InstallationOrchestrator(
            credStore,
            regStore,
            FakeCfClient(),
            FakeGwClient(),
            object : WorkerBundleLoader() {
                override fun load() = WorkerBundle(mapOf("worker.mjs" to "x"), "SELECT 1;")
            },
        )
        val vm = RorgInstallViewModel(CredentialRepository(credStore), regStore, orch)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.loading)
        assertNotNull(vm.uiState.value.lastError)
    }

    @Test
    fun `Issue 11 - auto retries pending revocations when connectivity returns`() = runTest {
        val credStore = FakeCredStore().also { seedCf(it) }
        val regStore = FakeRegStore()
        regStore.regs["gw_1"] = GatewayRegistration(
            gatewayId = "gw_1",
            displayName = "GW1",
            baseUrl = "https://gw1.sub.workers.dev",
            cloudflareAccountId = "acc_1",
            cloudflareAccountHash = "h",
            cloudflareCredentialId = "cf_1",
            workerName = "gw1",
            d1DatabaseId = "d1_1",
            d1DatabaseName = "db1",
            controlKeyId = "ck_1",
            gatewayVersion = "v1",
            status = GatewayStatus.REGISTERED,
            ownershipVerified = true,
            snapshotsSupported = false,
            registeredAtEpochMs = 1L,
            lastVerifiedAtEpochMs = 1L,
        )
        regStore.keys["gw_1:ck_1"] = ByteArray(32) { 1 }
        regStore.assocs["gw_1" to "cred_1"] = GatewayCredentialAssociation(
            gatewayId = "gw_1",
            credentialId = "cred_1",
            canonicalRepoId = "github:acme/repo",
            displayName = "PAT",
            transferId = "tx_1",
            status = GatewayCredentialStatus.REVOCATION_PENDING_SYNC,
            createdAtEpochMs = 1L,
        )
        val provClient = object : GatewayProvisioningClient() {
            override suspend fun revokeCredential(baseUrl: String, controlKeyId: String, controlKeyBytes: ByteArray, credentialId: String) =
                ProvisioningClientResult.Success(
                    RemoteCredentialView(
                        credentialId = credentialId,
                        credentialVersion = 1,
                        canonicalRepoId = "github:acme/repo",
                        displayName = "PAT",
                        tokenType = "fine_grained_pat",
                        expectedPermissions = listOf("contents:read"),
                        status = "REVOKED",
                        probeStatus = "PASSED_PROBES",
                        createdAt = null,
                        updatedAt = null,
                        lastValidatedAt = null,
                        expiresAt = null,
                    ),
                )
        }
        val netFlow = MutableSharedFlow<Unit>()
        val monitor = object : NetworkConnectivityMonitor {
            override fun networkAvailableEvents(): Flow<Unit> = netFlow
        }
        val provSvc = CredentialProvisioningService(credStore, regStore, provClient)
        val orch = InstallationOrchestrator(
            credStore,
            regStore,
            FakeCfClient(),
            FakeGwClient(),
            object : WorkerBundleLoader() {
                override fun load() = WorkerBundle(mapOf("worker.mjs" to "x"), "SELECT 1;")
            },
            provisioningService = provSvc,
        )
        val vm = RorgInstallViewModel(CredentialRepository(credStore), regStore, orch, provSvc, monitor)
        advanceUntilIdle()
        assertEquals(GatewayCredentialStatus.REVOCATION_PENDING_SYNC, regStore.assocs["gw_1" to "cred_1"]?.status)

        netFlow.emit(Unit)
        advanceUntilIdle()
        assertEquals(GatewayCredentialStatus.REVOKED, regStore.assocs["gw_1" to "cred_1"]?.status)
        assertTrue(vm.uiState.value.infoBanner.orEmpty().contains("synced 1 of 1"))
    }
}
