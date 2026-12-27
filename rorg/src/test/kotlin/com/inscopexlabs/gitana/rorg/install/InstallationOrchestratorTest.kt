package com.inscopexlabs.gitana.rorg.install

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
import com.inscopexlabs.gitana.rorg.install.model.InstallationErrorKind
import com.inscopexlabs.gitana.rorg.install.model.InstallationOutcome
import com.inscopexlabs.gitana.rorg.install.model.InstallationStep
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.provision.CredentialProvisioningService
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallationOrchestratorTest {

    private class FakeCredentialStore : CredentialStore() {
        val metas = linkedMapOf<String, CredentialMetadata>()
        val secrets = linkedMapOf<String, String>()

        override suspend fun getMetadata(id: String): CredentialMetadata? = metas[id]
        override suspend fun listMetadata(): List<CredentialMetadata> = metas.values.toList()
        override suspend fun readSecret(id: String): String? = secrets[id]
        override suspend fun save(metadata: CredentialMetadata, secret: String): CredentialMetadata {
            metas[metadata.id] = metadata
            secrets[metadata.id] = secret
            return metadata
        }
    }

    private class FakeRegistrationStore : GatewayRegistrationStore() {
        val registrations = linkedMapOf<String, GatewayRegistration>()
        val attempts = linkedMapOf<String, InstallationAttempt>()
        val controlKeys = linkedMapOf<String, ByteArray>()

        override suspend fun listRegistrations(): List<GatewayRegistration> = registrations.values.toList()
        override suspend fun getRegistration(gatewayId: String): GatewayRegistration? = registrations[gatewayId]
        override suspend fun saveRegistration(registration: GatewayRegistration): GatewayRegistration {
            registrations[registration.gatewayId] = registration
            return registration
        }
        override suspend fun deleteRegistration(gatewayId: String): Boolean =
            registrations.remove(gatewayId) != null

        override suspend fun saveAttempt(attempt: InstallationAttempt): InstallationAttempt {
            attempts[attempt.installationAttemptId] = attempt
            return attempt
        }
        override suspend fun listAttempts(): List<InstallationAttempt> = attempts.values.toList()
        override suspend fun getAttempt(attemptId: String): InstallationAttempt? = attempts[attemptId]
        override suspend fun deleteAttempt(attemptId: String): Boolean =
            attempts.remove(attemptId) != null

        override suspend fun saveControlKey(gatewayId: String, controlKeyId: String, controlKeyBytes: ByteArray) {
            controlKeys["$gatewayId|$controlKeyId"] = controlKeyBytes.copyOf()
        }
        override suspend fun readControlKey(gatewayId: String, controlKeyId: String): ByteArray? =
            controlKeys["$gatewayId|$controlKeyId"]?.copyOf()
        override suspend fun deleteControlKey(gatewayId: String, controlKeyId: String) {
            controlKeys.remove("$gatewayId|$controlKeyId")
        }
    }

    private class FakeBundleLoader : WorkerBundleLoader() {
        override fun load(): WorkerBundle = WorkerBundle(
            modules = mapOf("worker.mjs" to "export default { fetch() {} };"),
            migrationSql = "CREATE TABLE IF NOT EXISTS gateway_meta (id INTEGER PRIMARY KEY);",
        )
    }

    private class FakeCloudflareClient : CloudflareDeploymentClient() {
        var d1CreateCalls = 0
        var migrationCalls = 0
        var uploadCalls = 0
        var uploadedSecrets = mutableMapOf<String, String>()
        var failOnSecretName: String? = null
        var workerAlreadyExists = false
        var databaseInUse = false
        var workersDevEnabled = true
        var hasD1Binding = true
        val lastUploadedWorkerNames = mutableListOf<String>()
        val lastD1Names = mutableListOf<String>()

        override suspend fun listAccounts(apiToken: String) =
            CloudflareResult.Success(listOf(CloudflareAccountInfo("acc_42", "Demo Account")))

        override suspend fun getWorkersSubdomain(apiToken: String, accountId: String) =
            CloudflareResult.Success("demo-sub")

        override suspend fun workerExists(apiToken: String, accountId: String, scriptName: String) =
            CloudflareResult.Success(workerAlreadyExists)

        override suspend fun createOrFindD1Database(apiToken: String, accountId: String, databaseName: String): CloudflareResult<String> {
            d1CreateCalls++
            lastD1Names += databaseName
            return CloudflareResult.Success("d1_uuid_42")
        }

        override suspend fun hasRegisteredGateway(apiToken: String, accountId: String, databaseId: String) =
            CloudflareResult.Success(databaseInUse)

        override suspend fun executeD1Migration(apiToken: String, accountId: String, databaseId: String, statements: List<String>): CloudflareResult<Unit> {
            migrationCalls++
            return CloudflareResult.Success(Unit)
        }

        override suspend fun uploadWorkerModule(apiToken: String, accountId: String, scriptName: String, d1DatabaseId: String, bundle: WorkerBundle): CloudflareResult<Unit> {
            uploadCalls++
            lastUploadedWorkerNames += scriptName
            return CloudflareResult.Success(Unit)
        }

        override suspend fun enableWorkersDevSubdomain(apiToken: String, accountId: String, scriptName: String) =
            CloudflareResult.Success(Unit)

        override suspend fun getWorkerDeploymentMetadata(
            apiToken: String,
            accountId: String,
            scriptName: String,
            expectedWorkersSubdomain: String?,
        ): CloudflareResult<WorkerDeploymentMetadata> = CloudflareResult.Success(
            WorkerDeploymentMetadata(
                scriptName = scriptName,
                hasD1Binding = hasD1Binding,
                d1DatabaseId = "d1_uuid_42",
                compatibilityDate = "2026-12-01",
                workersDevEnabled = workersDevEnabled,
                expectedWorkersDevUrl = expectedWorkersSubdomain?.let { buildWorkersDevUrl(scriptName, it) },
            ),
        )

        override suspend fun uploadWorkerSecret(apiToken: String, accountId: String, scriptName: String, secretName: String, secretValue: String): CloudflareResult<Unit> {
            if (failOnSecretName == secretName) {
                return CloudflareResult.Failure(
                    kind = InstallationErrorKind.NETWORK_ERROR,
                    message = "Simulated secret upload failure",
                    retryable = true,
                )
            }
            uploadedSecrets[secretName] = secretValue
            return CloudflareResult.Success(Unit)
        }
    }

    private class FakeGatewayClient(
        private val accountHashOverride: String? = null,
    ) : GatewayBootstrapClient() {
        var failRegisterOnce = false
        var failRegisterSignature = false
        var registerCalls = 0
        var lastRegisteredGatewayId: String? = null
        var lastRegisteredKeyId: String? = null

        override suspend fun checkHealth(baseUrl: String) =
            GatewayClientResult.Success(GatewayHealthInfo("ok", "v1", snapshotsSupported = false))

        override suspend fun registerGateway(
            baseUrl: String,
            gatewayId: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            bootstrapToken: String,
            clientLabel: String,
            registrationNonce: String,
        ): GatewayClientResult<RegistrationReceipt> {
            registerCalls++
            if (failRegisterOnce) {
                failRegisterOnce = false
                return GatewayClientResult.Failure(
                    kind = InstallationErrorKind.NETWORK_ERROR,
                    message = "Simulated transient error",
                    retryable = true,
                )
            }
            if (failRegisterSignature) {
                return GatewayClientResult.Failure(
                    kind = InstallationErrorKind.REGISTRATION_SIGNATURE_INVALID,
                    message = "Invalid HMAC signature",
                )
            }
            lastRegisteredGatewayId = gatewayId
            lastRegisteredKeyId = controlKeyId
            return GatewayClientResult.Success(
                RegistrationReceipt(gatewayId, controlKeyId, "v1", "2026-12-25T00:00:00Z"),
            )
        }

        override suspend fun verifyIdentity(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
        ) = GatewayClientResult.Success(
            GatewayIdentityInfo(
                gatewayId = lastRegisteredGatewayId ?: "gw_missing",
                apiVersion = "v1",
                cloudflareAccountHash = accountHashOverride ?: InstallationSecretsGenerator.sha256Hex("acc_42"),
                keyVersion = "v1",
                controlKeyId = lastRegisteredKeyId ?: controlKeyId,
                readOnly = true,
                snapshotsSupported = false,
                routes = listOf("direct", "link"),
                serverTime = "2026-12-25T00:00:00Z",
            ),
        )
    }

    private fun seedCloudflareToken(store: FakeCredentialStore): String {
        val id = "cred_cf_1"
        store.metas[id] = CredentialMetadata(
            id = id,
            kind = CredentialKind.CLOUDFLARE_API_TOKEN,
            label = "CF Token",
            status = CredentialStatus.ACTIVE,
            probeStatus = ProbeStatus.PASSED,
            rir006Accepted = true,
            createdAtEpochMs = 1_766_700_000_000L,
            lastValidatedEpochMs = 1_766_700_000_000L,
        )
        store.secrets[id] = "cf-secret-token"
        return id
    }

    @Test
    fun `happy path deploys Worker, uploads 4 secrets, clears KEK and bootstrap, verifies ownership, skips PAT`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val regStore = FakeRegistrationStore()
        val cfClient = FakeCloudflareClient()
        val gwClient = FakeGatewayClient()
        val generated = InstallationSecretsGenerator.generate()

        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = regStore,
            cloudflareClient = cfClient,
            gatewayClient = gwClient,
            bundleLoader = FakeBundleLoader(),
            secretsProvider = { generated },
            clock = { 1_766_700_000_000L },
        )

        val progressSteps = mutableListOf<InstallationStep>()
        val outcome = orchestrator.install(
            config = InstallationConfig(
                cloudflareCredentialId = cfId,
                displayName = "My Gateway",
                workerName = "rorg-my-gw",
            ),
            onProgress = { step, _ -> progressSteps += step },
        )

        assertTrue(outcome is InstallationOutcome.Succeeded)
        val ok = outcome as InstallationOutcome.Succeeded
        assertEquals(generated.gatewayId, ok.registration.gatewayId)
        assertEquals("https://rorg-my-gw.demo-sub.workers.dev", ok.registration.baseUrl)
        assertEquals(GatewayStatus.REGISTERED, ok.registration.status)
        assertTrue(ok.registration.ownershipVerified)
        assertFalse(ok.registration.snapshotsSupported)
        assertTrue(ok.patProvisionSkippedReason.contains("RIR-006"))

        // All 4 Worker Secrets uploaded
        assertEquals(
            setOf(
                InstallationOrchestrator.SECRET_GATEWAY_ID,
                InstallationOrchestrator.SECRET_KEK_V1,
                InstallationOrchestrator.SECRET_BOOTSTRAP_TOKEN_HASH,
                InstallationOrchestrator.SECRET_EXPECTED_CF_ACCOUNT_HASH,
            ),
            cfClient.uploadedSecrets.keys,
        )
        // KEK and bootstrap token wiped from memory
        assertTrue(generated.kekCleared)
        assertTrue(generated.ephemeralCleared)
        assertTrue(generated.kekBytes.all { it == 0.toByte() })
        assertTrue(generated.bootstrapTokenChars.all { it == '\u0000' })
        // Control key stored isolated in Keystore store, attempt checkpoint cleaned up
        assertNotNull(regStore.readControlKey(generated.gatewayId, generated.controlKeyId))
        assertTrue(regStore.attempts.isEmpty())
        assertEquals(InstallationStep.entries, progressSteps)
    }

    @Test
    fun `resumes safely on transient secret failure without duplicate D1 or Worker upload`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val regStore = FakeRegistrationStore()
        val cfClient = FakeCloudflareClient().apply {
            failOnSecretName = InstallationOrchestrator.SECRET_BOOTSTRAP_TOKEN_HASH
        }
        val gwClient = FakeGatewayClient()
        val generated = InstallationSecretsGenerator.generate()

        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = regStore,
            cloudflareClient = cfClient,
            gatewayClient = gwClient,
            bundleLoader = FakeBundleLoader(),
            secretsProvider = { generated },
        )

        val config = InstallationConfig(
            cloudflareCredentialId = cfId,
            displayName = "Retry Gateway",
            workerName = "rorg-retry",
        )
        val first = orchestrator.install(config) as InstallationOutcome.Failed
        assertEquals(InstallationStep.DEPLOY_RESOURCES, first.error.step)
        assertEquals(1, cfClient.d1CreateCalls)
        assertEquals(1, cfClient.uploadCalls)
        assertFalse(generated.kekCleared) // Not cleared until all 4 secrets succeed

        // Retry with same attemptId
        cfClient.failOnSecretName = null
        val second = orchestrator.install(config, resumeAttempt = first.attempt) as InstallationOutcome.Succeeded
        assertEquals(first.attempt.installationAttemptId, second.attemptId)
        assertEquals(generated.gatewayId, second.registration.gatewayId)
        assertEquals(1, cfClient.d1CreateCalls)
        assertEquals(1, cfClient.migrationCalls)
        assertEquals(1, cfClient.uploadCalls)
        assertTrue(generated.ephemeralCleared)
    }

    @Test
    fun `rotateBootstrapToken after step 5 failure updates only bootstrap hash and preserves gatewayId`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val regStore = FakeRegistrationStore()
        val cfClient = FakeCloudflareClient()
        val gwClient = FakeGatewayClient().apply { failRegisterOnce = true }

        val firstSecrets = InstallationSecretsGenerator.generate()
        val secondSecrets = InstallationSecretsGenerator.generate()
        var callIndex = 0
        val provider = { if (callIndex++ == 0) firstSecrets else secondSecrets }

        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = regStore,
            cloudflareClient = cfClient,
            gatewayClient = gwClient,
            bundleLoader = FakeBundleLoader(),
            secretsProvider = provider,
        )

        val config = InstallationConfig(
            cloudflareCredentialId = cfId,
            displayName = "Rotate Gateway",
            workerName = "rorg-rotate",
        )
        val failed = orchestrator.install(config) as InstallationOutcome.Failed
        assertEquals(InstallationStep.REGISTER_GATEWAY, failed.error.step)
        val originalKek = cfClient.uploadedSecrets[InstallationOrchestrator.SECRET_KEK_V1]

        // Simulate app restart losing in-memory bootstrap token
        orchestrator.clearSessionSecrets()
        assertFalse(orchestrator.canRetryRegistrationDirectly(failed.attempt.installationAttemptId))

        // Retrying without rotation must fail closed with guidance
        val blocked = orchestrator.install(config, resumeAttempt = failed.attempt) as InstallationOutcome.Failed
        assertEquals(InstallationStep.REGISTER_GATEWAY, blocked.error.step)

        // Rotate bootstrap token only — KEK and gatewayId stay identical
        val recovered = orchestrator.install(
            config = config,
            resumeAttempt = blocked.attempt,
            rotateBootstrapToken = true,
        ) as InstallationOutcome.Succeeded
        assertEquals(firstSecrets.gatewayId, recovered.registration.gatewayId)
        assertEquals(originalKek, cfClient.uploadedSecrets[InstallationOrchestrator.SECRET_KEK_V1])
        assertEquals(
            secondSecrets.bootstrapTokenHash,
            cfClient.uploadedSecrets[InstallationOrchestrator.SECRET_BOOTSTRAP_TOKEN_HASH],
        )
    }

    @Test
    fun `fails closed on invalid registration signature and on ownership account hash mismatch`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val regStore = FakeRegistrationStore()

        val sigFailOrch = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = regStore,
            cloudflareClient = FakeCloudflareClient(),
            gatewayClient = FakeGatewayClient().apply { failRegisterSignature = true },
            bundleLoader = FakeBundleLoader(),
        )
        val sigOutcome = sigFailOrch.install(
            InstallationConfig(cfId, "Bad Sig", "rorg-bad-sig"),
        ) as InstallationOutcome.Failed
        assertEquals(InstallationErrorKind.REGISTRATION_SIGNATURE_INVALID, sigOutcome.error.kind)
        assertTrue(regStore.registrations.isEmpty())

        val ownershipFailOrch = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = FakeRegistrationStore(),
            cloudflareClient = FakeCloudflareClient(),
            gatewayClient = FakeGatewayClient(accountHashOverride = "wrong_hash"),
            bundleLoader = FakeBundleLoader(),
        )
        val ownOutcome = ownershipFailOrch.install(
            InstallationConfig(cfId, "Bad Owner", "rorg-bad-owner"),
        ) as InstallationOutcome.Failed
        assertEquals(InstallationErrorKind.OWNERSHIP_MISMATCH, ownOutcome.error.kind)
        assertNull(ownOutcome.attempt.patProvisionSkippedReason)
    }

    @Test
    fun `rejects taken worker name unless allowUpdateExistingWorker is enabled`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val cfClient = FakeCloudflareClient().apply { workerAlreadyExists = true }
        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = FakeRegistrationStore(),
            cloudflareClient = cfClient,
            gatewayClient = FakeGatewayClient(),
            bundleLoader = FakeBundleLoader(),
        )
        val failed = orchestrator.install(
            InstallationConfig(cfId, "Taken", "rorg-existing"),
        ) as InstallationOutcome.Failed
        assertEquals(InstallationErrorKind.WORKER_NAME_TAKEN, failed.error.kind)
        assertEquals(0, cfClient.uploadCalls)
    }

    @Test
    fun `Issue 1 - resumes directly to verification after registration and app restart`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val regStore = FakeRegistrationStore()
        val cfClient = FakeCloudflareClient().apply { workersDevEnabled = false }
        val gwClient = FakeGatewayClient()
        val generated = InstallationSecretsGenerator.generate()

        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = regStore,
            cloudflareClient = cfClient,
            gatewayClient = gwClient,
            bundleLoader = FakeBundleLoader(),
            secretsProvider = { generated },
        )
        val config = InstallationConfig(cfId, "PostReg", "rorg-post-reg")
        val failed = orchestrator.install(config) as InstallationOutcome.Failed
        assertEquals(InstallationStep.VERIFY_INSTALLATION, failed.error.step)
        assertTrue(failed.attempt.registered)

        // Simulate restart: session secrets are gone, control key is already persisted
        orchestrator.clearSessionSecrets()
        cfClient.workersDevEnabled = true
        val resumed = orchestrator.install(config, resumeAttempt = failed.attempt) as InstallationOutcome.Succeeded
        assertEquals(generated.gatewayId, resumed.registration.gatewayId)
        assertEquals(1, cfClient.uploadCalls) // Did not re-upload Worker
        assertEquals(1, gwClient.registerCalls) // Did not re-register
    }

    @Test
    fun `Issue 2 - existing worker without local registration stops even when allowUpdateExistingWorker is true`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val cfClient = FakeCloudflareClient().apply { workerAlreadyExists = true }
        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = FakeRegistrationStore(),
            cloudflareClient = cfClient,
            gatewayClient = FakeGatewayClient(),
            bundleLoader = FakeBundleLoader(),
        )
        val failed = orchestrator.install(
            InstallationConfig(cfId, "Orphan", "rorg-orphan"),
            allowUpdateExistingWorker = true,
        ) as InstallationOutcome.Failed
        assertEquals(InstallationErrorKind.WORKER_NAME_TAKEN, failed.error.kind)
        assertEquals(0, cfClient.d1CreateCalls)
        assertEquals(0, cfClient.uploadCalls)
        assertTrue(cfClient.uploadedSecrets.isEmpty())
    }

    @Test
    fun `Issue 2 - existing worker with local registration performs code-only redeploy without overwriting secrets`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val regStore = FakeRegistrationStore()
        val existingKey = ByteArray(32) { 7 }
        regStore.saveControlKey("gw_existing", "ck_existing", existingKey)
        regStore.saveRegistration(
            GatewayRegistration(
                gatewayId = "gw_existing",
                displayName = "Old Name",
                baseUrl = "https://rorg-redeploy.demo-sub.workers.dev",
                cloudflareAccountId = "acc_42",
                cloudflareAccountHash = InstallationSecretsGenerator.sha256Hex("acc_42"),
                cloudflareCredentialId = cfId,
                workerName = "rorg-redeploy",
                d1DatabaseId = "d1_uuid_42",
                d1DatabaseName = "rorg-state",
                controlKeyId = "ck_existing",
                gatewayVersion = "v1",
                status = GatewayStatus.REGISTERED,
                ownershipVerified = true,
                snapshotsSupported = false,
                registeredAtEpochMs = 100L,
                lastVerifiedAtEpochMs = 100L,
            ),
        )
        val cfClient = FakeCloudflareClient().apply { workerAlreadyExists = true }
        val gwClient = FakeGatewayClient().apply {
            lastRegisteredGatewayId = "gw_existing"
            lastRegisteredKeyId = "ck_existing"
        }
        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = regStore,
            cloudflareClient = cfClient,
            gatewayClient = gwClient,
            bundleLoader = FakeBundleLoader(),
        )
        val ok = orchestrator.install(
            InstallationConfig(cfId, "Updated Name", "rorg-redeploy"),
            allowUpdateExistingWorker = true,
        ) as InstallationOutcome.Succeeded
        assertTrue(ok.codeOnlyRedeploy)
        assertEquals("gw_existing", ok.registration.gatewayId)
        assertEquals("ck_existing", ok.registration.controlKeyId)
        assertEquals(100L, ok.registration.registeredAtEpochMs)
        assertEquals(1, cfClient.migrationCalls)
        assertEquals(1, cfClient.uploadCalls)
        assertTrue("Secrets must never be overwritten on code-only redeploy", cfClient.uploadedSecrets.isEmpty())
        assertEquals(0, gwClient.registerCalls)
    }

    @Test
    fun `Issue 2 - recovers when registerGateway response is lost using saved control key`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val regStore = FakeRegistrationStore()
        val generated = InstallationSecretsGenerator.generate()
        val gwClient = FakeGatewayClient().apply {
            failRegisterOnce = true
            // Server actually persisted registration before network dropped
            lastRegisteredGatewayId = generated.gatewayId
            lastRegisteredKeyId = generated.controlKeyId
        }
        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = regStore,
            cloudflareClient = FakeCloudflareClient(),
            gatewayClient = gwClient,
            bundleLoader = FakeBundleLoader(),
            secretsProvider = { generated },
        )
        val ok = orchestrator.install(
            InstallationConfig(cfId, "Lost201", "rorg-lost201"),
        ) as InstallationOutcome.Succeeded
        assertEquals(generated.gatewayId, ok.registration.gatewayId)
        assertTrue(generated.ephemeralCleared)
    }

    @Test
    fun `Issue 4 - step 7 runs optional PAT provisioning and keeps gateway succeeded when blocked by RIR-006`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        credStore.metas["cred_pat_1"] = CredentialMetadata(
            id = "cred_pat_1",
            kind = CredentialKind.GITHUB_FINE_GRAINED_PAT,
            label = "Repo PAT",
            repoId = "acme/repo",
            canonicalRepoId = "github:acme/repo",
            status = CredentialStatus.ACTIVE,
            probeStatus = ProbeStatus.PARTIAL,
            rir006Accepted = false,
            rir006ProbesVerified = false,
            createdAtEpochMs = 1_766_700_000_000L,
        )
        credStore.secrets["cred_pat_1"] = "github_pat_" + "A".repeat(40)
        val regStore = FakeRegistrationStore()
        val provService = CredentialProvisioningService(credStore, regStore)
        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = regStore,
            cloudflareClient = FakeCloudflareClient(),
            gatewayClient = FakeGatewayClient(),
            bundleLoader = FakeBundleLoader(),
            provisioningService = provService,
        )
        val ok = orchestrator.install(
            InstallationConfig(
                cloudflareCredentialId = cfId,
                displayName = "With PAT",
                workerName = "rorg-with-pat",
                selectedPatCredentialIds = listOf("cred_pat_1"),
                confirmedPatRepos = mapOf("cred_pat_1" to "github:acme/repo"),
            ),
        ) as InstallationOutcome.Succeeded
        assertEquals(1, ok.patProvisionOutcomes.size)
        assertEquals("BLOCKED_RIR006", ok.patProvisionOutcomes.first().status)
        assertTrue(ok.patProvisionSkippedReason.contains("1 blocked"))
    }

    @Test
    fun `Issue 10 - retry before upload respects edited worker and D1 names`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val cfClient = FakeCloudflareClient().apply { workerAlreadyExists = true }
        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = FakeRegistrationStore(),
            cloudflareClient = cfClient,
            gatewayClient = FakeGatewayClient(),
            bundleLoader = FakeBundleLoader(),
        )
        val failed = orchestrator.install(
            InstallationConfig(cfId, "Edit Test", "rorg-taken", d1DatabaseName = "old-db"),
        ) as InstallationOutcome.Failed
        assertEquals(InstallationErrorKind.WORKER_NAME_TAKEN, failed.error.kind)

        cfClient.workerAlreadyExists = false
        val ok = orchestrator.install(
            config = InstallationConfig(cfId, "Edit Test", "rorg-renamed", d1DatabaseName = "new-db"),
            resumeAttempt = failed.attempt,
        ) as InstallationOutcome.Succeeded
        assertEquals("rorg-renamed", ok.registration.workerName)
        assertEquals("new-db", ok.registration.d1DatabaseName)
        assertEquals("https://rorg-renamed.demo-sub.workers.dev", ok.registration.baseUrl)
        assertEquals(listOf("rorg-renamed"), cfClient.lastUploadedWorkerNames)
        assertEquals(listOf("new-db"), cfClient.lastD1Names)
    }

    @Test
    fun `Issue 12 - fails verification when Cloudflare deployment metadata lacks D1 binding`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val cfClient = FakeCloudflareClient().apply { hasD1Binding = false }
        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = FakeRegistrationStore(),
            cloudflareClient = cfClient,
            gatewayClient = FakeGatewayClient(),
            bundleLoader = FakeBundleLoader(),
        )
        val failed = orchestrator.install(
            InstallationConfig(cfId, "No D1", "rorg-nod1"),
        ) as InstallationOutcome.Failed
        assertEquals(InstallationStep.VERIFY_INSTALLATION, failed.error.step)
        assertEquals(InstallationErrorKind.OWNERSHIP_MISMATCH, failed.error.kind)
    }

    @Test
    fun `closeout - refuses a D1 database that already belongs to a gateway before touching secrets`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val cfClient = FakeCloudflareClient().apply { databaseInUse = true }
        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = FakeRegistrationStore(),
            cloudflareClient = cfClient,
            gatewayClient = FakeGatewayClient(),
            bundleLoader = FakeBundleLoader(),
        )
        val failed = orchestrator.install(
            InstallationConfig(cfId, "Second", "rorg-second"),
        ) as InstallationOutcome.Failed
        assertEquals(InstallationErrorKind.INVALID_CONFIG, failed.error.kind)
        assertEquals(0, cfClient.uploadCalls)
        assertTrue(cfClient.uploadedSecrets.isEmpty())
    }

    @Test
    fun `closeout - resume accepts the resolved account id when none was selected`() = runTest {
        val credStore = FakeCredentialStore()
        val cfId = seedCloudflareToken(credStore)
        val orchestrator = InstallationOrchestrator(
            credentialStore = credStore,
            registrationStore = FakeRegistrationStore(),
            cloudflareClient = FakeCloudflareClient(),
            gatewayClient = FakeGatewayClient().apply { failRegisterOnce = true },
            bundleLoader = FakeBundleLoader(),
        )
        val config = InstallationConfig(cfId, "Resume", "rorg-resume")
        val failed = orchestrator.install(config) as InstallationOutcome.Failed
        val ok = orchestrator.install(
            config = config.copy(selectedAccountId = "acc_42"),
            resumeAttempt = failed.attempt,
        )
        assertTrue(ok is InstallationOutcome.Succeeded)
    }
}
