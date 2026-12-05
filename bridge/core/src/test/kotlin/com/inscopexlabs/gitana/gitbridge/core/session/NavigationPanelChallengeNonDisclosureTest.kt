package com.inscopexlabs.gitana.gitbridge.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E6 — Six-digit-number non-disclosure: the no-op detection block must
 * become a real rejection.
 */
class NavigationPanelChallengeNonDisclosureTest {

    // ---------------------------------------------------------------
    // The challenge value must be refused on every surface
    // ---------------------------------------------------------------

    @Test
    fun `challenge in lastOutcome is refused or scrubbed`() {
        val harness = E6SessionHarness()
        val challenge = "042719"
        val record = harness.fakeSessionRecord(state = SessionState.ACTIVE, challenge = challenge)

        val result = harness.panelBuilder.build(
            session = record.session,
            node = SurfaceNode.HUB,
            lastOutcome = "ok code=$challenge",
            pairingChallenge = challenge,
        )

        assertTrue("Expected rejection when challenge injected in lastOutcome, got $result", result is PanelBuildResult.Rejected)
        val rejected = result as PanelBuildResult.Rejected
        assertEquals(PanelBuildRejection.INVALID_STATE, rejected.kind)
        assertFalse(rejected.reason.contains(challenge))
    }

    @Test
    fun `challenge in draftSummary is refused or scrubbed`() {
        val harness = E6SessionHarness()
        val challenge = "042719"
        val record = harness.fakeSessionRecord(state = SessionState.ACTIVE, challenge = challenge)

        val result = harness.panelBuilder.build(
            session = record.session,
            node = SurfaceNode.DRAFT,
            draftSummary = "draft note $challenge",
            pairingChallenge = challenge,
        )

        assertTrue("Expected rejection when challenge injected in draftSummary, got $result", result is PanelBuildResult.Rejected)
        val rejected = result as PanelBuildResult.Rejected
        assertEquals(PanelBuildRejection.INVALID_STATE, rejected.kind)
        assertFalse(rejected.reason.contains(challenge))
    }

    @Test
    fun `challenge in COMMANDS block is refused or scrubbed`() {
        val challenge = "042719"
        val harness = E6SessionHarness()
        val taintedBuilder = NavigationPanelBuilder(
            capabilityBaseTemplate = "https://relay.example/gitana/nav/v1/s?t=$challenge",
            clock = harness.clock,
        )
        val record = harness.fakeSessionRecord(state = SessionState.AWAITING_PIN, challenge = challenge)

        val result = taintedBuilder.buildForRecord(record)

        assertTrue("Expected rejection when challenge appears in COMMANDS base template, got $result", result is PanelBuildResult.Rejected)
        val rejected = result as PanelBuildResult.Rejected
        assertEquals(PanelBuildRejection.INVALID_STATE, rejected.kind)
        assertFalse(rejected.reason.contains(challenge))
    }

    @Test
    fun `challenge in error message is refused or scrubbed`() {
        val challenge = "042719"
        val rawError = "verification failed for challenge=$challenge at step=1"

        val scrubbed = NavigationPanelBuilder.scrubChallengeFromMessage(rawError, challenge)

        assertFalse("Error message still contained pairing challenge", scrubbed.contains(challenge))
        assertTrue(scrubbed.contains("[redacted]"))
    }

    // ---------------------------------------------------------------
    // Legitimate six-digit numbers must not be false-positived
    // ---------------------------------------------------------------

    @Test
    fun `legitimate six-digit number in a non-challenge context is not scrubbed`() {
        val harness = E6SessionHarness()
        val challenge = "042719"
        val legitimateNumber = "123456"
        val record = harness.fakeSessionRecord(state = SessionState.ACTIVE, challenge = challenge)

        val result = harness.panelBuilder.build(
            session = record.session,
            node = SurfaceNode.HUB,
            lastOutcome = "ok pr=$legitimateNumber",
            pairingChallenge = challenge,
        )

        assertTrue("Legitimate 6-digit number should not trigger rejection: $result", result is PanelBuildResult.Built)
        assertTrue((result as PanelBuildResult.Built).panel.contains(legitimateNumber))
    }

