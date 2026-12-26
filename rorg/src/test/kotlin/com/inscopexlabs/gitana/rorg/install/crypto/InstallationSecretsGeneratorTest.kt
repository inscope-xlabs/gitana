package com.inscopexlabs.gitana.rorg.install.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallationSecretsGeneratorTest {

    @Test
    fun `generate produces expected prefixes, key sizes, and matching bootstrap hash`() {
        val s1 = InstallationSecretsGenerator.generate()
        val s2 = InstallationSecretsGenerator.generate()

        assertTrue(s1.gatewayId.startsWith("gw_"))
        assertTrue(s1.controlKeyId.startsWith("ck_"))
        assertEquals(32, s1.kekBytes.size)
        assertEquals(32, s1.controlKeyBytes.size)
        assertTrue(s1.registrationNonce.length >= 16)
        assertEquals(64, s1.bootstrapTokenHash.length)
        assertEquals(
            InstallationSecretsGenerator.sha256Hex(s1.bootstrapTokenString()),
            s1.bootstrapTokenHash,
        )
        assertNotEquals(s1.gatewayId, s2.gatewayId)
        assertNotEquals(s1.controlKeyId, s2.controlKeyId)
        assertNotEquals(s1.bootstrapTokenHash, s2.bootstrapTokenHash)
    }

    @Test
    fun `clearKek and clearEphemeral zero out sensitive buffers`() {
        val secrets = InstallationSecretsGenerator.generate()
        secrets.clearKek()
        assertTrue(secrets.kekCleared)
        assertTrue(secrets.kekBytes.all { it == 0.toByte() })
        assertFalse(secrets.ephemeralCleared)
        // Bootstrap token stays usable until step 5 completes
        assertTrue(secrets.bootstrapTokenString().isNotBlank())

        secrets.clearEphemeral()
        assertTrue(secrets.ephemeralCleared)
        assertTrue(secrets.bootstrapTokenChars.all { it == '\u0000' })
        // Control key remains readable until persisted to Keystore
        assertEquals(32, secrets.controlKeyBytes.size)

        secrets.clearAll()
        assertTrue(secrets.controlKeyBytes.all { it == 0.toByte() })
    }

    @Test
    fun `verifyRegistrationResponseSignature accepts valid P1_2_2_2 signature and rejects tampering`() {
        val secrets = InstallationSecretsGenerator.generate()
        val now = 1_766_700_000L
        val rawBody = """{"gatewayId":"${secrets.gatewayId}","controlKeyId":"${secrets.controlKeyId}","apiVersion":"v1"}"""
        val canonical = InstallationSecretsGenerator.buildRegistrationResponseSignatureString(
            timestampHeader = now.toString(),
            registrationNonce = secrets.registrationNonce,
            rawResponseBody = rawBody,
        )
        val validSig = "v1=${InstallationSecretsGenerator.hmacSha256Hex(secrets.controlKeyBytes, canonical)}"

        val ok = InstallationSecretsGenerator.verifyRegistrationResponseSignature(
            controlKeyBytes = secrets.controlKeyBytes,
            expectedKeyId = secrets.controlKeyId,
            headerKeyId = secrets.controlKeyId,
            headerTimestamp = now.toString(),
            headerSignature = validSig,
            registrationNonce = secrets.registrationNonce,
            rawResponseBody = rawBody,
            nowEpochSeconds = now + 120L,
        )
        assertEquals(InstallationSecretsGenerator.SignatureVerificationResult.Valid, ok)

        // Tampered body
        val tampered = InstallationSecretsGenerator.verifyRegistrationResponseSignature(
            controlKeyBytes = secrets.controlKeyBytes,
            expectedKeyId = secrets.controlKeyId,
            headerKeyId = secrets.controlKeyId,
            headerTimestamp = now.toString(),
            headerSignature = validSig,
            registrationNonce = secrets.registrationNonce,
            rawResponseBody = "$rawBody ",
            nowEpochSeconds = now,
        )
        assertTrue(tampered is InstallationSecretsGenerator.SignatureVerificationResult.Invalid)

        // Wrong key ID
        val badKeyId = InstallationSecretsGenerator.verifyRegistrationResponseSignature(
            controlKeyBytes = secrets.controlKeyBytes,
            expectedKeyId = secrets.controlKeyId,
            headerKeyId = "ck_wrong",
            headerTimestamp = now.toString(),
            headerSignature = validSig,
            registrationNonce = secrets.registrationNonce,
            rawResponseBody = rawBody,
            nowEpochSeconds = now,
        )
        assertTrue(badKeyId is InstallationSecretsGenerator.SignatureVerificationResult.Invalid)

        // Skew > 300s
        val skewed = InstallationSecretsGenerator.verifyRegistrationResponseSignature(
            controlKeyBytes = secrets.controlKeyBytes,
            expectedKeyId = secrets.controlKeyId,
            headerKeyId = secrets.controlKeyId,
            headerTimestamp = now.toString(),
            headerSignature = validSig,
            registrationNonce = secrets.registrationNonce,
            rawResponseBody = rawBody,
            nowEpochSeconds = now + 301L,
        )
        assertTrue(skewed is InstallationSecretsGenerator.SignatureVerificationResult.Invalid)

        // Wrong nonce
        val badNonce = InstallationSecretsGenerator.verifyRegistrationResponseSignature(
            controlKeyBytes = secrets.controlKeyBytes,
            expectedKeyId = secrets.controlKeyId,
            headerKeyId = secrets.controlKeyId,
            headerTimestamp = now.toString(),
            headerSignature = validSig,
            registrationNonce = "different_nonce_value",
            rawResponseBody = rawBody,
            nowEpochSeconds = now,
        )
        assertTrue(badNonce is InstallationSecretsGenerator.SignatureVerificationResult.Invalid)
    }

    @Test
    fun `buildControlSignatureString follows exact P1_2_2_1 newline format`() {
        val body = ""
        val expectedHash = InstallationSecretsGenerator.sha256Hex(body)
        val canonical = InstallationSecretsGenerator.buildControlSignatureString(
            method = "get",
            pathWithSortedQuery = "/v1/admin/identity",
            timestampSeconds = 1234567890L,
            nonce = "abcdefghijklmnop",
            rawBody = body,
        )
        assertEquals(
            "GET\n/v1/admin/identity\n1234567890\nabcdefghijklmnop\n$expectedHash",
            canonical,
        )
    }
}
