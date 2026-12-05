@file:OptIn(ExperimentalCoroutinesApi::class)

package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * S5: unauthorized, expired and revoked access is refused on both paths, including while a
 * request is waiting or in flight.
 */
abstract class SessionAccessLifecycleS5Contract(private val channel: PlanChannel) {

    private val fixture = S5Fixture(channel)

    @Test
    fun `the device can find the open session again until it ends`() = runTest {
        assertNull(fixture.sessions.openSession())
        val session = fixture.open()

        assertEquals(session.id, fixture.sessions.openSession()?.id)
        fixture.sessions.pause(session.id)
        assertEquals(SessionState.SUSPENDED, fixture.sessions.openSession()?.state)
        fixture.sessions.revoke(session.id)

        assertNull(fixture.sessions.openSession())
    }

    @Test
    fun `an unknown or empty credential is refused`() = runTest {
        fixture.open()
        listOf("", "not-a-credential").forEach {
            assertEquals(AgentAccess.Refused(ErrorCode.AUTH_FAILED), fixture.gate.authenticate(it, channel))
        }
    }

    @Test
    fun `a paused, revoked or expired session is refused by the gate and by a guard already held`() = runTest {
        val session = fixture.open()
        val guard = fixture.guard(session.secret)
        val request = fixture.request("req-state-001", read())
        fun assertRefused(atGate: ErrorCode) {
            assertEquals(AgentAccess.Refused(atGate), fixture.gate.authenticate(session.secret, channel))
            assertTrue(guard.check(request, "$DIRECTORY/TASK.md") is GuardDecision.Deny)
            assertTrue(guard.admit(fixture.request("req-state-002", write())) is GuardDecision.Deny)
        }

        fixture.sessions.pause(session.id)
        assertRefused(ErrorCode.SESSION_SUSPENDED)
        fixture.sessions.resume(session.id)
        assertTrue(guard.check(request, "$DIRECTORY/TASK.md") is GuardDecision.Permit)
        fixture.sessions.revoke(session.id)
        assertRefused(ErrorCode.AUTH_FAILED)
    }

    @Test
    fun `an expired session is refused`() = runTest {
        val session = fixture.open()
        val guard = fixture.guard(session.secret)
        fixture.clock.advance(PlanLimits.MAX_LIFETIME_SECONDS * 1_000)

        val response = fixture.service.submit(fixture.request("req-expired-1", read()), guard)

        assertEquals(ErrorCode.EXPIRED, response.error?.code)
        assertTrue(fixture.dispatched.isEmpty())
        assertTrue(fixture.gate.authenticate(session.secret, channel) is AgentAccess.Refused)
    }

    @Test
    fun `revocation during the approval wait sends nothing`() = runTest(UnconfinedTestDispatcher()) {
        val session = fixture.open()
        val guard = fixture.guard(session.secret)
        val decision = CompletableDeferred<ApprovalResult>()
        fixture.onApproval = { decision.await() }

        val response = async { fixture.service.submit(fixture.request("req-revoke-01", write()), guard) }
        fixture.sessions.revoke(session.id)
        decision.complete(ApprovalResult.APPROVED)

        assertEquals(RequestState.REJECTED, response.await().state)
        assertTrue(fixture.dispatched.isEmpty())
    }

    @Test
    fun `a read in flight when the session is revoked returns nothing`() = runTest(UnconfinedTestDispatcher()) {
        assertReadWithheld(ErrorCode.AUTH_FAILED) { fixture.sessions.revoke(it) }
    }

    @Test
    fun `a read in flight when the session is paused returns nothing`() = runTest(UnconfinedTestDispatcher()) {
        assertReadWithheld(ErrorCode.SESSION_SUSPENDED) { fixture.sessions.pause(it) }
    }

