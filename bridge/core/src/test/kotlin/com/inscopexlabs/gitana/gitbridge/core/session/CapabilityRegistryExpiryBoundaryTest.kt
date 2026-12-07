/**
 * E8 — Expiry boundary semantics (aligned to inclusive `now >= expiresAtMillis` across v2/XGN-29).
 */
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityRegistryExpiryBoundaryTest {

    // ---------------------------------------------------------------
    // Boundary triple
    // ---------------------------------------------------------------

    @Test
    fun `capability valid just before expiry is accepted`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val cap = registry.issue("ses_exp1", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        clock.advance(CapabilityRegistry.DEFAULT_LIFETIME_MILLIS - 1L)
        val decision = registry.present(cap, "ses_exp1", "new", 1, "HUB", E8Fixture.retryFingerprint(), "g1")
        assertTrue(decision is CapabilityDecision.Accept)
    }

    @Test
    fun `capability at exact expiry boundary is refused with inclusive spec semantics`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val cap = registry.issue("ses_exp2", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        clock.advance(CapabilityRegistry.DEFAULT_LIFETIME_MILLIS)
        val decision = registry.present(cap, "ses_exp2", "new", 1, "HUB", E8Fixture.retryFingerprint(), "g1")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.LINK_EXPIRED, (decision as CapabilityDecision.Refuse).kind)
    }

    @Test
    fun `capability just after expiry is refused`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val cap = registry.issue("ses_exp3", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        clock.advance(CapabilityRegistry.DEFAULT_LIFETIME_MILLIS + 1L)
        val decision = registry.present(cap, "ses_exp3", "new", 1, "HUB", E8Fixture.retryFingerprint(), "g1")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.LINK_EXPIRED, (decision as CapabilityDecision.Refuse).kind)
    }

    // ---------------------------------------------------------------
    // Lifetime configuration
    // ---------------------------------------------------------------

    @Test
    fun `capability lifetime is the configured 10 minutes per plan`() {
        val start = 5_000_000L
        val clock = TestClock(start)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        assertEquals(600_000L, CapabilityRegistry.DEFAULT_LIFETIME_MILLIS)

        val cap = registry.issue("ses_exp4", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val entry = registry.lookup(cap)!!
        assertEquals(start, entry.issuedAtMillis)
        assertEquals(start + 600_000L, entry.expiresAtMillis)
    }

    @Test
    fun `capability with non-positive lifetime is refused at issue time`() {
        val clock = TestClock(1_000_000L)
        for (badLifetime in listOf(0L, -1L, -60_000L)) {
            var constructorRejected = false
            try {
                E8Fixture.newRegistryUnderTest(clock = clock, lifetimeMillis = badLifetime)
            } catch (_: IllegalArgumentException) {
                constructorRejected = true
            }
            assertTrue("Expected constructor rejection for $badLifetime", constructorRejected)

            val validReg = E8Fixture.newRegistryUnderTest(clock = clock)
            var issueRejected = false
            try {
                validReg.issue("ses_exp_bad", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS, customLifetimeMillis = badLifetime)
            } catch (_: IllegalArgumentException) {
                issueRejected = true
            }
            assertTrue("Expected issue rejection for $badLifetime", issueRejected)
        }
    }

    // ---------------------------------------------------------------
    // Clock seam
    // ---------------------------------------------------------------

    @Test
    fun `expiry uses injected clock not System currentTimeMillis`() {
        // TestClock starts far in the past (1970 epoch + 1000s), proving wall clock is ignored.
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock, lifetimeMillis = 5_000L)
        val cap = registry.issue("ses_clk", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        clock.advance(4_999L)
        assertTrue(registry.present(cap, "ses_clk", "new", 1, "HUB", E8Fixture.retryFingerprint(), "g1") is CapabilityDecision.Accept)

        clock.advance(1L)
        val expired = registry.present(cap, "ses_clk", "new", 1, "HUB", E8Fixture.retryFingerprint(), "g1")
        assertEquals(CapabilityDecisionKind.LINK_EXPIRED, (expired as CapabilityDecision.Refuse).kind)
    }

    @Test
    fun `clock jump backwards does not extend lifetime indefinitely`() {
        val clock = TestClock(2_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock, lifetimeMillis = 10_000L)
        val cap = registry.issue("ses_back", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        // Advance past expiry so EXPIRED latches, then jump clock back before issuance.
        clock.advance(10_000L)
        assertEquals(
            CapabilityDecisionKind.LINK_EXPIRED,
            (registry.present(cap, "ses_back", "new", 1, "HUB", E8Fixture.retryFingerprint(), "g1") as CapabilityDecision.Refuse).kind,
        )

        val backwardClock = TestClock(1_500_000L)
        val registry2 = E8Fixture.newRegistryUnderTest(clock = backwardClock, lifetimeMillis = 10_000L)
        val cap2 = registry2.issue("ses_back2", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        backwardClock.set(1_400_000L) // earlier than issuedAtMillis
        assertEquals(
            CapabilityDecisionKind.LINK_EXPIRED,
            (registry2.present(cap2, "ses_back2", "new", 1, "HUB", E8Fixture.retryFingerprint(), "g1") as CapabilityDecision.Refuse).kind,
        )

        // Original cap also stays refused when clock moves back.
        clock.set(1_000_000L)
        assertEquals(
            CapabilityDecisionKind.LINK_EXPIRED,
            (registry.present(cap, "ses_back", "new", 1, "HUB", E8Fixture.retryFingerprint(), "g1") as CapabilityDecision.Refuse).kind,
        )
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `expiry refusal does not echo the capability value or raw timestamps`() {
        val clock = TestClock(9_876_543L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock, lifetimeMillis = 60_000L)
        val cap = registry.issue("ses_priv_exp", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        clock.advance(60_000L)

        val refuse = registry.present(cap, "ses_priv_exp", "new", 1, "HUB", E8Fixture.retryFingerprint(), "g1") as CapabilityDecision.Refuse
        assertEquals(CapabilityDecisionKind.LINK_EXPIRED, refuse.kind)
        assertFalse(refuse.reason.contains(cap))
        assertFalse(refuse.reason.contains("9876543"))
        assertFalse(refuse.reason.contains("9936543"))
    }
}
