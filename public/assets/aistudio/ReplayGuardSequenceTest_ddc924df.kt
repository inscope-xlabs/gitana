/**
 * E4 — Sequence window: initial, duplicate, older, edge, beyond, overflow,
 * reset on new session.
 *
 * Plan reference: §9 "Deficiencies" item 3.
 * Primary source: bridge/relay/.../ReplayGuard.kt
 *
 * Contract (plan §9 current evidence):
 *   - 64-sequence window
 *   - duplicate of last accepted sequence is DROPPED (non-fatal)
 *   - older sequence outside window is REFUSED
 *   - gap outside window is REFUSED
 *
 * Depends on D-E4-4 (session reset model) being closed.
 */
package com.inscope.gitana.bridge.relay

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class ReplayGuardSequenceTest {

    // TODO: adjust to real ReplayGuard constructor after D-E4-4.
    private fun newGuard(): Unit = fail("TODO: newGuard helper not implemented")

    // TODO: adjust accept/reject type to the real return type of
    // ReplayGuard.check(...) — enum, sealed result, or boolean+error.
    private fun accept(_seq: Long): Unit = fail("TODO: accept helper not implemented")

    @Test @Ignore("E4: scaffold")
    fun `initial sequence from empty guard is accepted`() {
        TODO("first sequence accepted; assert no state corruption")
    }

    @Test @Ignore("E4: scaffold")
    fun `monotonic sequence advances cleanly`() {
        TODO("accept 1, 2, 3, 4; assert all accepted")
    }

    @Test @Ignore("E4: scaffold")
    fun `duplicate of last accepted sequence is dropped non-fatally`() {
        TODO("accept 5; re-present 5; assert DROP (not refuse, not throw)")
    }

    @Test @Ignore("E4: scaffold")
    fun `duplicate inside window (not just last) is dropped`() {
        TODO("accept 5,6,7; re-present 5; assert DROP")
    }

    @Test @Ignore("E4: scaffold")
    fun `older sequence at window boundary is accepted`() {
        TODO("accept 100; present 100-64; assert accepted (or per contract)")
    }

    @Test @Ignore("E4: scaffold")
    fun `one beyond window is refused`() {
        TODO("accept 100; present 100-65; assert REFUSED")
    }

    @Test @Ignore("E4: scaffold")
    fun `integer overflow at Long max is refused safely`() {
        TODO("accept Long.MAX_VALUE - 1; present Long.MAX_VALUE; then present 0; assert refused, no wrap")
    }

    @Test @Ignore("E4: scaffold")
    fun `negative sequence is refused`() {
        TODO("present -1; assert REFUSED")
    }

    @Test @Ignore("E4: scaffold")
    fun `reset on new session accepts initial sequence again`() {
        TODO("accept 1,2,3; reset for new session; present 1; assert accepted — see D-E4-4")
    }

    @Test @Ignore("E4: scaffold")
    fun `privacy: refusal reason does not leak sequence history`() {
        TODO("assert Refused sequence error does not expose window contents or prior sequence values")
    }
}