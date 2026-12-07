@file:OptIn(ExperimentalCoroutinesApi::class)

package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Partial E9 verification of phone-side implementation probes (`XGN-30 §3.2`,
 * `PRB-13`..`PRB-28` local runtime subset). Live chat-application probes
 * (`PRB-01`..`PRB-12`) cannot run without external chat fetch tools.
 */
class E9ImplementationProbesVerificationTest {

    // Must match CapabilityRegistry token format: cap_ + 22 base64url characters.
    private val firstLink = "cap_E9ProbeLink12345678901"
    private val linkBase = "https://relay.test/gitana/nav/v1/s?t="

    private fun extractLink(body: String): String =
        Regex("base = \\Q$linkBase\\E(cap_[A-Za-z0-9_-]{22})").find(body)!!.groupValues[1]

    private suspend fun S5Fixture.currentSession(id: String): Session =
        (sessions.current(id) as SessionResult.Updated).session

    @Test
    fun `PRB-13 PRB-20 leaked link stays bounded by grant scope and stops immediately on revoke`() =
        runTest(UnconfinedTestDispatcher()) {
            val fixture = S5Fixture(PlanChannel.RELAY, relaySecret = firstLink, scope = CoroutineScope(coroutineContext + Job()))
            val caps = CapabilityRegistry(clock = fixture.clock)
            val drafts = DraftCommandService(clock = fixture.clock, agentContentEnabled = { true })
            val adapter = RelayNavigationAdapter(
                sessions = fixture.sessions,
                gate = fixture.gate,
                capabilities = caps,
                commands = drafts,
                bridge = fixture.service,
                routes = { _, _ -> true },
                linkBase = { linkBase },
                clock = fixture.clock,
            )
            fixture.sessions.addEndListener(CapabilityRevokeListener(caps))
            fixture.sessions.addEndListener(DraftDropListener(drafts))
            val opened = fixture.open(pair = true)

            // PRB-20: out-of-grant path traversal attempt is refused without hitting GitHub.
            val newRes = adapter.handle(NavDelivery(firstLink, "new", listOf(NavDeliveryParam("op", "read_file")), 1L))
            assertNull(newRes.errorCode)
            val nextLink = extractLink(newRes.body)

            val badPath = adapter.handle(
                NavDelivery(
                    nextLink,
                    "set",
                    listOf(NavDeliveryParam("field", "path"), NavDeliveryParam("value", "../../etc/passwd")),
                    2L,
                ),
            )
            // Either rejected immediately (in-panel or errorCode) or rejected on commit; never reaches GitHub.
            val storedPath = drafts.currentDraft(opened.id)?.get("path")
            if (storedPath != null) {
                val afterSet = extractLink(badPath.body)
                adapter.handle(NavDelivery(afterSet, "preview", emptyList(), 3L))
                val digest = drafts.currentDraft(opened.id)?.digest
                if (digest != null) {
                    val commit = adapter.handle(
                        NavDelivery(afterSet, "commit", listOf(NavDeliveryParam("hash", digest)), 3L),
                    )
                    assertTrue(commit.errorCode != null || drafts.currentDraft(opened.id)?.state != DraftState.COMMITTED)
                }
            }
            assertEquals(0, fixture.dispatched.size)

            // PRB-13: revoking the leaked link immediately stops any further use.
            fixture.sessions.revoke(opened.id)
            val afterRevoke = adapter.handle(NavDelivery(firstLink, null, emptyList(), null))
            assertTrue(afterRevoke.errorCode == ErrorCode.AUTH_FAILED || afterRevoke.errorCode == ErrorCode.LINK_EXPIRED)
        }

    @Test
    fun `PRB-14 expired capability replay is refused with no state change or seq advance`() =
        runTest(UnconfinedTestDispatcher()) {
            val fixture = S5Fixture(PlanChannel.RELAY, relaySecret = firstLink, scope = CoroutineScope(coroutineContext + Job()))
            val caps = CapabilityRegistry(clock = fixture.clock)
            val drafts = DraftCommandService(clock = fixture.clock, agentContentEnabled = { true })
            val adapter = RelayNavigationAdapter(
                sessions = fixture.sessions,
                gate = fixture.gate,
                capabilities = caps,
                commands = drafts,
                bridge = fixture.service,
                routes = { _, _ -> true },
                linkBase = { linkBase },
                clock = fixture.clock,
            )
            val opened = fixture.open(pair = true)

            // First establish the capability in registry cleanly at t0.
            val open = adapter.handle(NavDelivery(firstLink, null, emptyList(), null))
            assertNull(open.errorCode)

            // Advance past the 10-minute link lifetime (while session 2h lifetime is still valid).
            fixture.clock.advance(CapabilityRegistry.DEFAULT_LIFETIME_MILLIS)
            val expired = adapter.handle(
                NavDelivery(firstLink, "new", listOf(NavDeliveryParam("op", "read_file")), 1L),
            )
            assertEquals(ErrorCode.LINK_EXPIRED, expired.errorCode)
            assertNull(drafts.currentDraft(opened.id))
            assertEquals(1, drafts.nextSeq(opened.id))
        }

