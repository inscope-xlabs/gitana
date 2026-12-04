/**
 * E3 — Credential class separation.
 *
 * Plan reference: §8 "Required tests" bullet 3; §8 "Deficiencies" item 2.
 * Primary sources:
 *   bridge/relay/src/main/kotlin/.../RelayConfig.kt
 *   bridge/relay/src/main/kotlin/.../RelaySessionCredentialIssuer.kt
 *
 * Proves the relay client receives ONLY relay-device credentials and cannot
 * use GitHub PAT or local-client bearer material.
 *
 * Every failure mode must prevent the connection (no "wrong credential is
 * tolerated" path).
 */
package com.inscope.gitana.bridge.relay

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayCredentialSeparationTest {

    private fun fakeRelayConfig(
        relayCredential: String? = "relay-device-credential",
        githubPat: String? = null,
        localBearer: String? = null,
    ): Unit = fail("TODO: fakeRelayConfig helper not implemented")

    @Test @Ignore("E3: scaffold")
    fun `relay client accepts relay-device credential`() = runTest {
        TODO("assert connection succeeds with only relay credential configured")
    }

    @Test @Ignore("E3: scaffold")
    fun `relay client cannot be constructed with a GitHub PAT`() = runTest {
        TODO("assert construction refused, or PAT substituted for relay credential is refused at connect")
    }

    @Test @Ignore("E3: scaffold")
    fun `relay client cannot be constructed with a local-client bearer`() = runTest {
        TODO("same shape as PAT case")
    }

    @Test @Ignore("E3: scaffold")
    fun `missing relay-device credential prevents connection`() = runTest {
        TODO("assert connect fails before any network call (or at handshake, per contract)")
    }

    @Test @Ignore("E3: scaffold")
    fun `invalid relay-device credential prevents connection`() = runTest {
        TODO("send well-formed but unrecognized credential; assert 401 during upgrade")
    }

    @Test @Ignore("E3: scaffold")
    fun `revoked relay-device credential prevents connection`() = runTest {
        TODO("install a revoked credential in config; assert refused pre-network")
    }

    @Test @Ignore("E3: scaffold")
    fun `wrong-class credential (32 bytes but not registered) is refused`() = runTest {
        TODO("assert no fallback path uses a different credential provider")
    }

    @Test @Ignore("E3: scaffold")
    fun `relay session credential issuer issues only relay-scope credentials`() = runTest {
        TODO("assert issued credential scope does not include GitHub PAT / local scopes")
    }

    @Test @Ignore("E3: scaffold")
    fun `privacy: config toString contains no credential value`() {
        TODO("assert RelayConfig.toString() redacts relay credential, PAT, local bearer")
    }

    @Test @Ignore("E3: scaffold")
    fun `privacy: exceptions on credential failure contain no credential value`() = runTest {
        TODO("for each failure, assert exception text is redacted")
    }
}