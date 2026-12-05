package com.inscopexlabs.gitana.gitbridge.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.test.runTest

/**
 * E6 — Pairing challenge lifecycle: generation, storage, operator-only
 * exposure, clearing on confirmation.
 */
class PairingChallengeLifecycleTest {

    // ---------------------------------------------------------------
    // Generation
    // ---------------------------------------------------------------

    @Test
    fun `challenge is generated when session enters awaiting-pairing state`() = runTest {
        val harness = E6SessionHarness()
        val created = harness.createAwaitingSession()

        assertEquals(SessionState.AWAITING_PIN, created.session.state)
        val record = harness.repository.find(created.session.id)
        assertNotNull(record)
        assertNotNull(record!!.pairingChallenge)
        assertEquals(created.session.id, record.session.id)
    }

    @Test
    fun `challenge uses SecureRandom, not Random or Math random`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(42_719))
        val created = harness.createAwaitingSession()

        assertTrue("Expected SecureRandom to be queried", harness.secureRandom.nextIntCalls.get() >= 1)
        assertEquals(1_000_000, harness.secureRandom.lastBound.get())
        assertEquals("042719", harness.sessions.pairingChallengeForOperator(created.session.id))
    }

    @Test
    fun `challenge format matches contract (six decimal digits, leading zeros preserved)`() = runTest {
        val zeroHarness = E6SessionHarness(scriptedRandomInts = listOf(0))
        val createdZero = zeroHarness.createAwaitingSession(taskId = "task-zero")
        assertEquals("000000", zeroHarness.sessions.pairingChallengeForOperator(createdZero.session.id))

        val smallHarness = E6SessionHarness(scriptedRandomInts = listOf(123))
        val createdSmall = smallHarness.createAwaitingSession(taskId = "task-small")
        val small = smallHarness.sessions.pairingChallengeForOperator(createdSmall.session.id)
        assertEquals("000123", small)
        assertTrue(Regex("^\\d{6}$").matches(small!!))
    }

    @Test
    fun `challenge generation does not reuse a prior session's challenge`() = runTest {
        val generated = mutableSetOf<String>()
        repeat(100) { idx ->
            val harness = E6SessionHarness()
            val created = harness.createAwaitingSession(taskId = "task-uniq-$idx")
            val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!
            assertTrue(Regex("^\\d{6}$").matches(challenge))
            generated += challenge
        }
        // Across 100 uniform 6-digit samples (10^6 space), distinct count is well above 90.
        assertTrue("Expected diverse challenges across 100 samples, got ${generated.size}", generated.size >= 90)
    }

    // ---------------------------------------------------------------
    // Operator-only exposure
    // ---------------------------------------------------------------

    @Test
    fun `operator surface exposes challenge while awaiting pairing`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(73_901))
        val created = harness.createAwaitingSession()

        val operatorChallenge = harness.sessions.pairingChallengeForOperator(created.session.id)
        assertEquals("073901", operatorChallenge)
    }

    @Test
    fun `every agent-facing surface omits challenge during awaiting pairing`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(73_901))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!

        val agentSurfaces = mutableListOf<String>()
        agentSurfaces += created.session.toString()
        agentSurfaces += created.credential.secret
        agentSurfaces += created.credential.handover

        val panelResult = harness.sessions.buildNavigationPanel(created.session.id)
        assertTrue(panelResult is PanelBuildResult.Built)
        agentSurfaces += (panelResult as PanelBuildResult.Built).panel

        val statusCmd = harness.draftCommands.handle(created.session, "status")
        assertTrue(statusCmd is CommandResult.Accepted)
        agentSurfaces += (statusCmd as CommandResult.Accepted).panelHint

        agentSurfaces.forEach { surface ->
            assertFalse("Challenge leaked onto agent surface: $surface", surface.contains(challenge))
        }
    }

    // ---------------------------------------------------------------
    // Clearing on confirmation
    // ---------------------------------------------------------------

    @Test
    fun `challenge is cleared from session record on confirmation`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(51_204))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!

        val updated = harness.sessions.confirmPairing(created.session.id, challenge)
        assertTrue("Expected Updated after confirmation, got $updated", updated is SessionResult.Updated)
        assertEquals(SessionState.ACTIVE, (updated as SessionResult.Updated).session.state)

        assertNull(harness.sessions.pairingChallengeForOperator(created.session.id))
        assertNull(harness.repository.find(created.session.id)?.pairingChallenge)
    }

    @Test
    fun `challenge is not present in any surface after confirmation`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(51_204))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!

        val confirmed = harness.sessions.confirmPairing(created.session.id, challenge) as SessionResult.Updated
        val activeSession = confirmed.session

        assertNull(harness.sessions.pairingChallengeForOperator(activeSession.id))
        assertNull(harness.repository.find(activeSession.id)?.pairingChallenge)

        listOf(
            SurfaceNode.HUB,
            SurfaceNode.DRAFT,
            SurfaceNode.PREVIEW,
            SurfaceNode.APPROVAL,
            SurfaceNode.RESULT,
            SurfaceNode.WAIT,
        ).forEach { node ->
            val built = harness.sessions.buildNavigationPanel(activeSession.id, node = node)
            assertTrue("Expected panel built for $node, got $built", built is PanelBuildResult.Built)
            assertFalse(
                "Challenge still present on $node after confirmation",
                (built as PanelBuildResult.Built).panel.contains(challenge),
            )
        }
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `privacy - challenge value is never logged`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(84_219))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!

        harness.sessions.confirmPairing(created.session.id, "000000")
        harness.sessions.confirmPairing(created.session.id, challenge)

        assertTrue("Expected lifecycle logs to be emitted", harness.logger.lines.isNotEmpty())
        harness.logger.lines.forEach { logLine ->
            assertFalse("Challenge value leaked to log: $logLine", logLine.contains(challenge))
        }
    }

    @Test
    fun `privacy - challenge is not persisted to disk`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(93_507))
        val created = harness.createAwaitingSession()
        val record = harness.repository.find(created.session.id)!!
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!

        assertEquals("InMemorySessionRepository", harness.repository.javaClass.simpleName)
        assertFalse(record.toString().contains(challenge))
        assertFalse(created.session.toString().contains(challenge))
    }
}
