/**
 * E8 — Atomic consumption: two concurrent presentations consume exactly once.
 *
 * Plan reference: §13 "Deficiencies" item 2; §13 "Required tests" bullet 3.
 *
 * Plan warning (verbatim): *"Atomic consumption under concurrency is not
 * established by ConcurrentHashMap alone. `present()` performs multiple
 * read/check/mutate steps; prove caller serialization or implement atomic
 * per-entry processing."*
 *
 * This is a PROBABLE PRODUCTION DEFECT — the plan explicitly names the race
 * window. If item 2's tests fail against current code, that is a production
 * fix (per-entry mutex, ConcurrentHashMap.compute, or actor), not a test
 * weakening.
 *
 * The single-flight invariant:
 *   - Two identical presents, concurrent: exactly one dispatch, both return
 *     the SAME cached reply
 *   - Two different-binding presents, concurrent: one dispatch, one
 *     LINK_REUSE (each hits its own binding check)
 *
 * The second invariant is subtle: an identical retry should get the cached
 * reply (not LINK_REUSE), even if it arrives during the first dispatch. That
 * requires the second call to BLOCK on the cache being populated. If the
 * current implementation returns LINK_REUSE for the concurrent identical
 * case, that violates the exact-retry contract — escalate.
 *
 * Depends on D-E8-3 (surface), D-E8-4 (execution path).
 */
package com.inscope.gitana.bridge.core.session

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class CapabilityRegistryAtomicConsumptionTest {

    private fun newRegistryUnderTest(): FakeCapabilityRegistry =
        fail("TODO: newRegistryUnderTest helper — see D-E8-3")

    // ---------------------------------------------------------------
    // Identical concurrent presents
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — PROBABLE DEFECT: fail against current code expected")
    fun `two concurrent identical presents dispatch exactly once`() = runTest {
        TODO("launch two present(same cap) in parallel; assert dispatchSpy.count == 1")
    }

    @Test @Ignore("E8: scaffold — PROBABLE DEFECT")
    fun `two concurrent identical presents return the same reply bytes`() = runTest {
        TODO("launch two; capture both results; assert byte-equal to cached reply")
    }

    @Test @Ignore("E8: scaffold — PROBABLE DEFECT")
    fun `two concurrent identical presents do not return LINK_REUSE`() = runTest {
        TODO("exact-retry contract: concurrent identical presents return cache, not LINK_REUSE")
    }

    // ---------------------------------------------------------------
    // Different-binding concurrent presents
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `two concurrent presents with different fingerprints: one dispatches, one refuses`() = runTest {
        TODO("launch present(cap, fpA) and present(cap, fpB); assert one dispatch, one refusal")
    }

    @Test @Ignore("E8: scaffold")
    fun `different-binding second present triggers LINK_REUSE, not cache return`() = runTest {
        TODO("assert second result == LINK_REUSE")
    }

    // ---------------------------------------------------------------
    // Three-way concurrency
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — PROBABLE DEFECT")
    fun `three concurrent identical presents dispatch exactly once`() = runTest {
        TODO("launch three; assert dispatchSpy.count == 1, all return cached reply")
    }

    // ---------------------------------------------------------------
    // Post-contention health
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `after contention, a new capability works normally`() = runTest {
        TODO("contend on cap A; new cap B dispatches normally")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `contention does not leak capability value or reply bytes between concurrent calls`() = runTest {
        TODO("capture concurrent outputs; assert cap value absent; assert reply bytes only where expected")
    }
}