/**
 * E7 — Per-session serialization: concurrent same-session commands cannot
 * both succeed or corrupt draft state.
 *
 * Plan reference: §12 "Deficiencies" bullet 3; §12 "Required tests" bullet 4.
 *
 * Plan warning (verbatim): *"`ConcurrentHashMap` does not serialize mutations
 * of each mutable per-session state. Concurrent same-session commands must
 * not both succeed or corrupt draft state."*
 *
 * This is a PROBABLE PRODUCTION DEFECT — the plan explicitly flags that
 * ConcurrentHashMap at the map level does not serialize per-entry mutation.
 * If item 5's tests fail against current code, that is a production fix, not
 * a test weakening.
 *
 * Proves:
 *   - two concurrent `set` commands on the same session: exactly one succeeds
 *   - two concurrent `append` commands on the same session: exactly one succeeds (or both apply atomically — confirm from contract)
 *   - concurrent sequence advances: sequence advances exactly once per
 *     accepted command, never twice for one command
 *   - concurrent budget consumption: never exceeds the budget
 *   - concurrent commands on DIFFERENT sessions do not contend
 *
 * Depends on D-E7-3 (state storage) and D-E7-7 (budget model).
 */
package com.inscope.gitana.bridge.core.session

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class DraftCommandServiceConcurrencyTest {

    private fun newServiceUnderTest(): FakeDraftCommandService =
        fail("TODO: newServiceUnderTest helper")

    // ---------------------------------------------------------------
    // Concurrent mutations
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — PROBABLE DEFECT: fail against current code expected")
    fun `two concurrent set commands yield exactly one accepted`() = runTest {
        TODO("launch two set on same session; assert exactly one accepted, one refused — OR both accepted with atomic merge per contract")
    }

    @Test @Ignore("E7: scaffold — PROBABLE DEFECT")
    fun `two concurrent append commands do not corrupt draft bytes`() = runTest {
        TODO("launch two append; assert final bytes are a valid state (one applied or both applied atomically)")
    }

    @Test @Ignore("E7: scaffold")
    fun `two concurrent new commands yield exactly one open draft`() = runTest {
        TODO("launch two new; assert only one draft exists")
    }

    // ---------------------------------------------------------------
    // Sequence integrity under concurrency
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — PROBABLE DEFECT")
    fun `sequence advances exactly once per accepted command, never twice`() = runTest {
        TODO("launch N concurrent commands; assert final sequence == number accepted")
    }

    @Test @Ignore("E7: scaffold — PROBABLE DEFECT")
    fun `sequence does not skip or duplicate under contention`() = runTest {
        TODO("capture sequence values from concurrent accepts; assert strictly monotonic, no gaps")
    }

    // ---------------------------------------------------------------
    // Budget integrity under concurrency
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `budget is never exceeded under concurrent commands`() = runTest {
        TODO("launch 513 concurrent commands; assert exactly 512 accepted, 1 refused")
    }

    // ---------------------------------------------------------------
    // Cross-session independence
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `concurrent commands on different sessions do not contend`() = runTest {
        TODO("launch concurrent commands on N sessions; assert all accepted")
    }

    // ---------------------------------------------------------------
    // Post-contention health
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `after contention, a sequential command succeeds`() = runTest {
        TODO("contend; then sequential; assert success")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `contention does not leak draft bytes between sessions`() = runTest {
        TODO("concurrent commands on A and B; assert A's draft never appears in B's output")
    }
}