    @Test
    fun `six-digit number in commit SHA fragment is not scrubbed`() {
        val harness = E6SessionHarness()
        val challenge = "042719"
        val record = harness.fakeSessionRecord(state = SessionState.ACTIVE, challenge = challenge)

        val result = harness.panelBuilder.build(
            session = record.session,
            node = SurfaceNode.HUB,
            lastOutcome = "ok commit 123abc and 042719deadbeef",
            pairingChallenge = challenge,
        )

        assertTrue("Commit SHA fragment should not be misclassified as challenge: $result", result is PanelBuildResult.Built)
        val panel = (result as PanelBuildResult.Built).panel
        assertTrue(panel.contains("123abc"))
        assertTrue(panel.contains("042719deadbeef"))
    }

    // ---------------------------------------------------------------
    // Reachability from every surface
    // ---------------------------------------------------------------

    @Test
    fun `detection runs on every surface that can carry the challenge`() {
        val harness = E6SessionHarness()
        val challenge = "042719"

        // LOCKED surface carrying challenge via lastOutcome
        val locked = harness.fakeSessionRecord(state = SessionState.AWAITING_PIN, challenge = challenge)
        val lockedResult = harness.panelBuilder.buildForRecord(locked, lastOutcome = "hint $challenge")
        assertTrue(lockedResult is PanelBuildResult.Rejected)

        // All ACTIVE nodes carrying challenge via lastOutcome or draftSummary
        val activeNodes = listOf(
            SurfaceNode.HUB,
            SurfaceNode.DRAFT,
            SurfaceNode.PREVIEW,
            SurfaceNode.APPROVAL,
            SurfaceNode.RESULT,
            SurfaceNode.WAIT,
        )
        val activeRecord = harness.fakeSessionRecord(state = SessionState.ACTIVE, challenge = challenge)
        activeNodes.forEach { node ->
            val outcomeRejected = harness.panelBuilder.build(
                session = activeRecord.session,
                node = node,
                lastOutcome = "status $challenge",
                pairingChallenge = challenge,
            )
            assertTrue("Expected rejection on $node via lastOutcome", outcomeRejected is PanelBuildResult.Rejected)

            val draftRejected = harness.panelBuilder.build(
                session = activeRecord.session,
                node = node,
                draftSummary = "draft $challenge",
                pairingChallenge = challenge,
            )
            assertTrue("Expected rejection on $node via draftSummary", draftRejected is PanelBuildResult.Rejected)
        }
    }

    @Test
    fun `no-op detection block has been replaced with a real rejection`() {
        val harness = E6SessionHarness()
        val challenge = "582910"
        val locked = harness.fakeSessionRecord(state = SessionState.AWAITING_PIN, challenge = challenge)

        val result = harness.panelBuilder.build(
            session = locked.session,
            node = SurfaceNode.LOCKED,
            lastOutcome = "challenge $challenge",
            pairingChallenge = challenge,
        )

        assertTrue("No-op block must return PanelBuildResult.Rejected, not Built", result is PanelBuildResult.Rejected)
        assertEquals(PanelBuildRejection.INVALID_STATE, (result as PanelBuildResult.Rejected).kind)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `privacy - detection rejection does not echo the challenge value`() {
        val harness = E6SessionHarness()
        val challenge = "391847"
        val locked = harness.fakeSessionRecord(state = SessionState.AWAITING_PIN, challenge = challenge)

        val rejected = harness.panelBuilder.buildForRecord(
            record = locked,
            lastOutcome = "leaked $challenge",
        ) as PanelBuildResult.Rejected

        assertFalse("Rejection reason echoed challenge", rejected.reason.contains(challenge))
        harness.logger.lines.forEach { logLine ->
            assertFalse("Log line echoed challenge: $logLine", logLine.contains(challenge))
        }
    }
}
