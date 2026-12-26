package com.inscopexlabs.gitana.rorg.install.store

import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.model.InstallationAttempt
import com.inscopexlabs.gitana.rorg.install.model.InstallationConfig
import com.inscopexlabs.gitana.rorg.install.model.InstallationError
import com.inscopexlabs.gitana.rorg.install.model.InstallationErrorKind
import com.inscopexlabs.gitana.rorg.install.model.InstallationStep
import com.inscopexlabs.gitana.rorg.install.model.ProvisionedCredentialRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class GatewayRegistrationCodecTest {

    @Test
    fun `registrations encode and decode round-trip without secret fields`() {
        val reg = GatewayRegistration(
            gatewayId = "gw_abc123",
            displayName = "Personal CF Gateway",
            baseUrl = "https://rorg-gateway.demo.workers.dev",
            cloudflareAccountId = "acc_001",
            cloudflareAccountHash = "deadbeef".repeat(8),
            cloudflareCredentialId = "cred_cf_1",
            workerName = "rorg-gateway",
            d1DatabaseId = "d1-uuid-001",
            d1DatabaseName = "rorg-state",
            controlKeyId = "ck_xyz789",
            gatewayVersion = "v1",
            status = GatewayStatus.REGISTERED,
            ownershipVerified = true,
            snapshotsSupported = false,
            provisionedCredentials = listOf(
                ProvisionedCredentialRef(
                    credentialId = "cred_gh_1",
                    canonicalRepoId = "github:inscope-xlabs/gitana",
                    status = "ACTIVE",
                    syncedAtEpochMs = 1_766_700_000_000L,
                ),
            ),
            registeredAtEpochMs = 1_766_700_000_000L,
            lastVerifiedAtEpochMs = 1_766_700_010_000L,
        )

        val encoded = GatewayRegistrationCodec.encodeRegistrations(listOf(reg))
        assertFalse(encoded.contains("kek", ignoreCase = true))
        assertFalse(encoded.contains("bootstrapToken", ignoreCase = true))
        assertFalse(encoded.contains("controlKeyMaterial", ignoreCase = true))

        val decoded = GatewayRegistrationCodec.decodeRegistrations(encoded)
        assertEquals(listOf(reg), decoded)
    }

    @Test
    fun `attempts encode and decode round-trip without ephemeral secrets`() {
        val attempt = InstallationAttempt(
            installationAttemptId = "inst_0123",
            config = InstallationConfig(
                cloudflareCredentialId = "cred_cf_1",
                displayName = "Test Gateway",
                workerName = "rorg-test",
                d1DatabaseName = "rorg-state-test",
                selectedAccountId = "acc_001",
            ),
            lastCompletedStep = InstallationStep.DEPLOY_RESOURCES,
            failedStep = InstallationStep.REGISTER_GATEWAY,
            error = InstallationError(
                kind = InstallationErrorKind.NETWORK_ERROR,
                step = InstallationStep.REGISTER_GATEWAY,
                message = "Transient timeout",
                httpCode = null,
                retryable = true,
            ),
            accountId = "acc_001",
            workersSubdomain = "demo",
            gatewayId = "gw_0123",
            controlKeyId = "ck_0123",
            d1DatabaseId = "d1_0123",
            workerUrl = "https://rorg-test.demo.workers.dev",
            migrationApplied = true,
            workerUploaded = true,
            secretsUploaded = true,
            registered = false,
            patProvisionSkippedReason = null,
            startedAtEpochMs = 1_766_700_000_000L,
            updatedAtEpochMs = 1_766_700_005_000L,
        )

        val encoded = GatewayRegistrationCodec.encodeAttempts(listOf(attempt))
        assertFalse(encoded.contains("kek", ignoreCase = true))
        assertFalse(encoded.contains("bootstrapToken", ignoreCase = true))
        assertFalse(encoded.contains("patValue", ignoreCase = true))

        val decoded = GatewayRegistrationCodec.decodeAttempts(encoded)
        assertEquals(listOf(attempt), decoded)
    }

    @Test
    fun `AAD bindings are distinct across stores and control keys`() {
        val regs = String(GatewayRegistrationCodec.aadForRegistrations())
        val attempts = String(GatewayRegistrationCodec.aadForAttempts())
        val key1 = String(GatewayRegistrationCodec.aadForControlKey("gw_1", "ck_1"))
        val key2 = String(GatewayRegistrationCodec.aadForControlKey("gw_2", "ck_1"))

        assertNotEquals(regs, attempts)
        assertNotEquals(key1, key2)
        assertNotEquals(regs, key1)
    }
}
