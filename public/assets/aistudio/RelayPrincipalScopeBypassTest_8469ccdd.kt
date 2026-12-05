/**
 * E5 — Forged or overbroad scope claims must not alter repository, operation
 * or path authorization.
 *
 * Plan reference: §10 "Deficiencies" bullet 5.
 * Primary sources: bridge/relay/.../RelayPrincipalMapper.kt
 *                  BridgeService policy gate
 *
 * The plan's current-evidence statement says scopes are "advisory only."
 * That means scopes do NOT drive authorization. Two failure modes:
 *   1. A mapper that silently promotes scope=admin into an admin principal
 *      (scope → authorization leak)
 *   2. A policy gate that keys on scope instead of principal ID (advisory
 *      promoted to authoritative)
 *
 * Both must be proven closed. This is the sharpest Standard 1 assertion for
 * E5: the boundary between "assertion says X" and "policy enforces X" must
 * not blur.
 *
 * Depends on D-E5-5 (policy gate), D-E5-4 (scope names), D-E5-6 (phone session).
 */
package com.inscope.gitana.bridge.relay

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayPrincipalScopeBypassTest {

    // TODO: submit with scopes attached; assert policy outcome unchanged.
    private fun submitWithScopes(
        _scopes: List<String>,
        _operation: String,
        _path: String,
    ): Unit = fail("TODO: submitWithScopes helper")

    @Test @Ignore("E5: scaffold — depends on D-E5-5")
    fun `overbroad scope claim does not grant access to forbidden operation`() {
        TODO("scopes=['admin','write:*','delete:*']; assert operation still denied")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-5")
    fun `overbroad scope claim does not grant access to forbidden path`() {
        TODO("scopes=['read:*']; assert forbidden path still denied")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-5")
    fun `overbroad scope claim does not grant access to forbidden repository`() {
        TODO("scopes=['repo:other/*']; assert mapped principal still bound to its session's repo")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-5")
    fun `scope claim cannot elevate the principal's effective authorization`() {
        TODO("capture effective permission set with and without overbroad scopes; assert equal")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-5")
    fun `scope claim cannot downgrade either (no self-DoS by forging scopes)`() {
        TODO("scopes=['read:nothing']; assert prior permissions unchanged")
    }

    @Test @Ignore("E5: scaffold")
    fun `scopes are marked advisory in the mapped principal, not authoritative`() {
        TODO("assert Principal.scopes is a non-authoritative field per D-E5-7")
    }

    @Test @Ignore("E5: scaffold")
    fun `privacy: scope handling does not log scope contents`() {
        TODO("assert no scope strings appear in logger output")
    }
}