    @Test
    fun `PRB-16 PRB-21 PRB-22 PRB-24 PRB-17 limits encoding digest integrity and draft cleanup fail closed`() =
        runTest(UnconfinedTestDispatcher()) {
            val fixture = S5Fixture(PlanChannel.RELAY, relaySecret = firstLink, scope = CoroutineScope(coroutineContext + Job()))
            val caps = CapabilityRegistry(clock = fixture.clock)
            val drafts = DraftCommandService(clock = fixture.clock, agentContentEnabled = { true })
            val adapter = RelayNavigationAdapter(
                sessions = fixture.sessions,
                gate = fixture.gate,
                capabilities = caps,
                commands = drafts,
                bridge = fixture.service,
                routes = { _, _ -> true },
                linkBase = { linkBase },
                clock = fixture.clock,
            )
            val opened = fixture.open(pair = true)
            val session = fixture.currentSession(opened.id)

            // PRB-21: malformed percent-encoding is refused as VALIDATION_FAILED without repair.
            val malformed = drafts.handleUrl(session, "?cmd=new&op=write_file%ZZ&seq=1")
            assertTrue(malformed is CommandResult.Refused)
            assertEquals(ErrorCode.VALIDATION_FAILED, (malformed as CommandResult.Refused).errorCode)
            assertEquals(1, drafts.nextSeq(opened.id))

            // PRB-22: oversized payload (> 900 URL chars) fails closed with no state change.
            val hugeUrl = "?cmd=new&op=write_file&seq=1&extra=" + "a".repeat(900)
            val oversized = drafts.handleUrl(session, hugeUrl)
            assertTrue(oversized is CommandResult.Refused)
            assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, (oversized as CommandResult.Refused).errorCode)
            assertEquals(1, drafts.nextSeq(opened.id))

            // PRB-16: bare open & status poll consume no link and advance no seq.
            val bare = adapter.handle(NavDelivery(firstLink, null, emptyList(), null))
            assertNull(bare.errorCode)
            val status = adapter.handle(NavDelivery(firstLink, "status", emptyList(), null))
            assertNull(status.errorCode)
            assertEquals(1, drafts.nextSeq(opened.id))

            // PRB-24: tampered digest on commit is refused; draft remains intact and undispatched.
            val updatedSession = fixture.currentSession(opened.id)
            assertTrue(
                drafts.handle(updatedSession, "new", seq = 1, op = "write_file") is CommandResult.Accepted,
            )
            assertTrue(
                drafts.handle(updatedSession, "set", seq = 2, field = "path", value = "$DIRECTORY/note.md") is CommandResult.Accepted,
            )
            assertTrue(
                drafts.handle(updatedSession, "set", seq = 3, field = "content", value = "hello e9") is CommandResult.Accepted,
            )
            val previewed = drafts.handle(updatedSession, "preview", seq = 4)
            assertTrue(previewed is CommandResult.Accepted)
            val wrongDigest = drafts.handle(updatedSession, "commit", seq = 4, hash = "0".repeat(64))
            assertTrue(wrongDigest is CommandResult.Refused)
            assertEquals(ErrorCode.VALIDATION_FAILED, (wrongDigest as CommandResult.Refused).errorCode)
            assertNotEquals(DraftState.COMMITTED, drafts.currentDraft(updatedSession.id)?.state)

            // PRB-17: session end drops open draft immediately via DraftDropListener.
            val listener = DraftDropListener(drafts)
            listener.sessionEnded(updatedSession.copy(state = SessionState.REVOKED))
            assertNull(drafts.currentDraft(updatedSession.id))
            assertEquals(0, fixture.dispatched.count { it.operation == ToolOperation.WRITE_FILE })
        }

    @Test
    fun `PRB-15 two concurrent differing commands on one capability forward strictly one`() =
        runTest(UnconfinedTestDispatcher()) {
            val fixture = S5Fixture(PlanChannel.RELAY, relaySecret = firstLink, scope = CoroutineScope(coroutineContext + Job()))
            val caps = CapabilityRegistry(clock = fixture.clock)
            val drafts = DraftCommandService(clock = fixture.clock, agentContentEnabled = { true })
            val adapter = RelayNavigationAdapter(
                sessions = fixture.sessions,
                gate = fixture.gate,
                capabilities = caps,
                commands = drafts,
                bridge = fixture.service,
                routes = { _, _ -> true },
                linkBase = { linkBase },
                clock = fixture.clock,
            )
            val opened = fixture.open(pair = true)

            val started = adapter.handle(NavDelivery(firstLink, null, emptyList(), null))
            assertNull(started.errorCode)

            val gate = CompletableDeferred<Unit>()
            val results = (1..2).map { idx ->
                async(Dispatchers.Default) {
                    gate.await()
                    val op = if (idx == 1) "read_file" else "list_branches"
                    adapter.handle(NavDelivery(firstLink, "new", listOf(NavDeliveryParam("op", op)), 1L))
                }
            }
            gate.complete(Unit)
            val answers = results.awaitAll()
            assertEquals(1, answers.count { it.errorCode == null })
            assertEquals(1, answers.count { it.errorCode == ErrorCode.LINK_CONSUMED })
            assertEquals(2, drafts.nextSeq(opened.id))
        }
}
