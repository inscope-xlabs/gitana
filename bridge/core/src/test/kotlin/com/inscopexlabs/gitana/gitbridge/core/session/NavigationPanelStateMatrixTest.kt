package com.inscopexlabs.gitana.gitbridge.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E6 — Exhaustive state matrix: every state maps to an intended panel or
 * refusal.
 */
class NavigationPanelStateMatrixTest {

    // ---------------------------------------------------------------
    // Per-state matrix
    // ---------------------------------------------------------------

    @Test
    fun `locked state produces locked-onboarding panel or refusal per contract`() {
        val harness = E6SessionHarness()
        val created = harness.fakeSessionRecord(state = SessionState.CREATED, challenge = null).session

        val defaultRes = harness.panelBuilder.build(created, node = null)
        assertTrue(defaultRes is PanelBuildResult.Built)
        assertEquals(SurfaceNode.LOCKED, (defaultRes as PanelBuildResult.Built).node)

        val hubRefused = harness.panelBuilder.build(created, node = SurfaceNode.HUB)
        assertTrue(hubRefused is PanelBuildResult.Rejected)
        assertEquals(PanelBuildRejection.INVALID_STATE, (hubRefused as PanelBuildResult.Rejected).kind)
    }

    @Test
    fun `awaiting-pairing state produces locked onboarding with pairing hint or refusal per contract`() {
        val harness = E6SessionHarness()
        val awaiting = harness.fakeSessionRecord(state = SessionState.AWAITING_PIN, challenge = "042719").session

        val res = harness.panelBuilder.build(awaiting, node = null, pairingChallenge = "042719")
        assertTrue(res is PanelBuildResult.Built)
        val built = res as PanelBuildResult.Built
        assertEquals(SurfaceNode.LOCKED, built.node)
        assertTrue(built.panel.contains("pairing pending"))
        assertFalse(built.panel.contains("042719"))

        // Active nodes must be refused while awaiting pairing.
        assertTrue(harness.panelBuilder.build(awaiting, node = SurfaceNode.DRAFT) is PanelBuildResult.Rejected)
    }

    @Test
    fun `active state produces full STATE TASK DRAFT LAST COMMANDS panel`() {
        val harness = E6SessionHarness()
        val active = harness.fakeSessionRecord(state = SessionState.ACTIVE, challenge = null).session

        val res = harness.panelBuilder.build(active, node = null)
        assertTrue(res is PanelBuildResult.Built)
        val built = res as PanelBuildResult.Built
        assertEquals(SurfaceNode.HUB, built.node)
        listOf("STATE", "TASK", "DRAFT", "LAST", "COMMANDS").forEach { block ->
            assertTrue("Missing block $block", built.panel.contains(block))
        }
    }

    @Test
    fun `paused state produces a paused panel or refusal per contract`() {
        val harness = E6SessionHarness()
        val suspended = harness.fakeSessionRecord(state = SessionState.SUSPENDED, challenge = null).session

        // Note: pause() transitions ACTIVE -> SUSPENDED in SessionState.
        val res = harness.panelBuilder.build(suspended, node = null)
        assertTrue(res is PanelBuildResult.Rejected)
        assertEquals(PanelBuildRejection.INVALID_STATE, (res as PanelBuildResult.Rejected).kind)
    }

    @Test
    fun `suspended state produces a suspended panel or refusal per contract`() {
        val harness = E6SessionHarness()
        val suspended = harness.fakeSessionRecord(state = SessionState.SUSPENDED, challenge = null).session

        listOf<SurfaceNode?>(null, SurfaceNode.LOCKED, SurfaceNode.HUB, SurfaceNode.DRAFT, SurfaceNode.PREVIEW).forEach { node ->
            val res = harness.panelBuilder.build(suspended, node = node)
            assertTrue("Expected refusal for SUSPENDED with node=$node, got $res", res is PanelBuildResult.Rejected)
            assertEquals(PanelBuildRejection.INVALID_STATE, (res as PanelBuildResult.Rejected).kind)
        }
    }

    @Test
    fun `expired state produces a refusal, never a stale panel`() {
        val harness = E6SessionHarness()
        val expired = harness.fakeSessionRecord(state = SessionState.EXPIRED, challenge = null).session

        val res = harness.panelBuilder.build(expired, node = null)
        assertTrue(res is PanelBuildResult.Rejected)
        assertEquals(PanelBuildRejection.SESSION_EXPIRED, (res as PanelBuildResult.Rejected).kind)
    }

    @Test
    fun `terminal state produces a terminal panel or refusal per contract`() {
        val harness = E6SessionHarness()
        listOf(SessionState.COMPLETED, SessionState.REVOKED).forEach { terminalState ->
            val terminal = harness.fakeSessionRecord(state = terminalState, challenge = null).session
            val res = harness.panelBuilder.build(terminal, node = null)
            assertTrue("Expected refusal for $terminalState, got $res", res is PanelBuildResult.Rejected)
            assertEquals(PanelBuildRejection.SESSION_TERMINAL, (res as PanelBuildResult.Rejected).kind)
        }
    }

    // ---------------------------------------------------------------
    // Cross-state invariants
    // ---------------------------------------------------------------

    @Test
    fun `no mutation commands are emitted in any non-active state`() {
        val harness = E6SessionHarness()
        val nonActiveStates = SessionState.entries.filter { it != SessionState.ACTIVE }

        nonActiveStates.forEach { state ->
            val session = harness.fakeSessionRecord(state = state, challenge = null).session
            val candidateNodes = listOf<SurfaceNode?>(null) + SurfaceNode.entries
            candidateNodes.forEach { node ->
                val result = harness.panelBuilder.build(session, node = node)
                if (result is PanelBuildResult.Built) {
                    E6SessionHarness.MUTATION_COMMANDS.forEach { mutation ->
                        assertFalse(
                            "Mutation command '&cmd=$mutation' emitted in non-active state=$state node=$node",
                            result.panel.contains("&cmd=$mutation"),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `every state produces exactly one outcome - panel or refusal, never both and never neither`() {
        val harness = E6SessionHarness()
        // Exhaustively iterates every SessionState enum constant.
        val observedStates = SessionState.entries.toSet()
        assertEquals(7, observedStates.size)

        observedStates.forEach { state ->
            val session = harness.fakeSessionRecord(state = state, challenge = null).session
            val outcome = harness.panelBuilder.build(session, node = null)
            when (outcome) {
                is PanelBuildResult.Built -> assertTrue(outcome.panel.isNotBlank())
                is PanelBuildResult.Rejected -> assertTrue(outcome.reason.isNotBlank())
            }
        }
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `refusal panels for non-active states do not leak state contents`() {
        val harness = E6SessionHarness()
        val sensitiveDraft = "secret draft content"
        val sensitiveOutcome = "secret last outcome"

        listOf(SessionState.SUSPENDED, SessionState.EXPIRED, SessionState.COMPLETED, SessionState.REVOKED).forEach { state ->
            val session = harness.fakeSessionRecord(state = state, challenge = null).session
            val rejected = harness.panelBuilder.build(
                session = session,
                lastOutcome = sensitiveOutcome,
                draftSummary = sensitiveDraft,
                pairingChallenge = "042719",
            ) as PanelBuildResult.Rejected

            assertFalse(rejected.reason.contains(sensitiveDraft))
            assertFalse(rejected.reason.contains(sensitiveOutcome))
            assertFalse(rejected.reason.contains("042719"))
            assertFalse(rejected.reason.contains(session.grant.taskId))
        }
    }
}
