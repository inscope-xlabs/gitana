@file:OptIn(ExperimentalCoroutinesApi::class)

package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E8 (Item 8) — Session end / revoke / grant change invalidates immediately and clears retry cache.
 *
 * Plan reference: §13 "Deficiencies" item 9; §13 "Required tests" bullet 7.
 */
class CapabilityRegistryInvalidationTest {

    // ---------------------------------------------------------------
    // Session end
    // ---------------------------------------------------------------

    @Test
    fun `session end invalidates capabilities on that session`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-end-complete")

        val step = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        val nextLink = harness.extractNextLink(step)!!

        val completed = harness.sessions.complete(session.id)
        assertTrue(completed is SessionResult.Updated)
        assertEquals(CapabilityState.REVOKED, harness.capabilities.lookup(firstLink)?.state)
        assertEquals(CapabilityState.REVOKED, harness.capabilities.lookup(nextLink)?.state)

        val refused = harness.send(nextLink, "set", "field" to "path", "value" to "$DIRECTORY/TASK.md", seq = 2)
        assertEquals(401, refused.httpStatus)
        assertEquals(ErrorCode.AUTH_FAILED, refused.errorCode)
    }

    @Test
    fun `session end is immediate no window where capability still works`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-end-immediate")
        val spy = DispatchSpy()

        // Prime entry inside registry via bare read.
        assertEquals(200, harness.send(firstLink, null).httpStatus)
        assertEquals(CapabilityState.ISSUED, harness.capabilities.lookup(firstLink)?.state)

        harness.sessions.complete(session.id)

        // Immediately at the exact same clock millisecond, present refuses with 0 dispatch.
        val exec = harness.capabilities.presentAndExecute(
            capabilityValue = firstLink,
            sessionId = session.id,
            command = "new",
            seq = 1,
            node = "HUB",
            requestFingerprint = E8Fixture.retryFingerprint(),
        ) {
            spy.record("should_not_dispatch")
            CapabilityActionOutcome("bad", consume = true)
        }
        assertTrue(exec is CapabilityExecuteResult.Refused)
        assertEquals(CapabilityDecisionKind.LINK_UNKNOWN, (exec as CapabilityExecuteResult.Refused).decision.kind)
        assertEquals(0, spy.count.get())
    }

    @Test
    fun `session end does not affect other sessions`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val spy = DispatchSpy()
        val grant = E8Fixture.fakeGrant()

        val capA = registry.issue("ses_A", grant.planDigest, "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val capB = registry.issue("ses_B", grant.planDigest, "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        registry.revokeSession("ses_A")

        val resA = registry.present(capA, "ses_A", "new", 1, "HUB", "fpA")
        assertTrue(resA is CapabilityDecision.Refuse)

        val resB = registry.presentAndExecute(capB, "ses_B", "new", 1, "HUB", "fpB") {
            spy.record("dispatch_B")
            CapabilityActionOutcome("ok_B", consume = true, status = 200, replyBody = "ok_B".toByteArray())
        }
        assertTrue(resB is CapabilityExecuteResult.Executed)
        assertEquals(1, spy.count.get())
    }

    // ---------------------------------------------------------------
    // Session revoke
    // ---------------------------------------------------------------

    @Test
    fun `session revoke invalidates capabilities on that session`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-revoke")

        val firstAnswer = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        val secondLink = harness.extractNextLink(firstAnswer)!!

        val revoked = harness.sessions.revoke(session.id)
        assertTrue(revoked is SessionResult.Updated)

        assertEquals(CapabilityState.REVOKED, harness.capabilities.lookup(firstLink)?.state)
        assertEquals(CapabilityState.REVOKED, harness.capabilities.lookup(secondLink)?.state)
        assertNull(harness.capabilities.currentCapability(session.id))

        val answer = harness.send(secondLink, "set", "field" to "path", "value" to "$DIRECTORY/TASK.md", seq = 2)
        assertEquals(401, answer.httpStatus)
        assertEquals(ErrorCode.AUTH_FAILED, answer.errorCode)
    }

    @Test
    fun `session revoke also clears the retry cache`() = runTest(UnconfinedTestDispatcher()) {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val grant = E8Fixture.fakeGrant()
        val cap = registry.issue("ses_rev_cache", grant.planDigest, "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()

        assertTrue(registry.consume(cap, fp, 200, "cached-secret-panel".toByteArray()))
        assertTrue(registry.lookup(cap)?.cachedReply != null)
        assertTrue(registry.present(cap, "ses_rev_cache", "new", 1, "HUB", fp) is CapabilityDecision.ExactRetry)

        registry.revokeSession("ses_rev_cache")

        val entryAfter = registry.lookup(cap)!!
        assertEquals(CapabilityState.REVOKED, entryAfter.state)
        assertNull(entryAfter.cachedReply)
        assertNull(entryAfter.cachedStatus)
        assertNull(entryAfter.requestFingerprint)
        assertNull(entryAfter.consumedAtMillis)

        val retryAfter = registry.present(cap, "ses_rev_cache", "new", 1, "HUB", fp)
        assertTrue(retryAfter is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.LINK_UNKNOWN, (retryAfter as CapabilityDecision.Refuse).kind)
    }

    // ---------------------------------------------------------------
    // Grant change
    // ---------------------------------------------------------------

    @Test
    fun `grant change invalidates capabilities bound to the grant`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-grant-change")

        // Ensure capability is registered and bound to the initial grant.
        assertEquals(200, harness.send(firstLink, null).httpStatus)
        assertEquals(CapabilityState.ISSUED, harness.capabilities.lookup(firstLink)?.state)

        // Changing the plan (discard or re-draft) notifies SessionPlanService plan-change listeners.
        harness.plans.draft(
            "task-e8-grant-change",
            PlanOptions(
                readablePaths = listOf(DIRECTORY),
                operations = setOf(ToolOperation.READ_FILE),
                lifetimeSeconds = 1_800L,
                channel = PlanChannel.RELAY,
            ),
        )
        assertEquals(CapabilityState.REVOKED, harness.capabilities.lookup(firstLink)?.state)

        val refused = harness.capabilities.present(
            capabilityValue = firstLink,
            sessionId = session.id,
            command = "new",
            seq = 1,
            node = "HUB",
            requestFingerprint = E8Fixture.retryFingerprint(),
        )
        assertTrue(refused is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.LINK_UNKNOWN, (refused as CapabilityDecision.Refuse).kind)

        // Mismatched expectedGrantDigest on an issued capability is also refused cleanly.
        val capG1 = harness.capabilities.issue("ses_direct", "grant_g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val grantMismatch = harness.capabilities.present(
            capabilityValue = capG1,
            sessionId = "ses_direct",
            command = "new",
            seq = 1,
            node = "HUB",
            requestFingerprint = "fp",
            expectedGrantDigest = "grant_g2",
        )
        assertTrue(grantMismatch is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.BINDING_MISMATCH, (grantMismatch as CapabilityDecision.Refuse).kind)
    }

    @Test
    fun `grant change does not affect capabilities on other grants`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val spy = DispatchSpy()

        val capG1 = registry.issue("ses_g1", "grant_g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val capG2 = registry.issue("ses_g2", "grant_g2", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        assertEquals(1, registry.invalidateGrant("grant_g1"))

        assertTrue(registry.present(capG1, "ses_g1", "new", 1, "HUB", "fp1") is CapabilityDecision.Refuse)

        val execG2 = registry.presentAndExecute(capG2, "ses_g2", "new", 1, "HUB", "fp2") {
            spy.record("dispatch_g2")
            CapabilityActionOutcome("ok_g2", consume = true, status = 200, replyBody = "ok_g2".toByteArray())
        }
        assertTrue(execG2 is CapabilityExecuteResult.Executed)
        assertEquals(1, spy.count.get())
    }

    // ---------------------------------------------------------------
    // Cache clearing on invalidation
    // ---------------------------------------------------------------

    @Test
    fun `session end clears the retry cache`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-end-cache")

        val step = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        assertEquals(200, step.httpStatus)
        assertTrue(harness.capabilities.lookup(firstLink)?.cachedReply != null)

        harness.sessions.complete(session.id)

        val after = harness.capabilities.lookup(firstLink)!!
        assertEquals(CapabilityState.REVOKED, after.state)
        assertNull(after.cachedReply)
        assertNull(after.cachedStatus)
        assertNull(after.requestFingerprint)
        assertNull(after.consumedAtMillis)

        val retryAnswer = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        assertEquals(401, retryAnswer.httpStatus)
        assertEquals(ErrorCode.AUTH_FAILED, retryAnswer.errorCode)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `invalidation logs contain no capability value or session id`() {
        val log = CapturingLogger()
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock, logger = log.sink)

        val capRev = registry.issue("ses_secret_1", "grant_secret_1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val capGrant = registry.issue("ses_secret_2", "grant_secret_2", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        registry.revokeSession("ses_secret_1")
        registry.invalidateGrant("grant_secret_2")

        val combined = log.lines.joinToString("\n")
        assertTrue(combined.contains("capability_session_revoked"))
        assertTrue(combined.contains("capability_grant_invalidated"))
        assertFalse(combined.contains(capRev))
        assertFalse(combined.contains(capGrant))
        assertFalse(combined.contains("cap_"))
        assertFalse(combined.contains("ses_secret_1"))
        assertFalse(combined.contains("ses_secret_2"))
        assertFalse(combined.contains("grant_secret_1"))
        assertFalse(combined.contains("grant_secret_2"))
    }
}
