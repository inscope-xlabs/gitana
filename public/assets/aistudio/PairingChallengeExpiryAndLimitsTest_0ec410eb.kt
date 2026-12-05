/**
 * E6 — Challenge expiry, retry/guess limits, invalidation.
 *
 * Plan reference: §11 "Deficiencies" bullet 2 (expiry/limits portion):
 * "Verify challenge expiry, retry/guess limits and invalidation; randomness
 * alone is insufficient."
 *
 * Proves:
 *   - challenge expires after TTL per D-E6-5
 *   - expiry transitions state per contract
 *   - after N wrong guesses, challenge invalidates per D-E6-6
 *   - invalidation is not silent — operator is alerted, or state transitions
 *   - a wrong guess does not extend or reset the expiry window
 *   - a correct guess on the final attempt succeeds (boundary correctness)
 *
 * Depends on D-E6-5 (expiry) and D-E6-6 (retry limits).
 * If no Clock seam exists, escalate as testability prerequisite — do not use
 * Thread.sleep.
 */
package com.inscope.gitana.bridge.core.session

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class PairingChallengeExpiryAndLimitsTest {

    private fun newSessionWithClock(_nowMillis: Long): FakeSession =
        fail("TODO: newSessionWithClock helper — escalate if no Clock seam")

    // ---------------------------------------------------------------
    // Expiry
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-5")
    fun `challenge valid just before TTL is accepted`() {
        TODO("advance clock to TTL-1ms; present correct guess; assert accepted")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-5")
    fun `challenge at exact TTL boundary is accepted or refused per contract`() {
        TODO("record operator (> vs >=) from D-E6-5")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-5")
    fun `challenge just after TTL is refused`() {
        TODO("advance clock to TTL+1ms; present correct guess; assert refused")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-5")
    fun `challenge expiry transitions state per contract`() {
        TODO("assert state change: awaiting -> expired, or awaiting -> locked, per D-E6-5")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-5")
    fun `expired challenge is not present in operator surface`() {
        TODO("post-expiry, operator accessor returns null/empty")
    }

    // ---------------------------------------------------------------
    // Retry / guess limits
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-6")
    fun `N-1 wrong guesses leave challenge valid`() {
        TODO("submit N-1 wrong guesses; assert challenge still active")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-6")
    fun `Nth wrong guess invalidates the challenge`() {
        TODO("submit N wrong guesses; assert invalidated")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-6")
    fun `correct guess on the final allowed attempt succeeds`() {
        TODO("submit N-1 wrongs, then correct; assert accepted (boundary)")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-6")
    fun `invalidation transitions state per contract`() {
        TODO("assert state: awaiting -> suspended, or terminal, per D-E6-6")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-6")
    fun `invalidation alerts operator`() {
        TODO("assert operator-visible notification/status change; not silent")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-6")
    fun `wrong guesses do not extend the expiry window`() {
        TODO("submit wrongs; advance clock past TTL; assert refusal")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-6")
    fun `attempt counter is per-challenge, not per-session`() {
        TODO("invalidate; issue new challenge; assert fresh counter — or confirm per-session")
    }

    @Test @Ignore("E6: scaffold")
    fun `privacy: guess failure reason does not reveal the correct challenge`() {
        TODO("assert exception text is generic ('invalid challenge') not 'wrong, was 123456'")
    }

    @Test @Ignore("E6: scaffold")
    fun `privacy: wrong-guess attempts are not logged with the supplied value`() {
        TODO("assert guess value absent from log output")
    }
}