/**
 * E4 — Expiry boundaries: at-now, future-issued, negative lifetime, max
 * lifetime, one millisecond over max.
 *
 * Plan reference: §9 "Deficiencies" item 4.
 * Primary source: bridge/relay/.../ReplayGuard.kt
 *
 * Contract (plan §9 current evidence): 300-second max lifetime, expired
 * frames dropped non-fatally.
 *
 * Depends on D-E4-5 (expiry operator and types) being closed. Do NOT assume
 * E8's `now > expiresAtMillis` semantics — confirm independently.
 *
 * Uses virtual clock — inject a fixed `now` or a `Clock` seam so the tests
 * are deterministic. Do not sleep.
 */
package com.inscope.gitana.bridge.relay

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class ReplayGuardExpiryTest {

    // TODO: adjust after D-E4-5. If ReplayGuard takes a Clock, pass a fake.
    // If it uses System.currentTimeMillis() directly, that is a production
    // prerequisite — escalate rather than write a slow/flaky test.
    private fun newGuardWithClock(_now: Long): Unit =
        fail("TODO: newGuardWithClock helper not implemented — see D-E4-5")

    @Test @Ignore("E4: scaffold — depends on D-E4-5")
    fun `frame exactly at max lifetime boundary is accepted or refused per contract`() {
        TODO("issue at T, present at T+300_000; assert per recorded operator (> vs >=)")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-5")
    fun `frame one millisecond before max lifetime is accepted`() {
        TODO("issue at T, present at T+299_999; assert accepted")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-5")
    fun `frame one millisecond past max lifetime is refused`() {
        TODO("issue at T, present at T+300_001; assert REFUSED")
    }

    @Test @Ignore("E4: scaffold")
    fun `frame issued in the future is refused`() {
        TODO("issue at T+10_000, present at T; assert REFUSED (not accepted as 'not yet expired')")
    }

    @Test @Ignore("E4: scaffold")
    fun `negative lifetime is refused`() {
        TODO("construct frame with maxLifetime < 0; assert REFUSED")
    }

    @Test @Ignore("E4: scaffold")
    fun `expired drop is non-fatal (no exception, no error surfacing)`() {
        TODO("assert drop returns DROP state, no throw, no adapter/emit")
    }

    @Test @Ignore("E4: scaffold")
    fun `expiry check is monotonic with sequence — neither overrides the other`() {
        TODO("present a frame that is BOTH expired and duplicate; assert one clear outcome (document which)")
    }

    @Test @Ignore("E4: scaffold")
    fun `privacy: expiry refusal reason does not leak issue timestamp`() {
        TODO("assert Refused/expired error does not echo issuedAt or the frame body")
    }
}