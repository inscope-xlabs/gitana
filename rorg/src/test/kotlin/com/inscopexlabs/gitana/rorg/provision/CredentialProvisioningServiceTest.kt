package com.inscopexlabs.gitana.rorg.provision

import com.inscopexlabs.gitana.rorg.install.client.GatewayBootstrapClient
import com.inscopexlabs.gitana.rorg.install.client.GatewayClientResult
import com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator
import com.inscopexlabs.gitana.rorg.install.model.GatewayHealthInfo
import com.inscopexlabs.gitana.rorg.install.model.GatewayIdentityInfo
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.model.InstallationErrorKind
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.TransferGateDecision
import com.inscopexlabs.gitana.rorg.provision.client.GatewayProvisioningClient
import com.inscopexlabs.gitana.rorg.provision.client.ProvisioningClientResult
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialAssociation
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialStatus
import com.inscopexlabs.gitana.rorg.provision.model.OwnershipVerificationOutcome
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningError
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningErrorKind
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningOutcome
import com.inscopexlabs.gitana.rorg.provision.model.RemoteCredentialView
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialProvisioningServiceTest {

    private val nowMs = 1_760_000_000_000L
    private val gatewayId = "gw_test_1"
    private val controlKeyId = "ck_test_1"
    private val cfAccountId = "cf_acct_123456"
    private val cfAccountHash = InstallationSecretsGenerator.sha256Hex(cfAccountId)
    private val repoGitana = "github:inscopexlabs/gitana"
    private val repoOther = "github:octocat/hello-world"
    private val pat1 = "github_pat_" + "A".repeat(40)
    private val pat2 = "github_pat_" + "B".repeat(40)

    private class FakeCredentialStore : CredentialStore() {
        val metadata = linkedMapOf<String, CredentialMetadata>()
        val secrets = linkedMapOf<String, String>()
        var readSecretCalls = 0

        override suspend fun listMetadata(): List<CredentialMetadata> = metadata.values.toList()
        override suspend fun getMetadata(id: String): CredentialMetadata? = metadata[id]
        override suspend fun readSecret(id: String): String? {
            readSecretCalls++
            return secrets[id]
        }

        fun put(meta: CredentialMetadata, secret: String) {
            metadata[meta.id] = meta
            secrets[meta.id] = secret
        }
    }

    private class FakeGatewayRegistrationStore : GatewayRegistrationStore() {
        private val grants = linkedMapOf<String, com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord>()
        override suspend fun listGrants(taskId: String?, gatewayId: String?) = grants.values.filter {
            (taskId == null || it.taskId == taskId) && (gatewayId == null || it.gatewayId == gatewayId)
        }
        override suspend fun saveGrant(grant: com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord) = grant.also { grants[it.grantId] = it }
        val registrations = linkedMapOf<String, GatewayRegistration>()
        val controlKeys = linkedMapOf<String, ByteArray>()
        val associations = linkedMapOf<Pair<String, String>, GatewayCredentialAssociation>()

        override suspend fun listRegistrations(): List<GatewayRegistration> = registrations.values.toList()
        override suspend fun getRegistration(gatewayId: String): GatewayRegistration? = registrations[gatewayId]
        override suspend fun saveRegistration(registration: GatewayRegistration): GatewayRegistration {
            registrations[registration.gatewayId] = registration
            return registration
        }

        override suspend fun saveControlKey(gatewayId: String, controlKeyId: String, controlKeyBytes: ByteArray) {
            controlKeys["$gatewayId:$controlKeyId"] = controlKeyBytes.copyOf()
        }

        override suspend fun readControlKey(gatewayId: String, controlKeyId: String): ByteArray? =
            controlKeys["$gatewayId:$controlKeyId"]?.copyOf()

        override suspend fun listAssociations(gatewayId: String?): List<GatewayCredentialAssociation> =
            associations.values.filter { gatewayId == null || it.gatewayId == gatewayId }

        override suspend fun getAssociation(gatewayId: String, credentialId: String): GatewayCredentialAssociation? =
            associations[gatewayId to credentialId]

        override suspend fun saveAssociation(association: GatewayCredentialAssociation): GatewayCredentialAssociation {
            val existing = associations[association.gatewayId to association.credentialId]
            if (existing != null) {
                require(existing.canonicalRepoId == association.canonicalRepoId) {
                    "Immutable canonicalRepoId violation"
                }
            }
            associations[association.gatewayId to association.credentialId] = association
            return association
        }

        override suspend fun revokeLocalGrantsForCredential(
            gatewayId: String,
            credentialId: String,
            onlyBelowVersion: Int?,
        ): Int = 0
    }

    private class FakeProvisioningClient : GatewayProvisioningClient() {
        var provisionCalls = 0
        var replaceCalls = 0
        var validateCalls = 0
        var revokeCalls = 0
        var listCalls = 0
        val seenTransferIds = mutableListOf<String>()

        var onProvision: (String, String, String) -> ProvisioningClientResult<RemoteCredentialView> =
            { id, repo, _ ->
                ProvisioningClientResult.Success(remoteView(id, repo, status = "ACTIVE", version = 1))
            }
        var onReplace: (String, String, String) -> ProvisioningClientResult<RemoteCredentialView> =
            { id, repo, _ ->
                ProvisioningClientResult.Success(
                    remoteView(id, repo, status = "ACTIVE", version = 2, revokedGrants = 2),
                )
            }
        var onValidate: (String) -> ProvisioningClientResult<RemoteCredentialView> =
            { id ->
                ProvisioningClientResult.Success(remoteView(id, repo = "github:inscopexlabs/gitana", status = "ACTIVE"))
            }
        var onRevoke: (String) -> ProvisioningClientResult<RemoteCredentialView> =
            { id ->
                ProvisioningClientResult.Success(
                    remoteView(id, repo = "github:inscopexlabs/gitana", status = "REVOKED", revokedGrants = 1),
                )
            }
        var onList: () -> ProvisioningClientResult<List<RemoteCredentialView>> = {
            ProvisioningClientResult.Success(emptyList())
        }

        override suspend fun provisionCredential(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            credentialId: String,
            canonicalRepoId: String,
            displayName: String,
            tokenType: String,
            patValue: String,
            expectedPermissions: List<String>,
            expiresAtIso: String?,
            transferId: String,
        ): ProvisioningClientResult<RemoteCredentialView> {
            provisionCalls++
            seenTransferIds.add(transferId)
            return onProvision(credentialId, canonicalRepoId, transferId)
        }

        override suspend fun replaceCredential(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            credentialId: String,
            canonicalRepoId: String,
            displayName: String,
            tokenType: String,
            patValue: String,
            expectedPermissions: List<String>,
            expiresAtIso: String?,
            transferId: String,
        ): ProvisioningClientResult<RemoteCredentialView> {
            replaceCalls++
            seenTransferIds.add(transferId)
            return onReplace(credentialId, canonicalRepoId, transferId)
        }

        override suspend fun validateCredential(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            credentialId: String,
        ): ProvisioningClientResult<RemoteCredentialView> {
            validateCalls++
            return onValidate(credentialId)
        }

        override suspend fun revokeCredential(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            credentialId: String,
        ): ProvisioningClientResult<RemoteCredentialView> {
            revokeCalls++
            return onRevoke(credentialId)
        }

        override suspend fun listCredentials(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
        ): ProvisioningClientResult<List<RemoteCredentialView>> {
            listCalls++
            return onList()
        }
    }

    private class FakeBootstrapClient : GatewayBootstrapClient() {
        var healthResult: GatewayClientResult<GatewayHealthInfo> =
            GatewayClientResult.Success(GatewayHealthInfo("ok", "v1", false))
        var identityResult: GatewayClientResult<GatewayIdentityInfo>? = null

        override suspend fun checkHealth(baseUrl: String): GatewayClientResult<GatewayHealthInfo> = healthResult

        override suspend fun verifyIdentity(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
        ): GatewayClientResult<GatewayIdentityInfo> = identityResult!!
    }

    private fun registeredGateway(verified: Boolean = true) = GatewayRegistration(
        gatewayId = gatewayId,
        displayName = "Test Gateway",
        baseUrl = "https://rorg-gw.example.workers.dev",
        cloudflareAccountId = cfAccountId,
        cloudflareAccountHash = cfAccountHash,
        cloudflareCredentialId = "cf_cred_1",
        workerName = "rorg-gw-1",
        d1DatabaseId = "db_1",
        d1DatabaseName = "rorg-state",
        controlKeyId = controlKeyId,
        gatewayVersion = "v1",
        status = GatewayStatus.REGISTERED,
        ownershipVerified = verified,
        snapshotsSupported = false,
        registeredAtEpochMs = nowMs - 10_000L,
        lastVerifiedAtEpochMs = nowMs - 10_000L,
    )

    private fun patMeta(
        id: String,
        repo: String = repoGitana,
        rir006ProbesVerified: Boolean = true,
        rir006Accepted: Boolean = true,
        status: CredentialStatus = CredentialStatus.ACTIVE,
    ) = CredentialMetadata(
        id = id,
        kind = CredentialKind.GITHUB_FINE_GRAINED_PAT,
        label = "label-$id",
        repoId = repo,
        canonicalRepoId = repo,
        status = status,
        probeStatus = if (rir006ProbesVerified) ProbeStatus.PASSED else ProbeStatus.PARTIAL,
        rir006Accepted = rir006Accepted,
        rir006ProbesVerified = rir006ProbesVerified,
        createdAtEpochMs = nowMs - 5_000L,
    )

    private suspend fun setupHarness(
        verified: Boolean = true,
    ): Quad {
        val creds = FakeCredentialStore()
        val regs = FakeGatewayRegistrationStore()
        val provClient = FakeProvisioningClient()
        val bootClient = FakeBootstrapClient()
        var seq = 0
        regs.saveRegistration(registeredGateway(verified = verified))
        regs.saveControlKey(gatewayId, controlKeyId, ByteArray(32) { 0x42 })
        bootClient.identityResult = GatewayClientResult.Success(
            GatewayIdentityInfo(
                gatewayId = gatewayId,
                apiVersion = "v1",
                cloudflareAccountHash = cfAccountHash,
                keyVersion = "v1",
                controlKeyId = controlKeyId,
                readOnly = true,
                snapshotsSupported = false,
                routes = listOf("/v1/repo", "/v1/l"),
                serverTime = "2026-12-25T00:00:00Z",
            ),
        )
        val service = CredentialProvisioningService(
            credentialStore = creds,
            registrationStore = regs,
            provisioningClient = provClient,
            bootstrapClient = bootClient,
            clock = { nowMs },
            transferIdProvider = { "tx_${++seq}" },
        )
        return Quad(creds, regs, provClient, bootClient, service)
    }

    private data class Quad(
        val creds: FakeCredentialStore,
        val regs: FakeGatewayRegistrationStore,
        val provClient: FakeProvisioningClient,
        val bootClient: FakeBootstrapClient,
        val service: CredentialProvisioningService,
    )

    companion object {
        private fun remoteView(
            id: String,
            repo: String,
            status: String = "ACTIVE",
            version: Int = 1,
            revokedGrants: Int = 0,
        ) = RemoteCredentialView(
            credentialId = id,
            credentialVersion = version,
            canonicalRepoId = repo,
            displayName = "display-$id",
            tokenType = "fine_grained_pat",
            expectedPermissions = listOf("contents:read"),
            status = status,
            probeStatus = "PASSED_PROBES",
            createdAt = "2026-12-25T00:00:00Z",
            updatedAt = "2026-12-25T00:01:00Z",
            lastValidatedAt = "2026-12-25T00:01:00Z",
            expiresAt = null,
            revokedGrants = revokedGrants,
        )
    }

    @Test
    fun blocksProvisioningFailClosedWhenRir006UnverifiedWithoutReadingSecretOrCallingHttp() = runTest {
        val h = setupHarness()
        h.creds.put(patMeta("cred_1", rir006ProbesVerified = false, rir006Accepted = true), pat1)

        val outcome = h.service.provisionCredential(gatewayId, "cred_1", repoGitana)
        assertTrue(outcome is ProvisioningOutcome.Blocked)
        assertEquals(TransferGateDecision.BLOCKED_RIR006_UNVERIFIED, (outcome as ProvisioningOutcome.Blocked).gateDecision)
        assertEquals(0, h.creds.readSecretCalls)
        assertEquals(0, h.provClient.provisionCalls)
    }

    @Test
    fun blocksProvisioningWhenOwnerAttestationMissingWithoutReadingSecretOrCallingHttp() = runTest {
        val h = setupHarness()
        h.creds.put(patMeta("cred_1", rir006ProbesVerified = true, rir006Accepted = false), pat1)

        val outcome = h.service.provisionCredential(gatewayId, "cred_1", repoGitana)
        assertTrue(outcome is ProvisioningOutcome.Blocked)
        assertEquals(
            TransferGateDecision.BLOCKED_OWNER_ATTESTATION_REQUIRED,
            (outcome as ProvisioningOutcome.Blocked).gateDecision,
        )
        assertEquals(0, h.creds.readSecretCalls)
        assertEquals(0, h.provClient.provisionCalls)
    }

    @Test
    fun enforcesRepoConfirmationAndIsolatesMultiRepoAssociations() = runTest {
        val h = setupHarness()
        h.creds.put(patMeta("cred_gitana", repo = repoGitana), pat1)
        h.creds.put(patMeta("cred_other", repo = repoOther), pat2)

        val mismatch = h.service.provisionCredential(gatewayId, "cred_gitana", repoOther)
        assertTrue(mismatch is ProvisioningOutcome.Failed)
        assertEquals(ProvisioningErrorKind.REPO_MISMATCH, (mismatch as ProvisioningOutcome.Failed).error.kind)
        assertEquals(0, h.provClient.provisionCalls)

        assertTrue(h.service.provisionCredential(gatewayId, "cred_gitana", repoGitana) is ProvisioningOutcome.Succeeded)
        assertTrue(h.service.provisionCredential(gatewayId, "cred_other", repoOther) is ProvisioningOutcome.Succeeded)

        assertEquals(
            listOf("cred_gitana"),
            h.service.listEligibleAssociationsForRepo(gatewayId, repoGitana).map { it.credentialId },
        )
        assertEquals(
            listOf("cred_other"),
            h.service.listEligibleAssociationsForRepo(gatewayId, repoOther).map { it.credentialId },
        )
    }

    @Test
    fun reusesTransferIdOnPendingTransferRetryAndRefusesOverwriteWhenActive() = runTest {
        val h = setupHarness()
        h.creds.put(patMeta("cred_1"), pat1)
        h.provClient.onProvision = { _, _, _ ->
            ProvisioningClientResult.Failure(
                ProvisioningError(ProvisioningErrorKind.NETWORK_ERROR, "offline", retryable = true),
            )
        }

        val first = h.service.provisionCredential(gatewayId, "cred_1", repoGitana)
        assertTrue(first is ProvisioningOutcome.Failed)
        assertEquals(
            GatewayCredentialStatus.PENDING_TRANSFER,
            h.regs.getAssociation(gatewayId, "cred_1")?.status,
        )

        h.provClient.onProvision = { id, repo, _ ->
            ProvisioningClientResult.Success(remoteView(id, repo, status = "ACTIVE", version = 1))
        }
        val retry = h.service.provisionCredential(gatewayId, "cred_1", repoGitana)
        assertTrue(retry is ProvisioningOutcome.Succeeded)
        assertEquals(listOf("tx_1", "tx_1"), h.provClient.seenTransferIds)

        val duplicate = h.service.provisionCredential(gatewayId, "cred_1", repoGitana)
        assertTrue(duplicate is ProvisioningOutcome.Failed)
        assertEquals(ProvisioningErrorKind.CREDENTIAL_EXISTS, (duplicate as ProvisioningOutcome.Failed).error.kind)
    }

    @Test
    fun replacesCredentialAndBumpsVersionWhilePreservingOldStateOnFailure() = runTest {
        val h = setupHarness()
        h.creds.put(patMeta("cred_1"), pat1)
        h.creds.put(patMeta("cred_1_new"), pat2)
        assertTrue(h.service.provisionCredential(gatewayId, "cred_1", repoGitana) is ProvisioningOutcome.Succeeded)

        h.provClient.onReplace = { _, _, _ ->
            ProvisioningClientResult.Failure(
                ProvisioningError(ProvisioningErrorKind.PAT_VALIDATION_FAILED, "bad token"),
            )
        }
        val failed = h.service.replaceCredential(gatewayId, "cred_1", "cred_1_new", repoGitana)
        assertTrue(failed is ProvisioningOutcome.Failed)
        assertEquals(1, h.regs.getAssociation(gatewayId, "cred_1")?.credentialVersion)
        assertEquals(GatewayCredentialStatus.ACTIVE, h.regs.getAssociation(gatewayId, "cred_1")?.status)

        h.provClient.onReplace = { id, repo, _ ->
            ProvisioningClientResult.Success(remoteView(id, repo, status = "ACTIVE", version = 2, revokedGrants = 3))
        }
        val succeeded = h.service.replaceCredential(gatewayId, "cred_1", "cred_1_new", repoGitana)
        assertTrue(succeeded is ProvisioningOutcome.Succeeded)
        assertEquals(3, (succeeded as ProvisioningOutcome.Succeeded).revokedGrants)
        assertEquals(2, h.regs.getAssociation(gatewayId, "cred_1")?.credentialVersion)
    }

    @Test
    fun validateMarksValidationFailedWhenGatewayReportsPatInvalid() = runTest {
        val h = setupHarness()
        h.creds.put(patMeta("cred_1"), pat1)
        assertTrue(h.service.provisionCredential(gatewayId, "cred_1", repoGitana) is ProvisioningOutcome.Succeeded)

        h.provClient.onValidate = {
            ProvisioningClientResult.Failure(
                ProvisioningError(ProvisioningErrorKind.PAT_VALIDATION_FAILED, "revoked upstream"),
            )
        }
        val outcome = h.service.validateRemoteCredential(gatewayId, "cred_1")
        assertTrue(outcome is ProvisioningOutcome.Failed)
        assertEquals(
            GatewayCredentialStatus.VALIDATION_FAILED,
            h.regs.getAssociation(gatewayId, "cred_1")?.status,
        )
        assertTrue(h.service.listEligibleAssociationsForRepo(gatewayId, repoGitana).isEmpty())
    }

    @Test
    fun offlineRevokeMarksPendingSyncPreservedBySyncAndClearedByRetry() = runTest {
        val h = setupHarness()
        h.creds.put(patMeta("cred_1"), pat1)
        assertTrue(h.service.provisionCredential(gatewayId, "cred_1", repoGitana) is ProvisioningOutcome.Succeeded)

        h.provClient.onRevoke = {
            ProvisioningClientResult.Failure(
                ProvisioningError(ProvisioningErrorKind.NETWORK_ERROR, "offline", retryable = true),
            )
        }
        val offline = h.service.revokeCredential(gatewayId, "cred_1")
        assertTrue(offline is ProvisioningOutcome.PendingOfflineSync)
        assertEquals(
            GatewayCredentialStatus.REVOCATION_PENDING_SYNC,
            h.regs.getAssociation(gatewayId, "cred_1")?.status,
        )
        assertTrue(h.service.listEligibleAssociationsForRepo(gatewayId, repoGitana).isEmpty())

        // Remote still says ACTIVE, but local REVOCATION_PENDING_SYNC must NOT be clobbered.
        h.provClient.onList = {
            ProvisioningClientResult.Success(listOf(remoteView("cred_1", repoGitana, status = "ACTIVE", version = 1)))
        }
        val synced = h.service.syncCredentialsFromGateway(gatewayId)
        assertEquals(null, synced.error)
        assertEquals(
            GatewayCredentialStatus.REVOCATION_PENDING_SYNC,
            h.regs.getAssociation(gatewayId, "cred_1")?.status,
        )

        // Back online -> retry completes revocation.
        h.provClient.onRevoke = { id ->
            ProvisioningClientResult.Success(remoteView(id, repoGitana, status = "REVOKED", revokedGrants = 1))
        }
        val retried = h.service.retryPendingRevocations(gatewayId)
        assertEquals(1, retried.size)
        assertTrue(retried[0] is ProvisioningOutcome.Succeeded)
        assertEquals(GatewayCredentialStatus.REVOKED, h.regs.getAssociation(gatewayId, "cred_1")?.status)
    }

    @Test
    fun verifyGatewayOwnershipEnforcesAccountHashReadOnlyAndNoSnapshots() = runTest {
        val h = setupHarness(verified = false)
        val ok = h.service.verifyGatewayOwnership(gatewayId)
        assertTrue(ok is OwnershipVerificationOutcome.Verified)
        assertTrue(h.regs.getRegistration(gatewayId)!!.ownershipVerified)

        // Mismatch: snapshotsSupported = true must fail closed and flip ownershipVerified = false.
        h.bootClient.identityResult = GatewayClientResult.Success(
            GatewayIdentityInfo(
                gatewayId = gatewayId,
                apiVersion = "v1",
                cloudflareAccountHash = cfAccountHash,
                keyVersion = "v1",
                controlKeyId = controlKeyId,
                readOnly = true,
                snapshotsSupported = true,
                routes = listOf("/v1/repo", "/v1/l"),
                serverTime = "2026-12-25T00:00:00Z",
            ),
        )
        val badCaps = h.service.verifyGatewayOwnership(gatewayId)
        assertTrue(badCaps is OwnershipVerificationOutcome.Failed)
        assertFalse(h.regs.getRegistration(gatewayId)!!.ownershipVerified)

        // Health unreachable marks UNREACHABLE.
        h.bootClient.healthResult = GatewayClientResult.Failure(
            kind = InstallationErrorKind.NETWORK_ERROR,
            message = "timeout",
            retryable = true,
        )
        val unreachable = h.service.verifyGatewayOwnership(gatewayId)
        assertTrue(unreachable is OwnershipVerificationOutcome.Failed)
        assertEquals(GatewayStatus.UNREACHABLE, h.regs.getRegistration(gatewayId)?.status)
    }
}
