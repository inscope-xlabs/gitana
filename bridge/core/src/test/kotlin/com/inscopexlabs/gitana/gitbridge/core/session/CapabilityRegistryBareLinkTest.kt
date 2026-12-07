@file:OptIn(ExperimentalCoroutinesApi::class)

package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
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
 * E8 (Item 7) — Bare current link does not consume; stale bare-link behaviour.
 *
 * Plan reference: §13 "Deficiencies" item 8; §13 "Required tests" bullet 6.
 */
class CapabilityRegistryBareLinkTest {

    // ---------------------------------------------------------------
    // Bare current link does not consume
    // ---------------------------------------------------------------

    @Test
    fun `bare current link returns current panel without dispatch`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-bare-panel")

        val bare = harness.send(firstLink, null)
        assertEquals(200, bare.httpStatus)
        assertEquals(null, bare.errorCode)
        assertTrue(bare.body.startsWith("STATE     HUB"))
        assertEquals(CapabilityState.ISSUED, harness.capabilities.lookup(firstLink)?.state)
        assertEquals(0, harness.commands.commandsAccepted(session.id))
        assertTrue(harness.s5.dispatched.isEmpty())
    }

    @Test
    fun `bare current link does not mark capability consumed`() = runTest(UnconfinedTestDispatcher()) {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val spy = DispatchSpy()
        val grant = E8Fixture.fakeGrant()
        val cap = registry.issue("ses_1", grant.planDigest, "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        val bare = registry.present(cap, "ses_1", command = null, seq = null, node = "HUB", requestFingerprint = "fp_bare")
        assertTrue(bare is CapabilityDecision.BareRead)
        assertEquals(CapabilityState.ISSUED, registry.lookup(cap)?.state)
        assertEquals(0, spy.count.get())

        val execute = registry.presentAndExecute(
            capabilityValue = cap,
            sessionId = "ses_1",
            command = "new",
            seq = 1,
            node = "HUB",
            requestFingerprint = "fp_new",
        ) {
            spy.record("dispatch")
            CapabilityActionOutcome("ok", consume = true, status = 200, replyBody = "ok".toByteArray())
        }
        assertTrue(execute is CapabilityExecuteResult.Executed)
        assertEquals(1, spy.count.get())
        assertEquals(CapabilityState.CONSUMED, registry.lookup(cap)?.state)
    }

    @Test
    fun `repeated bare current-link opens remain non-consuming`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-bare-repeat")

        repeat(5) {
            val bare = harness.send(firstLink, null)
            assertEquals(200, bare.httpStatus)
            assertTrue(bare.body.startsWith("STATE     HUB"))
            assertEquals(CapabilityState.ISSUED, harness.capabilities.lookup(firstLink)?.state)
        }

        val accepted = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        assertEquals(200, accepted.httpStatus)
        assertEquals(1, harness.commands.commandsAccepted(session.id))
        assertEquals(CapabilityState.CONSUMED, harness.capabilities.lookup(firstLink)?.state)
    }

    // ---------------------------------------------------------------
    // Stale bare link
    // ---------------------------------------------------------------

    @Test
    fun `bare link after expiry returns contract-defined outcome`() = runTest(UnconfinedTestDispatcher()) {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val grant = E8Fixture.fakeGrant()
        val cap = registry.issue("ses_1", grant.planDigest, "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        clock.advance(CapabilityRegistry.DEFAULT_LIFETIME_MILLIS)
        val decision = registry.present(cap, "ses_1", command = null, seq = null, node = "HUB", requestFingerprint = "fp_bare_exp")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.LINK_EXPIRED, (decision as CapabilityDecision.Refuse).kind)

        // End-to-end adapter check: lapsed capability returns HTTP 410 LINK_EXPIRED or EXPIRED.
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (_, firstLink) = harness.openActiveSession("task-e8-bare-exp-adapter")
        harness.clock.advance(CapabilityRegistry.DEFAULT_LIFETIME_MILLIS)
        val answer = harness.send(firstLink, null)
        assertEquals(410, answer.httpStatus)
        assertEquals(ErrorCode.LINK_EXPIRED, answer.errorCode)
    }

    @Test
    fun `bare link after revocation returns contract-defined outcome`() = runTest(UnconfinedTestDispatcher()) {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val grant = E8Fixture.fakeGrant()
        val cap = registry.issue("ses_1", grant.planDigest, "HUB", 1, E8Fixture.DEFAULT_COMMANDS)

        registry.revokeSession("ses_1")
        val decision = registry.present(cap, "ses_1", command = null, seq = null, node = "HUB", requestFingerprint = "fp_bare_rev")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.LINK_UNKNOWN, (decision as CapabilityDecision.Refuse).kind)

        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (session, firstLink) = harness.openActiveSession("task-e8-bare-rev-adapter")
        assertEquals(200, harness.send(firstLink, null).httpStatus)
        harness.sessions.revoke(session.id)
        val answer = harness.send(firstLink, null)
        assertEquals(401, answer.httpStatus)
        assertEquals(ErrorCode.AUTH_FAILED, answer.errorCode)
    }

    @Test
    fun `bare link after consuming present returns contract-defined outcome`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (_, firstLink) = harness.openActiveSession("task-e8-bare-consumed")

        val firstAnswer = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        assertEquals(200, firstAnswer.httpStatus)

        val bareAfterConsume = harness.send(firstLink, null)
        assertEquals(409, bareAfterConsume.httpStatus)
        assertEquals(ErrorCode.LINK_CONSUMED, bareAfterConsume.errorCode)

        // Direct registry bare-link check on consumed entry even if not yet rolled.
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val cap = registry.issue("ses_bare", "grant_1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        assertTrue(registry.consume(cap, "fp_cmd", 200, "reply".toByteArray()))
        val directBare = registry.present(cap, "ses_bare", command = null, seq = null, node = "HUB", requestFingerprint = "fp_bare")
        assertTrue(directBare is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.LINK_CONSUMED, (directBare as CapabilityDecision.Refuse).kind)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `bare-link refusal does not leak panel contents or capability value`() = runTest(UnconfinedTestDispatcher()) {
        val harness = E8LifecycleHarness(CoroutineScope(coroutineContext + Job()))
        val (_, firstLink) = harness.openActiveSession("task-e8-bare-priv")

        val firstAnswer = harness.send(firstLink, "new", "op" to "read_file", seq = 1)
        val nextLink = harness.extractNextLink(firstAnswer)!!
        val refusal = harness.send(firstLink, null)

        assertEquals(409, refusal.httpStatus)
        assertFalse(refusal.body.contains("COMMANDS"))
        assertFalse(refusal.body.contains("SCOPE"))
        assertFalse(refusal.body.contains("cap_"))
        assertFalse(refusal.body.contains(firstLink))
        assertFalse(refusal.body.contains(nextLink))
    }
}
