/**
 * E7 — Mutation rollback: refused commands leave the draft byte-for-byte
 * unchanged.
 *
 * Plan reference: §12 "Deficiencies" bullet 2; §12 "Required tests" bullet 3.
 *
 * Plan warning (verbatim): *"`set` attempts rollback when over limit; `append`
 * notes rollback is complex and may leave a mutated draft after refusal. A
 * refused command must have no state side effect."*
 *
 * This is a PROBABLE PRODUCTION DEFECT — the plan explicitly says `append`'s
 * rollback is "complex" and "may leave a mutated draft." If item 4's tests
 * fail against current code, that is a production fix, not a test
 * weakening. Escalate; do not soft-pedal the assertion.
 *
 * Proves:
 *   - a refused `set` leaves draft content byte-for-byte unchanged
 *   - a refused `append` leaves draft content byte-for-byte unchanged
 *   - a refused `replace` leaves draft content byte-for-byte unchanged
 *   - a refused command does NOT advance sequence
 *   - a refused command does NOT consume budget
 *   - after a refusal, the draft is still committable (state not corrupt)
 *
 * "Byte-for-byte" is the assertion — not "length unchanged," not "same
 * string." A partial append that leaves extra bytes behind is the failure
 * mode this test exists to catch.
 *
 * Depends on D-E7-4 (which commands mutate state) and D-E7-7 (budget model).
 */
package com.inscope.gitana.bridge.core.session

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class DraftCommandServiceRollbackTest {

    private fun newServiceUnderTest(): FakeDraftCommandService =
        fail("TODO: newServiceUnderTest helper")

    private fun draftBytes(_service: FakeDraftCommandService, _session: FakeSession): ByteArray =
        fail("TODO: draftBytes helper")

    private fun sequenceOf(_service: FakeDraftCommandService, _session: FakeSession): Long =
        fail("TODO: sequenceOf helper")

    private fun budgetRemaining(_service: FakeDraftCommandService, _session: FakeSession): Int =
        fail("TODO: budgetRemaining helper")

    // ---------------------------------------------------------------
    // Byte-for-byte rollback
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — PROBABLE DEFECT: fail against current code expected")
    fun `refused set (over limit) leaves draft bytes byte-for-byte unchanged`() = runTest {
        TODO("capture bytes; attempt over-limit set; capture bytes; assert equal")
    }

    @Test @Ignore("E7: scaffold — PROBABLE DEFECT: append rollback is 'complex' per plan")
    fun `refused append (over limit) leaves draft bytes byte-for-byte unchanged`() = runTest {
        TODO("capture bytes; attempt over-limit append; capture bytes; assert equal — DO NOT weaken")
    }

    @Test @Ignore("E7: scaffold — PROBABLE DEFECT: fail against current code expected")
    fun `refused replace (over limit) leaves draft bytes byte-for-byte unchanged`() = runTest {
        TODO("same as set/append for replace")
    }

    @Test @Ignore("E7: scaffold")
    fun `refused command on unknown field leaves draft bytes unchanged`() = runTest {
        TODO("refused on parser grounds; capture/compare bytes")
    }

    // ---------------------------------------------------------------
    // Refusals do not advance sequence or budget
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `refused command does not advance sequence`() = runTest {
        TODO("capture sequence; attempt refused command; assert unchanged")
    }

    @Test @Ignore("E7: scaffold")
    fun `refused command does not consume budget`() = runTest {
        TODO("capture budget; attempt refused command; assert unchanged")
    }

    // ---------------------------------------------------------------
    // Post-refusal state is healthy
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `after a refusal, a valid command still succeeds`() = runTest {
        TODO("refuse; then valid set; assert accepted")
    }

    @Test @Ignore("E7: scaffold")
    fun `after a refusal, the draft is still committable`() = runTest {
        TODO("refuse; then preview+commit; assert success")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `refusal exception contains no draft content`() = runTest {
        TODO("assert error text does not echo draft bytes")
    }
}