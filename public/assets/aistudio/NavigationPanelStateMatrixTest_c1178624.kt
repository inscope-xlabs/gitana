/**
 * E6 — Exhaustive state matrix: every state maps to an intended panel or
 * refusal.
 *
 * Plan reference: §11 "Deficiencies" bullet 6: "Exhaustively map locked,
 * awaiting pairing, active, paused, suspended, expired and terminal states
 * to intended panel/refusal."
 *
 * Seven states × (panel-produced | refusal-produced) = the matrix. Each cell
 * must have exactly one defined outcome. There is no "undefined" state.
 *
 * This test is the machine-checkable version of the state machine. If a new
 * state is added without updating the panel builder, this test catches it.
 *
 * Depends on D-E6-8 (state enum values).
 */
package com.inscope.gitana.bridge.core.session

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class NavigationPanelStateMatrixTest {

    private fun newSessionInState(_state: SessionState): FakeSession =
        fail("TODO: newSessionInState helper — see D-E6-8")

    // ---------------------------------------------------------------
    // Per-state matrix
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `locked state produces locked-onboarding panel or refusal per contract`() {
        TODO("assert outcome for locked state")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `awaiting-pairing state produces locked onboarding with pairing hint or refusal per contract`() {
        TODO("assert awaiting-pairing outcome")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `active state produces full STATE/TASK/DRAFT/LAST/COMMANDS panel`() {
        TODO("assert active produces full panel")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `paused state produces a paused panel or refusal per contract`() {
        TODO("assert paused outcome — mutation commands likely omitted")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `suspended state produces a suspended panel or refusal per contract`() {
        TODO("assert suspended outcome")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `expired state produces a refusal, never a stale panel`() {
        TODO("assert expired state refuses")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `terminal state produces a terminal panel or refusal per contract`() {
        TODO("assert terminal outcome")
    }

    // ---------------------------------------------------------------
    // Cross-state invariants
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `no mutation commands are emitted in any non-active state`() {
        TODO("enumerate all states; assert COMMANDS block has no mutations outside active")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `every state produces exactly one outcome — panel or refusal, never both and never neither`() {
        TODO("exhaustive matrix — no undefined case")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold")
    fun `refusal panels for non-active states do not leak state contents`() {
        TODO("assert refusals are generic, not 'locked because draft=…'")
    }
}