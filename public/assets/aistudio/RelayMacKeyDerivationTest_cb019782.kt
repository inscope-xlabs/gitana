/**
 * E3 — MAC key derivation parity between Android client and Worker.
 *
 * Plan reference: §8 "Required tests" bullet 3; §8 "Deficiencies" item 3.
 * Primary source: bridge/relay/src/main/kotlin/.../RelayClient.kt
 * Cross-checked against: relay/worker/src/mac.ts
 *
 * Proves device nonce + relay nonce + device ID + session ID feed the SAME
 * key derivation on both sides. If either side diverges, handshake should
 * fail — this test pins the derivation so divergence is caught at build time,
 * not in production.
 *
 * This is a CROSS-SIDE test. The Android side computes the key; the Worker
 * side's reference derivation is captured as a fixed test vector. When the
 * worker's derivation changes, this test should fail and force a coordinated
 * update.
 *
 * IMPORTANT: the test vectors below are PLACEHOLDERS. Populate them from a
 * recorded worker-side derivation with known inputs. Do not invent values —
 * a test vector that was not captured from the real worker is worthless.
 */
package com.inscope.gitana.bridge.relay

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayMacKeyDerivationTest {

    // TODO: populate from a real worker-side run with these exact inputs.
    // Format: hex-encoded input -> hex-encoded expected key.
    private val workerVectors: List<Triple<String, String, String>> = listOf(
        // Triple(deviceNonceHex, relayNonceHex, expectedKeyHex)
        // TODO: fill in after capturing from relay/worker/src/mac.ts
    )

    private fun deriveKey(
        deviceNonce: ByteArray,
        relayNonce: ByteArray,
        deviceId: String,
        sessionId: String,
    ): ByteArray = fail("TODO: call the real RelayClient.deriveMacKey (or equivalent)")

    @Test @Ignore("E3: scaffold — vectors not populated")
    fun `key derivation matches worker vectors with identical inputs`() {
        TODO("for each vector: deriveKey(...) == expectedKeyHex")
    }

    @Test @Ignore("E3: scaffold")
    fun `device nonce change produces different key`() {
        TODO("mutate device nonce by 1 bit; assert key differs")
    }

    @Test @Ignore("E3: scaffold")
    fun `relay nonce change produces different key`() {
        TODO("mutate relay nonce by 1 bit; assert key differs")
    }

    @Test @Ignore("E3: scaffold")
    fun `device id change produces different key`() {
        TODO("mutate device id; assert key differs")
    }

    @Test @Ignore("E3: scaffold")
    fun `session id change produces different key`() {
        TODO("mutate session id; assert key differs")
    }

    @Test @Ignore("E3: scaffold")
    fun `derivation is deterministic for identical inputs`() {
        TODO("call twice; assert equal")
    }

    @Test @Ignore("E3: scaffold")
    fun `wrong nonce length is rejected, not silently accepted`() {
        TODO("pass non-32-byte nonce; assert typed error")
    }

    @Test @Ignore("E3: scaffold")
    fun `derivation function is side-effect free`() {
        TODO("assert no shared state mutated; no logging of inputs")
    }

    @Test @Ignore("E3: scaffold")
    fun `privacy: derivation does not log keys, nonces, or inputs`() {
        TODO("capture logger; assert no key bytes or nonce bytes present")
    }
}