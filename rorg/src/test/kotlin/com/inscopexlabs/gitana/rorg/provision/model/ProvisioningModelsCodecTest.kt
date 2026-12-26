package com.inscopexlabs.gitana.rorg.provision.model

import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationCodec
import com.inscopexlabs.gitana.rorg.provision.store.GatewayAssociationCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class ProvisioningModelsCodecTest {

    @Test
    fun roundTripsAssociationListWithNullableFields() {
        val first = GatewayCredentialAssociation(
            gatewayId = "gw_alpha",
            credentialId = "cred_1",
            canonicalRepoId = "github:inscopexlabs/gitana",
            displayName = "gitana-ro",
            tokenType = GatewayCredentialAssociation.TOKEN_TYPE_FINE_GRAINED_PAT,
            expectedPermissions = listOf("contents:read"),
            credentialVersion = 2,
            transferId = "tx_123",
            status = GatewayCredentialStatus.ACTIVE,
            probeStatus = GatewayCredentialAssociation.PROBE_PASSED,
            createdAtEpochMs = 1_760_000_000_000L,
            syncedAtEpochMs = 1_760_000_010_000L,
            lastValidatedAtEpochMs = 1_760_000_020_000L,
            expiresAtEpochMs = 1_770_000_000_000L,
            lastError = null,
            lastRevokedGrantsCount = 3,
        )
        val second = GatewayCredentialAssociation(
            gatewayId = "gw_beta",
            credentialId = "cred_2",
            canonicalRepoId = "github:octocat/hello-world",
            displayName = "hello-ro",
            credentialVersion = 1,
            transferId = "tx_456",
            status = GatewayCredentialStatus.REVOCATION_PENDING_SYNC,
            probeStatus = GatewayCredentialAssociation.PROBE_UNVERIFIED,
            createdAtEpochMs = 1_760_000_005_000L,
            lastError = "Offline during revoke",
        )

        val encoded = GatewayAssociationCodec.encodeAssociations(listOf(first, second))
        val decoded = GatewayAssociationCodec.decodeAssociations(encoded)

        assertEquals(2, decoded.size)
        assertEquals(first, decoded[0])
        assertEquals(second, decoded[1])
        assertTrue(decoded[0].isActiveForGrants)
        assertFalse(decoded[1].isActiveForGrants)
        assertNull(decoded[1].syncedAtEpochMs)
    }

    @Test
    fun encodedJsonContainsZeroSecretFieldNames() {
        val assoc = GatewayCredentialAssociation(
            gatewayId = "gw_alpha",
            credentialId = "cred_1",
            canonicalRepoId = "github:inscopexlabs/gitana",
            displayName = "gitana-ro",
            transferId = "tx_123",
            status = GatewayCredentialStatus.PENDING_TRANSFER,
            createdAtEpochMs = 1_760_000_000_000L,
        )

        val encoded = GatewayAssociationCodec.encodeAssociations(listOf(assoc))
        val forbiddenKeys = listOf(
            "patValue",
            "github_pat_",
            "kek",
            "bootstrapToken",
            "controlKey",
            "cloudflareToken",
        )
        for (key in forbiddenKeys) {
            assertFalse("Unexpected secret field '$key' in encoded association", encoded.contains(key, ignoreCase = true))
        }
    }

    @Test
    fun usesDistinctAadFromOtherGatewayStoreBlobs() {
        val assocAad = String(GatewayAssociationCodec.aadForAssociations(), StandardCharsets.UTF_8)
        val regAad = String(GatewayRegistrationCodec.aadForRegistrations(), StandardCharsets.UTF_8)
        val attemptsAad = String(GatewayRegistrationCodec.aadForAttempts(), StandardCharsets.UTF_8)
        val keyAad = String(GatewayRegistrationCodec.aadForControlKey("gw_1", "ck_1"), StandardCharsets.UTF_8)

        val unique = setOf(assocAad, regAad, attemptsAad, keyAad)
        assertEquals(4, unique.size)
        assertTrue(assocAad.startsWith("rorg_gateways|credential_associations|v"))
    }

    @Test
    fun unknownStatusFailsClosedToValidationFailed() {
        val json = """
            {
              "schemaVersion": 1,
              "associations": [
                {
                  "gatewayId": "gw_1",
                  "credentialId": "cred_1",
                  "canonicalRepoId": "github:owner/repo",
                  "displayName": "ro",
                  "transferId": "tx_1",
                  "status": "MYSTERY_STATE",
                  "createdAtEpochMs": 1000
                }
              ]
            }
        """.trimIndent()
        val decoded = GatewayAssociationCodec.decodeAssociations(json)
        assertEquals(1, decoded.size)
        assertEquals(GatewayCredentialStatus.VALIDATION_FAILED, decoded[0].status)
        assertFalse(decoded[0].isActiveForGrants)
    }
}
