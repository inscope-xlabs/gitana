/**
 * E4 — Drops are non-fatal and never reach the adapter; violations are
 * refused as specified.
 *
 * Plan reference: §9 "Deficiencies" item 7.
 * Primary source: bridge/relay/.../RelayClient.kt
 *
 * Two distinct behaviours asserted:
 *   - DROP path (duplicate, expired): silent, non-fatal, no adapter call,
 *     no error surfaced to the caller.
 *   - REFUSE path (replay outside window, lifetime violation, sequence gap):
 *     surfaced per contract (typed refusal), no adapter call.
 *
 * Depends on D-E4-6 (adapter boundary approach) being closed. Recommended
 * approach: assert against RelayClient's emit/callback surface, since the
 * Path B adapter does not yet exist.
 */
package com.inscope.gitana.bridge.relay

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayReplayAdapterBoundaryTest {

    private fun withEmitSpy(): Unit = fail("TODO: withEmitSpy helper not implemented")
    private fun withRefusalSpy(): Unit = fail("TODO: withRefusalSpy helper not implemented")

    @Test @Ignore("E4: scaffold — depends on D-E4-6")
    fun `duplicate frame is dropped without emitting to downstream`() = runTest {
        TODO("send valid frame; send duplicate; assert emit called once only")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-6")
    fun `expired frame is dropped without emitting to downstream`() = runTest {
        TODO("send expired frame; assert emit not called")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-6")
    fun `dropped frame does not surface an error to caller`() = runTest {
        TODO("assert no exception, no refusal callback, silent drop")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-6")
    fun `replay outside window is refused with typed error`() = runTest {
        TODO("send out-of-window sequence; assert refusal callback invoked, not drop")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-6")
    fun `lifetime violation is refused with typed error`() = runTest {
        TODO("send frame past max lifetime (if REFUSE path per contract) — confirm from ReplayGuard")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-6")
    fun `sequence gap outside window is refused with typed error`() = runTest {
        TODO("send sequence gap exceeding window; assert refusal")
    }

    @Test @Ignore("E4: scaffold")
    fun `privacy: drop and refusal paths do not log frame content`() = runTest {
        TODO("capture logger; assert no payload bytes, no capability, no query string")
    }
}