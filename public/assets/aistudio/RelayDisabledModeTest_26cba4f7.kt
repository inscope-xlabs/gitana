/**
 * E3 — Disabled / unprovisioned relay performs no network operation and
 * issues no relay session credential.
 *
 * Plan reference: §8 "Required tests" bullet 6; §8 "Deficiencies" item 6.
 * Primary sources:
 *   bridge/relay/src/main/kotlin/.../RelayConnectionManager.kt
 *   bridge/relay/src/main/kotlin/.../RelayConfig.kt
 *
 * Proves the disabled path is a hard no-op — not "connect fails quickly"
 * but "no socket is opened, no credential is issued, no DNS lookup happens."
 */
package com.inscope.gitana.bridge.relay

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayDisabledModeTest {

    private fun disabledConfig(): Unit = fail("TODO: disabledConfig helper not implemented")
    private fun unprovisionedConfig(): Unit = fail("TODO: unprovisionedConfig helper not implemented")

    @Test @Ignore("E3: scaffold")
    fun `disabled config prevents any socket open`() = runTest {
        TODO("install a MockWebServer; construct manager with disabled config; assert server sees zero connections")
    }

    @Test @Ignore("E3: scaffold")
    fun `disabled config prevents DNS lookup`() = runTest {
        TODO("use a hostname that would fail if resolved; assert no resolution attempted")
    }

    @Test @Ignore("E3: scaffold")
    fun `disabled config does not issue a relay session credential`() = runTest {
        TODO("spy on RelaySessionCredentialIssuer; assert zero calls when disabled")
    }

    @Test @Ignore("E3: scaffold")
    fun `unprovisioned config (missing URL) prevents any network operation`() = runTest {
        TODO("same assertions as disabled, but via missing-URL path")
    }

    @Test @Ignore("E3: scaffold")
    fun `unprovisioned config (missing credential) prevents any network operation`() = runTest {
        TODO("assert no socket opened; typed Unprovisioned error surfaced")
    }

    @Test @Ignore("E3: scaffold")
    fun `runtime disable stops an in-progress connect attempt`() = runTest {
        TODO("start connect against slow mock; disable config; assert connect aborts, socket closed")
    }

    @Test @Ignore("E3: scaffold")
    fun `runtime disable stops backoff retries`() = runTest {
        TODO("enter backoff; disable; advance virtual time; assert no reconnect")
    }

    @Test @Ignore("E3: scaffold")
    fun `disabled relay does not disrupt local transport`() = runTest {
        TODO("construct graph with disabled relay; assert local BridgeService still serves requests")
    }

    @Test @Ignore("E3: scaffold")
    fun `privacy: disabled-mode status text contains no credential, URL, or token`() = runTest {
        TODO("assert UI-visible status strings are redacted")
    }
}