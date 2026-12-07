@file:OptIn(ExperimentalCoroutinesApi::class)

package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E8 (Item 6) — LINK_REUSE must actually suspend the session and alert the operator.
 *
 * Plan reference: §13 "Deficiencies" item 7; §13 "Required tests" bullet 5.
 */
class CapabilityRegistryReuseSuspensionTest {

    // ---------------------------------------------------------------
    // Trigger LINK_REUSE
    // ---------------------------------------------------------------

    @Test
    fun `second present with different fingerprint triggers LINK_REUSE`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (_, firstLink) = harness.openActiveSession("task-e8-reuse-fp")

        val first = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        assertEquals(200, first.httpStatus)
        assertEquals(CapabilityState.CONSUMED, harness.capabilities.lookup(firstLink)?.state)

        val reuse = harness.send(firstLink, "cancel", seq = 1)
        assertEquals(409, reuse.httpStatus)
        assertEquals(ErrorCode.LINK_CONSUMED, reuse.errorCode)
        assertEquals(1, harness.alerts.count)
    }

    @Test
    fun `retry outside 90-second window triggers LINK_REUSE`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-reuse-win")

        val first = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        assertEquals(200, first.httpStatus)

        harness.clock.advance(CapabilityRegistry.DEFAULT_IDEMPOTENCY_WINDOW_MILLIS + 1_000L)

        val directDecision = harness.capabilities.present(
            capabilityValue = firstLink,
            sessionId = session.id,
            command = "new",
            seq = 1,
            node = E8Fixture.DEFAULT_NODE,
            requestFingerprint = E8Fixture.retryFingerprint(),
        )
        assertTrue(directDecision is CapabilityDecision.Refuse)
        val refuse = directDecision as CapabilityDecision.Refuse
        assertEquals(CapabilityDecisionKind.LINK_REUSE, refuse.kind)
        assertTrue(refuse.suspendSession)

        // Freshly issued second link verified via adapter outside 90s triggers suspension & alert.
        val secondLink = harness.capabilities.issue(
            sessionId = session.id,
            grantDigest = session.grant.planDigest,
            node = "DRAFT",
            expectedNextSeq = 2,
            permittedCommands = E8Fixture.DEFAULT_COMMANDS,
        )
        val setAnswer = harness.send(secondLink, "set", "field" to "path", "value" to "$DIRECTORY/TASK.md", seq = 2)
        assertEquals(200, setAnswer.httpStatus)

        harness.clock.advance(CapabilityRegistry.DEFAULT_IDEMPOTENCY_WINDOW_MILLIS + 1_000L)

        val lateRetry = harness.send(secondLink, "set", "field" to "path", "value" to "$DIRECTORY/TASK.md", seq = 2)
        assertEquals(409, lateRetry.httpStatus)
        assertEquals(ErrorCode.LINK_CONSUMED, lateRetry.errorCode)
        assertEquals(SessionState.SUSPENDED, harness.sessions.snapshot(session.id)?.session?.state)
        assertEquals(1, harness.alerts.count)
    }

    // ---------------------------------------------------------------
    // Session suspension is invoked
    // ---------------------------------------------------------------

    @Test
    fun `LINK_REUSE invokes session suspend`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-suspend")

        harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        harness.send(firstLink, "cancel", seq = 1)

        val updated = harness.sessions.snapshot(session.id)?.session
        assertEquals(SessionState.SUSPENDED, updated?.state)
    }

    @Test
    fun `LINK_REUSE does not merely return a flag with no caller action`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-action")

        val step1 = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        assertEquals(200, step1.httpStatus)
        assertEquals(SessionState.ACTIVE, harness.sessions.snapshot(session.id)?.session?.state)
        assertEquals(0, harness.alerts.count)

        val reuse = harness.send(firstLink, "cancel", seq = 1)
        assertEquals(ErrorCode.LINK_CONSUMED, reuse.errorCode)

        // Caller (RelayNavigationAdapter) MUST have acted: paused session, dropped uncommitted draft, emitted alert.
        assertEquals(SessionState.SUSPENDED, harness.sessions.snapshot(session.id)?.session?.state)
        assertEquals(null, harness.commands.currentDraft(session.id))
        assertEquals(1, harness.alerts.count)
    }

    @Test
    fun `LINK_REUSE on one session does not suspend unrelated sessions`() = runTest(UnconfinedTestDispatcher()) {
        val harnessA = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()), initialRelaySecret = "cap_SessionARelayToken0001")
        val harnessB = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()), initialRelaySecret = "cap_SessionBRelayToken0001")

        val (sessionA, linkA) = harnessA.openActiveSession("task-e8-iso-a")
        val (sessionB, linkB) = harnessB.openActiveSession("task-e8-iso-b")

        assertEquals(200, harnessA.send(linkA, "new", "op" to "read_file", seq = 1).httpStatus)
        harnessA.send(linkA, "cancel", seq = 1)

        assertEquals(SessionState.SUSPENDED, harnessA.sessions.snapshot(sessionA.id)?.session?.state)
        assertEquals(1, harnessA.alerts.count)

        assertEquals(SessionState.ACTIVE, harnessB.sessions.snapshot(sessionB.id)?.session?.state)
        assertEquals(0, harnessB.alerts.count)
        val okB = harnessB.send(linkB, "new", "op" to "read_file", seq = 1)
        assertEquals(200, okB.httpStatus)
    }

    // ---------------------------------------------------------------
    // Operator alert is invoked
    // ---------------------------------------------------------------

    @Test
    fun `LINK_REUSE emits operator alert`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-alert")

        harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        harness.send(firstLink, "cancel", seq = 1)

        assertEquals(1, harness.alerts.count)
        val alert = harness.alerts.alerts.single()
        assertEquals(session.id, alert.sessionId)
        assertTrue(alert.message.isNotBlank())
    }

    @Test
    fun `operator alert contains no capability value or reply bytes`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (_, firstLink) = harness.openActiveSession("task-e8-alert-redacted")

        val firstAnswer = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        val nextLink = harness.extractNextLink(firstAnswer)!!
        harness.send(firstLink, "cancel", seq = 1)

        val alert = harness.alerts.alerts.single()
        assertFalse(alert.message.contains("cap_"))
        assertFalse(alert.message.contains(firstLink))
        assertFalse(alert.message.contains(nextLink))
        assertFalse(alert.message.contains("STATE     "))
        assertFalse(alert.message.contains("SCOPE     "))
    }

    // ---------------------------------------------------------------
    // Post-suspension state
    // ---------------------------------------------------------------

    @Test
    fun `after LINK_REUSE suspension further presents refuse without dispatching`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-post-suspend")

        val firstAnswer = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        val nextLink = harness.extractNextLink(firstAnswer)!!
        harness.send(firstLink, "cancel", seq = 1)

        assertEquals(SessionState.SUSPENDED, harness.sessions.snapshot(session.id)?.session?.state)
        val seqBefore = harness.commands.nextSeq(session.id)

        // Subsequent presents on the rolled link refuse at session level without advancing commands or dispatching.
        val afterStatus = harness.send(nextLink, "status")
        assertEquals(403, afterStatus.httpStatus)
        assertEquals(ErrorCode.SESSION_SUSPENDED, afterStatus.errorCode)

        val afterCmd = harness.send(nextLink, "new", "op" to "read_file", seq = 1)
        assertEquals(403, afterCmd.httpStatus)
        assertEquals(ErrorCode.SESSION_SUSPENDED, afterCmd.errorCode)

        assertEquals(seqBefore, harness.commands.nextSeq(session.id))
        assertTrue(harness.s5.dispatched.isEmpty())
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `suspension logs contain no capability session id or reply bytes`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-suspend-log")

        val firstAnswer = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        val nextLink = harness.extractNextLink(firstAnswer)!!
        harness.logger.lines.clear()

        harness.send(firstLink, "cancel", seq = 1)

        val logs = harness.logger.lines.joinToString("\n")
        assertTrue(logs.contains("link_reuse_session_suspended"))
        assertFalse(logs.contains(firstLink))
        assertFalse(logs.contains(nextLink))
        assertFalse(logs.contains("cap_"))
        assertFalse(logs.contains(session.id))
        assertFalse(logs.contains("STATE     "))
    }
}
