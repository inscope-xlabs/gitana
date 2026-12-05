/**
 * E4 — Expiry boundaries: at-now, future-issued, negative lifetime, max
 * lifetime, one millisecond over max, monotonic ordering, and privacy.
 *
 * Plan reference: §9 "Deficiencies" item 4.
 * Primary source: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/ReplayGuard.kt
 *
 * Contract (`ReplayGuard.kt`):
 *   - expiry comparison is `expiresAtMillis <= clock.nowMillis()` (inclusive Drop(EXPIRED) at `now == expiresAt`)
 *   - maximum lifetime is 300_000 ms (`FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L`)
 *   - non-positive lifetime (`expiresAtMillis <= issuedAtMillis`) is refused (`Reject`)
 *   - future issue time (`issuedAtMillis > clock.nowMillis()`) is refused (`Reject`)
 */
package com.inscopexlabs.gitana.gitbridge.relay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayGuardExpiryTest {

    private fun newGuardWithClock(
        nowMillis: Long = TestRelayClock.DEFAULT_NOW_MILLIS,
    ): Pair<ReplayGuard, TestRelayClock> {
        val clock = TestRelayClock(nowMillis)
        return ReplayGuard(clock = clock) to clock
    }

    @Test
    fun `frame exactly at max lifetime and at expiry boundary behaves per contract`() {
        val t0 = 1_700_000_000_000L
        val (guard, clock) = newGuardWithClock(t0)

        // Lifetime exactly 300_000 ms evaluated at T is accepted.
        val exactMaxFrame = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 1L,
            issuedAtMillis = t0,
            expiresAtMillis = t0 + 300_000L,
        )
        assertTrue(guard.evaluate(exactMaxFrame) is ReplayDecision.Accept)

        // A distinct frame issued at T with 300_000 ms lifetime presented at T + 300_000 (now == expiresAt)
        // is dropped as EXPIRED because ReplayGuard uses `expiresAtMillis <= clock.nowMillis()`.
        clock.currentMillis = t0 + 300_000L
        val atNowFrame = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 2L,
            issuedAtMillis = t0,
            expiresAtMillis = t0 + 300_000L,
        )
        val decision = guard.evaluate(atNowFrame)
        assertTrue("Expected Drop(EXPIRED) when now == expiresAt, got $decision", decision is ReplayDecision.Drop)
        assertEquals(ReplayDropKind.EXPIRED, (decision as ReplayDecision.Drop).kind)
    }

    @Test
    fun `frame one millisecond before max lifetime is accepted`() {
        val t0 = 1_700_000_000_000L
        val (guard, clock) = newGuardWithClock(t0 + 299_999L)

        val frame = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 1L,
            issuedAtMillis = t0,
            expiresAtMillis = t0 + 300_000L,
        )
        val decision = guard.evaluate(frame)
        assertTrue("Expected Accept at T+299_999 for expiry T+300_000, got $decision", decision is ReplayDecision.Accept)
        assertEquals(t0 + 299_999L, clock.nowMillis())
    }

    @Test
    fun `frame one millisecond past max lifetime is refused`() {
        val t0 = 1_700_000_000_000L
        val (guard, _) = newGuardWithClock(t0)

        val overLifetime = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 1L,
            issuedAtMillis = t0,
            expiresAtMillis = t0 + 300_001L,
        )
        val decision = guard.evaluate(overLifetime)
        assertTrue("Expected Reject for 300_001 ms lifetime, got $decision", decision is ReplayDecision.Reject)
    }

    @Test
    fun `frame issued in the future is refused`() {
        val t0 = 1_700_000_000_000L
        val (guard, _) = newGuardWithClock(t0)

        val futureIssued = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 1L,
            issuedAtMillis = t0 + 10_000L,
            expiresAtMillis = t0 + 60_000L,
        )
        val decision = guard.evaluate(futureIssued)
        assertTrue("Expected Reject for future-issued frame, got $decision", decision is ReplayDecision.Reject)
    }

    @Test
    fun `negative and zero lifetime frames are refused`() {
        val t0 = 1_700_000_000_000L
        val (guard, _) = newGuardWithClock(t0)

        val negativeLifetime = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 1L,
            issuedAtMillis = t0,
            expiresAtMillis = t0 - 1_000L,
        )
        assertTrue(guard.evaluate(negativeLifetime) is ReplayDecision.Reject)

        val zeroLifetime = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 2L,
            issuedAtMillis = t0,
            expiresAtMillis = t0,
        )
        assertTrue(guard.evaluate(zeroLifetime) is ReplayDecision.Reject)
    }

    @Test
    fun `expired drop is non-fatal and does not advance sequence state`() {
        val t0 = 1_700_000_000_000L
        val (guard, _) = newGuardWithClock(t0)

        assertTrue(
            guard.evaluate(
                EnvelopeTestFixtures.fakeRelayFrame(
                    seq = 1L,
                    issuedAtMillis = t0 - 5_000L,
                    expiresAtMillis = t0 + 10_000L,
                ),
            ) is ReplayDecision.Accept,
        )

        val expired = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 2L,
            issuedAtMillis = t0 - 20_000L,
            expiresAtMillis = t0 - 1L,
        )
        val dropDecision = guard.evaluate(expired)
        assertEquals(ReplayDropKind.EXPIRED, (dropDecision as ReplayDecision.Drop).kind)
        // Sequence 2 was expired & dropped, so highestAcceptedSeq remains 1 and seq 2 is still usable if freshly issued.
        assertEquals(1L, guard.highestAcceptedSeq())
        assertTrue(
            guard.evaluate(
                EnvelopeTestFixtures.fakeRelayFrame(
                    seq = 2L,
                    issuedAtMillis = t0,
                    expiresAtMillis = t0 + 10_000L,
                ),
            ) is ReplayDecision.Accept,
        )
    }

    @Test
    fun `expiry check is monotonic with sequence and neither overrides the other`() {
        val t0 = 1_700_000_000_000L
        val (guard, clock) = newGuardWithClock(t0)

        // Accept seq 5 with valid window
        val valid = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 5L,
            issuedAtMillis = t0,
            expiresAtMillis = t0 + 10_000L,
        )
        assertTrue(guard.evaluate(valid) is ReplayDecision.Accept)

        // Advance clock past expiry and re-present seq 5 (both duplicate and expired):
        // sequence duplicate check precedes expiry check -> deterministic Drop(DUPLICATE).
        clock.currentMillis = t0 + 20_000L
        val bothDupAndExpired = guard.evaluate(valid)
        assertTrue(bothDupAndExpired is ReplayDecision.Drop)
        assertEquals(ReplayDropKind.DUPLICATE, (bothDupAndExpired as ReplayDecision.Drop).kind)

        // Expired frame that violates sequence window (older seq 4) is still REFUSED, never silently dropped.
        val olderAndExpired = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 4L,
            issuedAtMillis = t0,
            expiresAtMillis = t0 + 10_000L,
        )
        assertTrue(guard.evaluate(olderAndExpired) is ReplayDecision.Reject)
    }

    @Test
    fun `privacy - expiry refusal reason does not leak issue timestamp or body`() {
        val t0 = 1_700_000_000_000L
        val (guard, _) = newGuardWithClock(t0)
        val secretIssued = t0 + 44_444L
        val secretBody = "CONFIDENTIAL_EXPIRY_PAYLOAD_999"

        val overLifetime = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 1L,
            issuedAtMillis = t0,
            expiresAtMillis = t0 + 400_000L,
            envelopeJson = secretBody,
        )
        val future = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 2L,
            issuedAtMillis = secretIssued,
            expiresAtMillis = secretIssued + 10_000L,
            envelopeJson = secretBody,
        )
        val expired = EnvelopeTestFixtures.fakeRelayFrame(
            seq = 3L,
            issuedAtMillis = t0 - 50_000L,
            expiresAtMillis = t0 - 1_000L,
            envelopeJson = secretBody,
        )

        val d1 = guard.evaluate(overLifetime) as ReplayDecision.Reject
        val d2 = guard.evaluate(future) as ReplayDecision.Reject
        val d3 = guard.evaluate(expired) as ReplayDecision.Drop

        assertNoSecretLeaks(
            d1.reason + "|" + d2.reason + "|" + d3.reason,
            listOf(secretIssued.toString(), (t0 + 400_000L).toString(), secretBody),
        )
    }
}
