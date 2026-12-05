package com.inscopexlabs.gitana.gitbridge.core.session

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E6 — Every panel-construction call path checks expiry before building.
 */
class NavigationPanelExpiryEnforcementTest {

    private enum class PanelCallPath {
        BUILDER_BUILD_WITH_CLOCK,
        BUILDER_BUILD_FOR_RECORD,
        SESSION_SERVICE_BUILD_PANEL,
    }

    private fun invokeCallPath(
        path: PanelCallPath,
        harness: E6SessionHarness,
        record: SessionRecord,
    ): PanelBuildResult = when (path) {
        PanelCallPath.BUILDER_BUILD_WITH_CLOCK ->
            harness.panelBuilder.build(
                session = record.session,
                node = null,
                pairingChallenge = record.pairingChallenge,
                nowMillis = harness.clock.nowMillis(),
            )
        PanelCallPath.BUILDER_BUILD_FOR_RECORD ->
            harness.panelBuilder.buildForRecord(
                record = record,
                nowMillis = harness.clock.nowMillis(),
            )
        PanelCallPath.SESSION_SERVICE_BUILD_PANEL ->
            harness.sessions.buildNavigationPanel(
                sessionId = record.session.id,
                builder = harness.panelBuilder,
            )
    }

    // ---------------------------------------------------------------
    // Per-caller enforcement
    // ---------------------------------------------------------------

    @Test
    fun `every caller rejects an expired session before building a panel`() = runTest {
        val harness = E6SessionHarness()
        val created = harness.createAwaitingSession()
        val storedRecord = harness.repository.find(created.session.id)!!

        harness.clock.advance(storedRecord.session.expiresAtMillis - harness.clock.nowMillis() + 1L)

        PanelCallPath.entries.forEach { path ->
            val result = invokeCallPath(path, harness, storedRecord)
            assertTrue("Expected rejection for $path, got $result", result is PanelBuildResult.Rejected)
            assertEquals(PanelBuildRejection.SESSION_EXPIRED, (result as PanelBuildResult.Rejected).kind)
        }
    }

    @Test
    fun `every caller produces a valid panel for a live session`() = runTest {
        val harness = E6SessionHarness()
        val created = harness.createAwaitingSession()
        val storedRecord = harness.repository.find(created.session.id)!!

        PanelCallPath.entries.forEach { path ->
            val result = invokeCallPath(path, harness, storedRecord)
            assertTrue("Expected Built panel for $path, got $result", result is PanelBuildResult.Built)
        }
    }

    @Test
    fun `no caller delegates expiry checking to another caller`() {
        val harness = E6SessionHarness()
        val expiredByClockRecord = harness.fakeSessionRecord(
            state = SessionState.ACTIVE,
            challenge = null,
            createdAtMillis = 1_000_000L,
            expiresAtMillis = 1_500_000L,
            challengeExpiresAtMillis = 0L,
        )
        harness.clock.advance(600_000L) // now = 1_600_000L > 1_500_000L

        // Each NavigationPanelBuilder path refuses on its own even when Session.state is still ACTIVE.
        val directBuild = harness.panelBuilder.build(expiredByClockRecord.session)
        assertTrue(directBuild is PanelBuildResult.Rejected)
        assertEquals(PanelBuildRejection.SESSION_EXPIRED, (directBuild as PanelBuildResult.Rejected).kind)

        val recordBuild = harness.panelBuilder.buildForRecord(expiredByClockRecord)
        assertTrue(recordBuild is PanelBuildResult.Rejected)
        assertEquals(PanelBuildRejection.SESSION_EXPIRED, (recordBuild as PanelBuildResult.Rejected).kind)
    }

    // ---------------------------------------------------------------
    // State-driven expiry vs clock-driven expiry
    // ---------------------------------------------------------------

    @Test
    fun `callers refuse when state is expired (state-driven)`() = runTest {
        val harness = E6SessionHarness()
        val created = harness.createAwaitingSession()
        val baseRecord = harness.repository.find(created.session.id)!!
        val expiredStateRecord = baseRecord.with(
            session = baseRecord.session.copy(state = SessionState.EXPIRED),
            pairingChallenge = null,
        )
        harness.repository.update(created.session.id) { expiredStateRecord }

        PanelCallPath.entries.forEach { path ->
            val result = invokeCallPath(path, harness, expiredStateRecord)
            assertTrue("Expected state-driven rejection on $path, got $result", result is PanelBuildResult.Rejected)
            assertEquals(PanelBuildRejection.SESSION_EXPIRED, (result as PanelBuildResult.Rejected).kind)
        }
    }

    @Test
    fun `callers refuse when clock past expiry but state still awaiting (clock-driven)`() = runTest {
        val harness = E6SessionHarness()
        val created = harness.createAwaitingSession(lifetimeSeconds = 60L)
        val awaitingRecord = harness.repository.find(created.session.id)!!
        assertEquals(SessionState.AWAITING_PIN, awaitingRecord.session.state)

        // Advance past session lifetime (60s) without explicitly mutating awaitingRecord.
        harness.clock.advance(60_001L)

        PanelCallPath.entries.forEach { path ->
            val result = invokeCallPath(path, harness, awaitingRecord)
            assertTrue("Expected clock-driven rejection on $path, got $result", result is PanelBuildResult.Rejected)
            assertEquals(PanelBuildRejection.SESSION_EXPIRED, (result as PanelBuildResult.Rejected).kind)
        }
    }

    // ---------------------------------------------------------------
    // Privacy on refusal
    // ---------------------------------------------------------------

    @Test
    fun `refusal response on expiry does not leak panel contents`() = runTest {
        val harness = E6SessionHarness()
        val created = harness.createAwaitingSession()
        val record = harness.repository.find(created.session.id)!!
        harness.clock.advance(record.session.expiresAtMillis - harness.clock.nowMillis() + 1L)

        PanelCallPath.entries.forEach { path ->
            val rejected = invokeCallPath(path, harness, record) as PanelBuildResult.Rejected
            listOf("STATE", "TASK", "DRAFT", "LAST", "COMMANDS", record.session.grant.taskId, "&cmd=").forEach { marker ->
                assertFalse(
                    "Expiry refusal on $path leaked panel marker '$marker': ${rejected.reason}",
                    rejected.reason.contains(marker),
                )
            }
        }
    }
}
