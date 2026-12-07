/**
 * E8 — Expiry boundary semantics.
 *
 * Plan reference: §13 "Deficiencies" item 6;
 *                  §13 "Required tests" bullet 7.
 *
 * Plan warning (verbatim): *"Source uses `now > expiresAtMillis`; align
 * inclusive/exclusive semantics with approved spec."*
 *
 * This is a SPEC ALIGNMENT test. Two possibilities at discovery close:
 *   A. The spec uses strict `>` — the current code is correct; the test pins
 *      the behaviour and prevents accidental drift.
 *   B. The spec uses inclusive `>=` — the current code is wrong; item 5's
 *      tests fail against current code; escalate as a production fix.
 *
 * Depends on D-E8-5 (operator + spec).
 */
package com.inscope.gitana.bridge.core.session

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class CapabilityRegistryExpiryBoundaryTest {

    private fun newRegistryWithClock(_nowMillis: Long): FakeCapabilityRegistry =
        fail("TODO: newRegistryWithClock helper")

    // ---------------------------------------------------------------
    // Boundary triple
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-5")
    fun `capability valid just before expiry is accepted`() {
        TODO("issue at T; present at T + lifetime - 1; assert accepted")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-5")
    fun `capability at exact expiry boundary matches spec semantics`() {
        TODO("issue at T; present at T + lifetime; assert outcome per spec operator")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-5")
    fun `capability just after expiry is refused`() {
        TODO("issue at T; present at T + lifetime + 1; assert refused")
    }

    // ---------------------------------------------------------------
    // Lifetime configuration
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-5")
    fun `capability lifetime is the configured value (10 minutes per plan)`() {
        TODO("assert expiry == issue_time + 600_000 unless D-E8-5 says otherwise")
    }

    @Test @Ignore("E8: scaffold")
    fun `capability with non-positive lifetime is refused at issue time`() {
        TODO("if constructor accepts lifetime, negative/zero refused")
    }

    // ---------------------------------------------------------------
    // Clock seam
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-5")
    fun `expiry uses injected clock, not System currentTimeMillis`() {
        TODO("advance fake clock; assert expiry respects it")
    }

    @Test @Ignore("E8: scaffold")
    fun `clock jump backwards does not extend lifetime indefinitely`() {
        TODO("advance clock forward past expiry; then back; assert refused")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `expiry refusal does not echo the capability value or raw timestamps`() {
        TODO("assert error text is generic")
    }
}