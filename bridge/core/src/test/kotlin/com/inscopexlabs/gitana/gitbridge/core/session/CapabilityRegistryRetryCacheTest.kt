/**
 * E8 — Retry cache: bounds, lifetime, clearing, and fingerprint canonicalization.
 */
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityRegistryRetryCacheTest {

    // ---------------------------------------------------------------
    // Cache hit — exact retry returns without re-execution
    // ---------------------------------------------------------------

    @Test
    fun `exact byte-identical retry within 90s returns cached reply`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val spy = DispatchSpy()
        val cap = registry.issue("ses_r1", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "cmd=new&op=read_file&seq=1")
        val reply = "STATE     DRAFT\nLAST      ok: new".toByteArray(Charsets.UTF_8)

        val first = registry.presentAndExecute(cap, "ses_r1", "new", 1, "HUB", fp, "g1") {
            spy.record("dispatch")
            CapabilityActionOutcome(reply, consume = true, status = 200, replyBody = reply)
        }
        assertTrue(first is CapabilityExecuteResult.Executed)

        clock.advance(10_000L)
        val retry = registry.presentAndExecute(cap, "ses_r1", "new", 1, "HUB", fp, "g1") {
            spy.record("must-not-run")
            CapabilityActionOutcome("BAD".toByteArray(), consume = true, status = 200, replyBody = "BAD".toByteArray())
        }
        assertEquals(1, spy.count.get())
        val cached = (retry as CapabilityExecuteResult.ExactRetry).decision
        assertEquals(200, cached.status)
        assertArrayEquals(reply, cached.body)
    }

    @Test
    fun `retry at 89 seconds returns cached reply`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val cap = registry.issue("ses_r2", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        val reply = "RETRY_89".toByteArray()
        assertTrue(registry.present(cap, "ses_r2", "new", 1, "HUB", fp, "g1") is CapabilityDecision.Accept)
        assertTrue(registry.consume(cap, fp, 200, reply))

        clock.advance(89_000L)
        val decision = registry.present(cap, "ses_r2", "new", 1, "HUB", fp, "g1")
        assertTrue(decision is CapabilityDecision.ExactRetry)
        assertArrayEquals(reply, (decision as CapabilityDecision.ExactRetry).body)
    }

    @Test
    fun `retry at exactly 90 seconds matches inclusive window contract`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val cap = registry.issue("ses_r3", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        val reply = "RETRY_90".toByteArray()
        registry.present(cap, "ses_r3", "new", 1, "HUB", fp, "g1")
        registry.consume(cap, fp, 200, reply)

        // Contract uses inclusive window `elapsed in 0L..DEFAULT_IDEMPOTENCY_WINDOW_MILLIS` (90,000 ms).
        clock.advance(CapabilityRegistry.DEFAULT_IDEMPOTENCY_WINDOW_MILLIS)
        val decision = registry.present(cap, "ses_r3", "new", 1, "HUB", fp, "g1")
        assertTrue(decision is CapabilityDecision.ExactRetry)
        assertArrayEquals(reply, (decision as CapabilityDecision.ExactRetry).body)
    }

    @Test
    fun `retry at 91 seconds triggers LINK_REUSE not cache return`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val cap = registry.issue("ses_r4", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        registry.present(cap, "ses_r4", "new", 1, "HUB", fp, "g1")
        registry.consume(cap, fp, 200, "OK".toByteArray())

        clock.advance(91_000L)
        val decision = registry.present(cap, "ses_r4", "new", 1, "HUB", fp, "g1")
        assertTrue(decision is CapabilityDecision.Refuse)
        val refuse = decision as CapabilityDecision.Refuse
        assertEquals(CapabilityDecisionKind.LINK_REUSE, refuse.kind)
        assertTrue(refuse.suspendSession)
    }

    // ---------------------------------------------------------------
    // Fingerprint canonicalization — identical requests match
    // ---------------------------------------------------------------

    @Test
    fun `identical requests with reordered query params produce same fingerprint`() {
        val fp1 = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "?a=1&b=2")
        val fp2 = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "?b=2&a=1")
        assertEquals(fp1, fp2)
    }

    @Test
    fun `identical requests with equivalent percent-encoding produce same fingerprint`() {
        val fp1 = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "?a=%20&p=%2fdir%2Ffile")
        val fp2 = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "?a=+&p=%2Fdir%2ffile")
        assertEquals(fp1, fp2)
    }

    @Test
    fun `identical requests with duplicate params match when identical and differ on count`() {
        val fpDup1 = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "?a=1&a=2")
        val fpDup2 = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "?a=1&a=2")
        val fpSingle = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "?a=1")
        val fpRepeat = CapabilityRegistry.canonicalFingerprint("GET", "/gitana/nav/v1/s", "?a=1&a=1")
        assertEquals(fpDup1, fpDup2)
        assertNotEquals(fpSingle, fpRepeat)
    }

    // ---------------------------------------------------------------
    // Fingerprint canonicalization — different requests must NOT match
    // ---------------------------------------------------------------

    @Test
    fun `different method produces different fingerprint`() {
        val getFp = CapabilityRegistry.canonicalFingerprint("GET", "/a", "?x=1")
        val postFp = CapabilityRegistry.canonicalFingerprint("POST", "/a", "?x=1")
        assertNotEquals(getFp, postFp)
    }

    @Test
    fun `different path produces different fingerprint`() {
        val pathA = CapabilityRegistry.canonicalFingerprint("GET", "/a", "?x=1")
        val pathB = CapabilityRegistry.canonicalFingerprint("GET", "/b", "?x=1")
        assertNotEquals(pathA, pathB)
    }

    @Test
    fun `different query values produce different fingerprint`() {
        val val1 = CapabilityRegistry.canonicalFingerprint("GET", "/a", "?a=1")
        val val2 = CapabilityRegistry.canonicalFingerprint("GET", "/a", "?a=2")
        assertNotEquals(val1, val2)
    }

    @Test
    fun `different duplicate-param order produces different fingerprint`() {
        val order12 = CapabilityRegistry.canonicalFingerprint("GET", "/a", "?a=1&a=2")
        val order21 = CapabilityRegistry.canonicalFingerprint("GET", "/a", "?a=2&a=1")
        assertNotEquals(order12, order21)
    }

    // ---------------------------------------------------------------
    // Cache bounds
    // ---------------------------------------------------------------

    @Test
    fun `cached reply size is bounded`() {
        val registry = E8Fixture.newRegistryUnderTest(maxCachedReplyBytes = 128)
        val cap = registry.issue("ses_bound", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        val hugeReply = ByteArray(256) { 'x'.code.toByte() }

        assertTrue(registry.present(cap, "ses_bound", "new", 1, "HUB", fp, "g1") is CapabilityDecision.Accept)
        assertTrue(registry.consume(cap, fp, 200, hugeReply))
        // Replies exceeding maxCachedReplyBytes are refused from cache rather than stored unbounded.
        assertNull(registry.lookup(cap)!!.cachedReply)
    }

    @Test
    fun `cache entry count is bounded`() {
        val registry = E8Fixture.newRegistryUnderTest(maxEntries = 4)
        val issued = (1..10).map { seq ->
            registry.issue("ses_cap", "g1", "HUB", seq, E8Fixture.DEFAULT_COMMANDS)
        }
        assertTrue("Expected bounded entry count <= 4, got ${registry.entryCount()}", registry.entryCount() <= 4)
        // Latest issued link must still be retained.
        assertEquals(issued.last(), registry.currentCapability("ses_cap"))
    }

    // ---------------------------------------------------------------
    // Cache clearing
    // ---------------------------------------------------------------

    @Test
    fun `cache is cleared after 90 seconds`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val cap = registry.issue("ses_clr1", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        registry.present(cap, "ses_clr1", "new", 1, "HUB", fp, "g1")
        registry.consume(cap, fp, 200, "CACHED_DATA".toByteArray())

        clock.advance(91_000L)
        val decision = registry.present(cap, "ses_clr1", "new", 1, "HUB", fp, "g1")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertNull(registry.lookup(cap)!!.cachedReply)
    }

    @Test
    fun `cache is cleared on capability revocation`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_clr2", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        registry.present(cap, "ses_clr2", "new", 1, "HUB", fp, "g1")
        registry.consume(cap, fp, 200, "CACHED_DATA".toByteArray())

        registry.revokeSession("ses_clr2")
        assertNull(registry.lookup(cap)!!.cachedReply)
        val decision = registry.present(cap, "ses_clr2", "new", 1, "HUB", fp, "g1")
        assertEquals(CapabilityDecisionKind.LINK_UNKNOWN, (decision as CapabilityDecision.Refuse).kind)
    }

    @Test
    fun `cache is cleared on session end`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock)
        val listener = CapabilityRevokeListener(registry)
        val session = E8Fixture.fakeSession(sessionId = "ses_clr3", state = SessionState.COMPLETED)
        val cap = registry.issue(session.id, session.grant.planDigest, "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        registry.present(cap, session.id, "new", 1, "HUB", fp, session.grant.planDigest)
        registry.consume(cap, fp, 200, "CACHED_DATA".toByteArray())

        listener.sessionEnded(session)
        assertNull(registry.lookup(cap)!!.cachedReply)
        val decision = registry.present(cap, session.id, "new", 1, "HUB", fp, session.grant.planDigest)
        assertTrue(decision is CapabilityDecision.Refuse)
    }

    @Test
    fun `cache is cleared on expiry`() {
        val clock = TestClock(1_000_000L)
        val registry = E8Fixture.newRegistryUnderTest(clock = clock, idempotencyWindowMillis = 900_000L)
        val cap = registry.issue("ses_clr4", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        registry.present(cap, "ses_clr4", "new", 1, "HUB", fp, "g1")
        registry.consume(cap, fp, 200, "CACHED_DATA".toByteArray())

        clock.advance(CapabilityRegistry.DEFAULT_LIFETIME_MILLIS)
        val decision = registry.present(cap, "ses_clr4", "new", 1, "HUB", fp, "g1")
        assertEquals(CapabilityDecisionKind.LINK_EXPIRED, (decision as CapabilityDecision.Refuse).kind)
        assertNull(registry.lookup(cap)!!.cachedReply)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `cached reply body is not logged and not persisted`() {
        val logger = CapturingLogger()
        val registry = E8Fixture.newRegistryUnderTest(logger = logger.sink)
        val cap = registry.issue("ses_priv_cache", "g1", "HUB", 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        val secretReply = "SENSITIVE_FILE_CONTENT_12345".toByteArray(Charsets.UTF_8)

        registry.presentAndExecute(cap, "ses_priv_cache", "new", 1, "HUB", fp, "g1") {
            CapabilityActionOutcome(secretReply, consume = true, status = 200, replyBody = secretReply)
        }
        registry.present(cap, "ses_priv_cache", "new", 1, "HUB", fp, "g1")
        registry.revokeSession("ses_priv_cache")

        assertFalse(logger.lines.any { it.contains("SENSITIVE_FILE_CONTENT_12345") || it.contains(cap) })
    }
}
