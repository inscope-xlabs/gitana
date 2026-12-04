/**
 * E4 — Sequence window: initial, duplicate, older, edge, beyond, overflow,
 * reset on new session, and privacy.
 *
 * Plan reference: §9 "Deficiencies" item 3.
 * Primary source: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/ReplayGuard.kt
 *
 * Contract (`merged-plan.md` E4 & `ReplayGuard.kt`):
 *   - 64-sequence forward window (`FrameLimits.RELAY_SEQ_WINDOW`)
 *   - duplicate of last accepted sequence (`seq == highest`) is DROPPED non-fatally
 *   - any older sequence (`seq < highest`) is REFUSED as replay
 *   - gap > 64 (`seq - highest > window`) is REFUSED
 *   - reset in-place on new session via `ReplayGuard.reset()`
 */
package com.inscopexlabs.gitana.gitbridge.relay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayGuardSequenceTest {

    private fun newGuard(
        clock: TestRelayClock = TestRelayClock(),
        window: Int = FrameLimits.RELAY_SEQ_WINDOW,
    ): ReplayGuard = ReplayGuard(
        window = window,
        clock = clock,
    )

    private fun evaluate(guard: ReplayGuard, seq: Long): ReplayDecision =
        guard.evaluate(EnvelopeTestFixtures.fakeRelayFrame(seq = seq))

    @Test
    fun `initial sequence from empty guard is accepted`() {
        val guard = newGuard()
        assertEquals(ReplayGuard.NO_SEQUENCE, guard.highestAcceptedSeq())

        val decision = evaluate(guard, 0L)
        assertTrue("Expected Accept, got $decision", decision is ReplayDecision.Accept)
        assertEquals(0L, guard.highestAcceptedSeq())
    }

    @Test
    fun `monotonic sequence advances cleanly`() {
        val guard = newGuard()
        for (seq in 1L..4L) {
            val decision = evaluate(guard, seq)
            assertTrue("Expected Accept for seq=$seq, got $decision", decision is ReplayDecision.Accept)
            assertEquals(seq, guard.highestAcceptedSeq())
        }
    }

    @Test
    fun `duplicate of last accepted sequence is dropped non-fatally`() {
        val guard = newGuard()
        assertTrue(evaluate(guard, 5L) is ReplayDecision.Accept)

        val duplicate = evaluate(guard, 5L)
        assertTrue("Expected Drop, got $duplicate", duplicate is ReplayDecision.Drop)
        assertEquals(ReplayDropKind.DUPLICATE, (duplicate as ReplayDecision.Drop).kind)
        assertEquals(5L, guard.highestAcceptedSeq())
    }

    @Test
    fun `older sequence after higher sequence is refused as replay while last sequence drops as duplicate`() {
        val guard = newGuard()
        assertTrue(evaluate(guard, 5L) is ReplayDecision.Accept)
        assertTrue(evaluate(guard, 6L) is ReplayDecision.Accept)
        assertTrue(evaluate(guard, 7L) is ReplayDecision.Accept)

        // Exact last accepted (7) is a non-fatal duplicate drop.
        val dupLast = evaluate(guard, 7L)
        assertTrue("Expected Drop, got $dupLast", dupLast is ReplayDecision.Drop)
        val dropped = dupLast as ReplayDecision.Drop
        assertEquals(ReplayDropKind.DUPLICATE, dropped.kind)

        // Earlier sequence (5 < highest 7) is strictly refused per ReplayGuard monotonic contract.
        val older = evaluate(guard, 5L)
        assertTrue("Expected Reject for older seq 5 after 7, got $older", older is ReplayDecision.Reject)
        assertEquals(7L, guard.highestAcceptedSeq())
    }

    @Test
    fun `sequence at forward window boundary is accepted`() {
        val guard = newGuard()
        assertTrue(evaluate(guard, 100L) is ReplayDecision.Accept)

        val atBoundary = evaluate(guard, 100L + FrameLimits.RELAY_SEQ_WINDOW)
        assertTrue("Expected Accept at +64 boundary, got $atBoundary", atBoundary is ReplayDecision.Accept)
        assertEquals(164L, guard.highestAcceptedSeq())
    }

    @Test
    fun `one beyond forward window and older sequences are refused`() {
        val guard = newGuard()
        assertTrue(evaluate(guard, 100L) is ReplayDecision.Accept)

        val beyondForward = evaluate(guard, 100L + FrameLimits.RELAY_SEQ_WINDOW + 1L)
        assertTrue("Expected Reject at +65, got $beyondForward", beyondForward is ReplayDecision.Reject)

        val older = evaluate(guard, 100L - 1L)
        assertTrue("Expected Reject for older seq 99, got $older", older is ReplayDecision.Reject)
        assertEquals(100L, guard.highestAcceptedSeq())
    }

    @Test
    fun `integer overflow at Long max is refused safely`() {
        val guard = newGuard()
        assertTrue(evaluate(guard, Long.MAX_VALUE - 1L) is ReplayDecision.Accept)
        assertTrue(evaluate(guard, Long.MAX_VALUE) is ReplayDecision.Accept)
        assertEquals(Long.MAX_VALUE, guard.highestAcceptedSeq())

        val wrappedZero = evaluate(guard, 0L)
        assertTrue("Expected Reject for wrapped 0 after Long.MAX_VALUE", wrappedZero is ReplayDecision.Reject)

        val lowStartGuard = newGuard()
        assertTrue(evaluate(lowStartGuard, 10L) is ReplayDecision.Accept)
        val hugeJump = evaluate(lowStartGuard, Long.MAX_VALUE)
        assertTrue("Expected Reject for jump to Long.MAX_VALUE", hugeJump is ReplayDecision.Reject)
    }

    @Test
    fun `negative sequence is refused`() {
        val guard = newGuard()
        val negativeInitial = evaluate(guard, -1L)
        assertTrue("Expected Reject for -1 on empty guard, got $negativeInitial", negativeInitial is ReplayDecision.Reject)
        assertEquals(ReplayGuard.NO_SEQUENCE, guard.highestAcceptedSeq())

        assertTrue(evaluate(guard, 5L) is ReplayDecision.Accept)
        val negativeAfterAccept = evaluate(guard, -1L)
        assertTrue(negativeAfterAccept is ReplayDecision.Reject)
    }

    @Test
    fun `reset on new session accepts initial sequence again`() {
        val guard = newGuard()
        assertTrue(evaluate(guard, 1L) is ReplayDecision.Accept)
        assertTrue(evaluate(guard, 2L) is ReplayDecision.Accept)
        assertTrue(evaluate(guard, 3L) is ReplayDecision.Accept)
        assertEquals(3L, guard.highestAcceptedSeq())

        guard.reset()
        assertEquals(ReplayGuard.NO_SEQUENCE, guard.highestAcceptedSeq())
        assertTrue(evaluate(guard, 1L) is ReplayDecision.Accept)
        assertEquals(1L, guard.highestAcceptedSeq())
    }

    @Test
    fun `privacy - refusal reason does not leak sequence history`() {
        val guard = newGuard()
        val sentinelSeq = 987_654L
        assertTrue(evaluate(guard, sentinelSeq) is ReplayDecision.Accept)

        val olderReject = evaluate(guard, 123_456L) as ReplayDecision.Reject
        val gapReject = evaluate(guard, sentinelSeq + 500L) as ReplayDecision.Reject

        assertNoSecretLeaks(
            olderReject.reason + "|" + gapReject.reason,
            listOf(sentinelSeq.toString(), "123456", (sentinelSeq + 500L).toString()),
        )
    }
}
