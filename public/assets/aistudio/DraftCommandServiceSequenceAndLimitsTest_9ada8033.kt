/**
 * E7 — Sequence, UTF-8 byte limits, 512-command budget, integer overflow.
 *
 * Plan reference: §12 "Deficiencies" bullet 5; §12 "Required tests" bullets
 * 5, 6.
 *
 * Proves:
 *   - accepted commands advance sequence exactly once
 *   - refusals do NOT advance sequence
 *   - read-only commands (show, status, preview) do NOT advance sequence
 *   - duplicate/gap/stale sequence inputs are refused
 *   - integer overflow of sequence is refused safely
 *   - 512-command budget enforced
 *   - 64 KB total draft limit measured in UTF-8 bytes
 *   - 2 KB per-command limit measured in UTF-8 bytes
 *   - budget exhaustion refuses further mutations
 *   - limits are per-session, not global
 *
 * Depends on D-E7-4 (per-command sequence model) and D-E7-7 (limits and
 * budget).
 */
package com.inscope.gitana.bridge.core.session

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class DraftCommandServiceSequenceAndLimitsTest {

    private fun newServiceUnderTest(): FakeDraftCommandService =
        fail("TODO: newServiceUnderTest helper")

    // ---------------------------------------------------------------
    // Sequence advance discipline
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — depends on D-E7-4")
    fun `accepted set advances sequence exactly once`() = runTest {
        TODO("capture; execute; assert +1")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-4")
    fun `accepted append advances sequence exactly once`() = runTest {
        TODO("same for append")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-4")
    fun `refused command does not advance sequence`() = runTest {
        TODO("force refusal; assert unchanged")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-4")
    fun `show does not advance sequence`() = runTest {
        TODO("read-only; assert unchanged")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-4")
    fun `status does not advance sequence`() = runTest {
        TODO("read-only; assert unchanged")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-4")
    fun `preview does not advance sequence`() = runTest {
        TODO("preview captures state but is read-only for sequence")
    }

    // ---------------------------------------------------------------
    // Duplicate/gap/stale
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — depends on D-E7-4")
    fun `duplicate sequence input is refused`() = runTest {
        TODO("execute; re-execute with same sequence; assert refusal")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-4")
    fun `stale sequence input is refused`() = runTest {
        TODO("execute twice; execute with sequence 1; assert refusal")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-4")
    fun `gap in sequence input is refused`() = runTest {
        TODO("execute with sequence 5 when expected is 2; assert refusal")
    }

    // ---------------------------------------------------------------
    // Integer overflow
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `sequence integer overflow is refused safely`() = runTest {
        TODO("advance to Long.MAX_VALUE; attempt another; assert refusal, no wrap")
    }

    // ---------------------------------------------------------------
    // 512-command budget
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — depends on D-E7-7")
    fun `512-command budget is enforced`() = runTest {
        TODO("execute 512; assert 512th accepted; 513th refused")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-7")
    fun `budget exhaustion is fail-closed`() = runTest {
        TODO("exhaust; assert typed error, no partial mutation")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-7")
    fun `budget is per-session, not global`() = runTest {
        TODO("exhaust session A; assert session B still has budget")
    }

    // ---------------------------------------------------------------
    // UTF-8 byte limits
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `64 KB total draft limit measured in UTF-8 bytes`() = runTest {
        TODO("multi-byte content at 64KB; assert boundary")
    }

    @Test @Ignore("E7: scaffold")
    fun `64 KB total draft limit +1 byte refused`() = runTest {
        TODO("boundary +1")
    }

    @Test @Ignore("E7: scaffold")
    fun `2 KB per-command limit measured in UTF-8 bytes`() = runTest {
        TODO("multi-byte content at 2KB; assert boundary")
    }

    @Test @Ignore("E7: scaffold")
    fun `2 KB per-command limit +1 byte refused`() = runTest {
        TODO("boundary +1")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `limit refusal does not echo the over-limit content`() = runTest {
        TODO("assert error text does not include the rejected bytes")
    }
}