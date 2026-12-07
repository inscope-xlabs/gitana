/**
 * E8 — Bare current link does not consume; stale bare-link behaviour.
 *
 * Plan reference: §13 "Deficiencies" item 8;
 *                  §13 "Required tests" bullet 6.
 *
 * Current-evidence claim: "allows a bare current-link open without consuming."
 *
 * Two cases:
 *   - Bare current link: opening it returns the current panel but does NOT
 *     mark the capability consumed; a subsequent consuming present still
 *     dispatches
 *   - Stale bare link: opening a bare link whose capability has expired,
 *     been revoked, or been consumed returns the contract-defined outcome
 *     (refusal? 410? redirect?)
 *
 * Depends on D-E8-10 (bare-link path).
 */
package com.inscope.gitana.bridge.core.session

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class CapabilityRegistryBareLinkTest {

    private fun newRegistryUnderTest(): FakeCapabilityRegistry =
        fail("TODO: newRegistryUnderTest helper")

    private fun dispatchSpy(_registry: FakeCapabilityRegistry): DispatchSpy =
        fail("TODO: dispatchSpy helper")

    // ---------------------------------------------------------------
    // Bare current link does not consume
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-10")
    fun `bare current link returns current panel without dispatch`() {
        TODO("open bare; assert dispatchSpy.count == 0; assert panel returned")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-10")
    fun `bare current link does not mark capability consumed`() {
        TODO("open bare; then consuming present; assert dispatch succeeds")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-10")
    fun `repeated bare current-link opens remain non-consuming`() {
        TODO("open bare 5x; consuming present still succeeds")
    }

    // ---------------------------------------------------------------
    // Stale bare link
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-10")
    fun `bare link after expiry returns contract-defined outcome`() {
        TODO("advance clock past expiry; open bare; assert refusal per contract")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-10")
    fun `bare link after revocation returns contract-defined outcome`() {
        TODO("revoke; open bare; assert refusal per contract")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-10")
    fun `bare link after consuming present returns contract-defined outcome`() {
        TODO("consume; open bare; assert per contract — likely a refusal or 'already used' status")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `bare-link refusal does not leak panel contents or capability value`() {
        TODO("assert error is generic")
    }
}