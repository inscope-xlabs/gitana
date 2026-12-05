/**
 * E3 — MAC key derivation parity between Android client and Worker.
 *
 * Proves Android `RelayMac` produces the exact same HKDF-SHA-256 outputs and
 * HMAC-SHA-256 tags as `relay/worker/src/mac.ts` using the authoritative test
 * vectors captured in `relay/worker/test/mac.test.ts`.
 */
package com.inscopexlabs.gitana.gitbridge.relay

import java.nio.charset.StandardCharsets
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RelayMacKeyDerivationTest {

    // Captured directly from relay/worker/test/mac.test.ts (VECTOR + RFC 5869 test vector 1).
    private companion object {
        const val CREDENTIAL_B64 = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        const val DEVICE_NONCE_B64 = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBA"
        const val RELAY_NONCE_B64 = "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCA"
        const val DEVICE_ID = "dev_test"
        const val SESSION_ID = "sess_test"
        const val EXPECTED_OKM_B64 =
            "TZuxK3KrJPGGqXlONpSh59qLfdZDJqfOMra25xaNBYPLUgRHbkCuDEedgKWX_V-7M0w7QaCSATmnEeSeyRdpQw"
        const val EXPECTED_PHONE_TO_RELAY_B64 = "TZuxK3KrJPGGqXlONpSh59qLfdZDJqfOMra25xaNBYM"
        const val EXPECTED_RELAY_TO_PHONE_B64 = "y1IER25ArgxHnYCll_1fuzNMO0GgkgE5pxHknskXaUM"
        const val EXPECTED_TAG_B64 = "h6nAgW6m6qPqftI9HTsu9Sgr7EQ9zh4Sf5cqGRuwodw"
        const val ENVELOPE_JSON =
            """{"relay_version":"1.0","type":"nav_reply","device_id":"dev_test","session_id":"sess_test","seq":1,"correlation_id":"c1","issued_at":"2026-11-29T00:00:00.000Z","expires_at":"2026-11-29T00:05:00.000Z","payload":{"http_status":200,"body":"STATE ok"}}"""
    }

    private fun decode(b64: String): ByteArray = Base64.getUrlDecoder().decode(b64)
    private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    @Test
    fun `hkdf matches RFC 5869 test vector 1`() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = byteArrayOf(
            0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07,
            0x08, 0x09, 0x0a, 0x0b, 0x0c,
        )
        val info = byteArrayOf(
            0xf0.toByte(), 0xf1.toByte(), 0xf2.toByte(), 0xf3.toByte(), 0xf4.toByte(),
            0xf5.toByte(), 0xf6.toByte(), 0xf7.toByte(), 0xf8.toByte(), 0xf9.toByte(),
        )
        val output = RelayMac.hkdf(salt, ikm, info, 42)
        val hex = output.joinToString("") { "%02x".format(it) }
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            hex,
        )
    }

    @Test
    fun `key derivation and tag computation match worker vectors with identical inputs`() {
        val credential = decode(CREDENTIAL_B64)
        val deviceNonce = decode(DEVICE_NONCE_B64)
        val relayNonce = decode(RELAY_NONCE_B64)

        val keys = RelayMac.deriveKeys(
            credential = credential,
            deviceNonce = deviceNonce,
            relayNonce = relayNonce,
            deviceId = DEVICE_ID,
            sessionId = SESSION_ID,
        )

        assertEquals(EXPECTED_PHONE_TO_RELAY_B64, encode(keys.toRelay))
        assertEquals(EXPECTED_RELAY_TO_PHONE_B64, encode(keys.toPhone))
        assertEquals(EXPECTED_OKM_B64, encode(keys.toRelay + keys.toPhone))

        val envelopeBytes = ENVELOPE_JSON.toByteArray(StandardCharsets.UTF_8)
        val tag = RelayMac.sign(keys.toPhone, envelopeBytes)
        assertEquals(EXPECTED_TAG_B64, RelayMac.encodeTag(tag))
        assertTrue(RelayMac.verify(keys.toPhone, envelopeBytes, EXPECTED_TAG_B64))
        assertFalse(RelayMac.verify(keys.toRelay, envelopeBytes, EXPECTED_TAG_B64))
    }

    @Test
    fun `device nonce change produces different key`() {
        val credential = decode(CREDENTIAL_B64)
        val deviceNonce = decode(DEVICE_NONCE_B64)
        val relayNonce = decode(RELAY_NONCE_B64)
        val modified = deviceNonce.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }

        val base = RelayMac.deriveKeys(credential, deviceNonce, relayNonce, DEVICE_ID, SESSION_ID)
        val other = RelayMac.deriveKeys(credential, modified, relayNonce, DEVICE_ID, SESSION_ID)
        assertFalse(base.toRelay.contentEquals(other.toRelay))
        assertFalse(base.toPhone.contentEquals(other.toPhone))
    }

    @Test
    fun `relay nonce change produces different key`() {
        val credential = decode(CREDENTIAL_B64)
        val deviceNonce = decode(DEVICE_NONCE_B64)
        val relayNonce = decode(RELAY_NONCE_B64)
        val modified = relayNonce.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }

        val base = RelayMac.deriveKeys(credential, deviceNonce, relayNonce, DEVICE_ID, SESSION_ID)
        val other = RelayMac.deriveKeys(credential, deviceNonce, modified, DEVICE_ID, SESSION_ID)
        assertFalse(base.toRelay.contentEquals(other.toRelay))
        assertFalse(base.toPhone.contentEquals(other.toPhone))
    }

    @Test
    fun `device id change produces different key`() {
        val credential = decode(CREDENTIAL_B64)
        val deviceNonce = decode(DEVICE_NONCE_B64)
        val relayNonce = decode(RELAY_NONCE_B64)

        val base = RelayMac.deriveKeys(credential, deviceNonce, relayNonce, DEVICE_ID, SESSION_ID)
        val other = RelayMac.deriveKeys(credential, deviceNonce, relayNonce, "dev_other", SESSION_ID)
        assertFalse(base.toRelay.contentEquals(other.toRelay))
        assertFalse(base.toPhone.contentEquals(other.toPhone))
    }

    @Test
    fun `session id change produces different key`() {
        val credential = decode(CREDENTIAL_B64)
        val deviceNonce = decode(DEVICE_NONCE_B64)
        val relayNonce = decode(RELAY_NONCE_B64)

        val base = RelayMac.deriveKeys(credential, deviceNonce, relayNonce, DEVICE_ID, SESSION_ID)
        val other = RelayMac.deriveKeys(credential, deviceNonce, relayNonce, DEVICE_ID, "sess_other")
        assertFalse(base.toRelay.contentEquals(other.toRelay))
        assertFalse(base.toPhone.contentEquals(other.toPhone))
    }

    @Test
    fun `derivation is deterministic for identical inputs`() {
        val credential = decode(CREDENTIAL_B64)
        val deviceNonce = decode(DEVICE_NONCE_B64)
        val relayNonce = decode(RELAY_NONCE_B64)

        val first = RelayMac.deriveKeys(credential, deviceNonce, relayNonce, DEVICE_ID, SESSION_ID)
        val second = RelayMac.deriveKeys(credential, deviceNonce, relayNonce, DEVICE_ID, SESSION_ID)
        assertArrayEquals(first.toRelay, second.toRelay)
        assertArrayEquals(first.toPhone, second.toPhone)
    }

    @Test
    fun `wrong nonce length or empty credential is rejected`() {
        val credential = decode(CREDENTIAL_B64)
        val validNonce = decode(DEVICE_NONCE_B64)

        try {
            RelayMac.deriveKeys(credential, ByteArray(31), validNonce, DEVICE_ID, SESSION_ID)
            fail("Expected IllegalArgumentException for 31-byte device nonce")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }

        try {
            RelayMac.deriveKeys(credential, validNonce, ByteArray(33), DEVICE_ID, SESSION_ID)
            fail("Expected IllegalArgumentException for 33-byte relay nonce")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }

        try {
            RelayMac.deriveKeys(ByteArray(0), validNonce, validNonce, DEVICE_ID, SESSION_ID)
            fail("Expected IllegalArgumentException for empty credential")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun `derivation function is side-effect free and leaves input buffers untouched`() {
        val credential = decode(CREDENTIAL_B64)
        val deviceNonce = decode(DEVICE_NONCE_B64)
        val relayNonce = decode(RELAY_NONCE_B64)

        val credSnapshot = credential.copyOf()
        val devSnapshot = deviceNonce.copyOf()
        val relSnapshot = relayNonce.copyOf()

        RelayMac.deriveKeys(credential, deviceNonce, relayNonce, DEVICE_ID, SESSION_ID)

        assertArrayEquals(credSnapshot, credential)
        assertArrayEquals(devSnapshot, deviceNonce)
        assertArrayEquals(relSnapshot, relayNonce)
    }

    @Test
    fun `privacy - derivation error messages contain no credential or nonce values`() {
        val secretCredential = ByteArray(32) { 0x7A }
        val badNonce = ByteArray(16) { 0x5B }
        val secretCredB64 = encode(secretCredential)
        val badNonceB64 = encode(badNonce)

        val caught = runCatching {
            RelayMac.deriveKeys(secretCredential, badNonce, decode(RELAY_NONCE_B64), DEVICE_ID, SESSION_ID)
        }.exceptionOrNull()!!

        assertNoSecretLeaks(
            caught.toString() + "|" + (caught.message ?: ""),
            listOf(secretCredB64, badNonceB64, RELAY_NONCE_B64),
        )
    }
}