    @Test
    fun `a change already sent is reported, not recalled`() = runTest(UnconfinedTestDispatcher()) {
        val session = fixture.open()
        val guard = fixture.guard(session.secret)
        val sent = CompletableDeferred<ToolResult>()
        fixture.onDispatch = { sent.await() }

        val response = async { fixture.service.submit(fixture.request("req-sent-0001", write()), guard) }
        fixture.sessions.revoke(session.id)
        val written = ToolResult.FileWritten("$DIRECTORY/note.md", "d".repeat(40))
        sent.complete(written)

        assertEquals(RequestState.SUCCEEDED, response.await().state)
        assertEquals(written, response.await().result)
    }

    @Test
    fun `the change budget cannot be exceeded`() = runTest {
        val session = fixture.open(maxMutations = 1)
        val guard = fixture.guard(session.secret)

        assertEquals(RequestState.SUCCEEDED, fixture.service.submit(fixture.request("req-budget-01", write()), guard).state)
        val over = fixture.service.submit(fixture.request("req-budget-02", write()), guard)

        assertEquals(ErrorCode.POLICY_DENIED, over.error?.code)
        assertEquals(1, fixture.dispatched.size)
        assertEquals(RequestState.SUCCEEDED, fixture.service.submit(fixture.request("req-budget-03", read()), guard).state)
    }

    @Test
    fun `concurrent claims never exceed the change budget`() = runTest {
        val session = fixture.open(maxMutations = 5)
        val guard = fixture.guard(session.secret)
        val request = fixture.request("req-race-0001", write())
        val pool = Executors.newFixedThreadPool(8)
        try {
            val permitted = pool.invokeAll(List(64) { Callable { guard.admit(request) } })
                .count { it.get(10, TimeUnit.SECONDS) is GuardDecision.Permit }
            assertEquals(5, permitted)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `another session cannot learn about or reuse a request ID`() = runTest {
        val first = fixture.open()
        fixture.onApproval = { ApprovalResult.DENIED }
        val request = fixture.request("req-owner-001", write())
        assertEquals(RequestState.REJECTED, fixture.service.submit(request, fixture.guard(first.secret)).state)
        fixture.sessions.revoke(first.id)

        val second = fixture.open()
        val reply = fixture.service.submit(request, fixture.guard(second.secret))

        assertEquals(ErrorCode.FORBIDDEN, reply.error?.code)
        assertNull(reply.result)
        assertNull(fixture.service.status(request.requestId, second.id))
        assertTrue(fixture.dispatched.isEmpty())
    }

    @Test
    fun `a failing access check refuses`() = runTest {
        val session = fixture.open()
        val broken = SessionAccessGate(fixture.sessions) { error("policy store unavailable") }
        val access = broken.authenticate(session.secret, channel) as AgentAccess.Granted

        val response = fixture.service.submit(fixture.request("req-broken-01", read()), access.guard)

        assertEquals(ErrorCode.INTERNAL, response.error?.code)
        assertTrue(fixture.dispatched.isEmpty())
    }

    private suspend fun CoroutineScope.assertReadWithheld(
        expected: ErrorCode,
        end: suspend (String) -> Unit,
    ) {
        val session = fixture.open()
        val guard = fixture.guard(session.secret)
        val content = CompletableDeferred<ToolResult>()
        fixture.onDispatch = { content.await() }

        val response = async { fixture.service.submit(fixture.request("req-flight-01", read()), guard) }
        end(session.id)
        content.complete(ToolResult.FileContent("$DIRECTORY/TASK.md", BRANCH, "c".repeat(40), "secret"))

        val reply = response.await()
        assertEquals(RequestState.FAILED, reply.state)
        assertEquals(expected, reply.error?.code)
        assertEquals(ExecutionState.FAILED, reply.error?.executionState)
        assertNull(reply.result)
        assertEquals(1, fixture.dispatched.size)
    }
}

class SessionAccessLifecycleLocalS5Test : SessionAccessLifecycleS5Contract(PlanChannel.LOCAL)

class SessionAccessLifecycleRelayS5Test : SessionAccessLifecycleS5Contract(PlanChannel.RELAY)
