package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/**
 * Standard 2 – Stage 5 unit coverage for phone-side capability routing (E2 / E8).
 *
 * CapabilityRegistry is pure logic with an injected [TestClock]; no Robolectric
 * and no owned coroutine scope are required. These tests close the Stage 5 gap
 * for Phase E2 before G1/G2.
 */
class CapabilityRegistryTest {

    private val clock = TestClock()
    private val registry = CapabilityRegistry(clock = clock)

    private val sessionId = "sess_test_1"
    private val grantDigest = "grant_abc"
    private val node = "status"
    private val expectedNextSeq = 1
    private val permitted = setOf("status", "read", "write")

    private fun issueDefault(): String =
        registry.issue(sessionId, grantDigest, node, expectedNextSeq, permitted)

    private fun fingerprint(cmd: String, seq: Int? = null): String =
        "GET /gitana/nav/v1/s cmd=$cmd" + (seq?.let { " seq=$it" } ?: "")

    // ------------------------------------------------------------------ issue
    @Test
    fun `issue returns well-formed cap_ plus 22 base64url characters`() {
        val value = issueDefault()
        assertTrue(value.startsWith("cap_"))
        assertEquals(26, value.length)
        assertTrue(value.substring(4).all { it in BASE64URL })
        assertEquals(CapabilityState.ISSUED, registry.lookup(value)!!.state)
        assertEquals(value, registry.currentCapability(sessionId))
    }

    @Test
    fun `issue produces distinct values and rolls the current link`() {
        val first = issueDefault()
        val second = issueDefault()
        assertNotEquals(first, second)
        assertEquals(second, registry.currentCapability(sessionId))
        // Prior value remains lookupable until consumed or expired.
        assertNotNull(registry.lookup(first))
        assertEquals(CapabilityState.ISSUED, registry.lookup(first)!!.state)
    }

    @Test
    fun `issue records binding fields and ten-minute lifetime`() {
        val before = clock.nowMillis()
        val value = issueDefault()
        val entry = registry.lookup(value)!!
        assertEquals(sessionId, entry.sessionId)
        assertEquals(grantDigest, entry.grantDigest)
        assertEquals(node, entry.node)
        assertEquals(expectedNextSeq, entry.expectedNextSeq)
        assertEquals(permitted, entry.permittedCommands)
        assertEquals(before, entry.issuedAtMillis)
        assertEquals(before + CapabilityRegistry.DEFAULT_LIFETIME_MILLIS, entry.expiresAtMillis)
        assertTrue(entry.bindingDigest.isNotEmpty())
    }

    // ------------------------------------------------------------- accept path
    @Test
    fun `present accepts a fresh capability with matching binding`() {
        val value = issueDefault()
        val decision = registry.present(
            capabilityValue = value,
            sessionId = sessionId,
            command = "read",
            seq = expectedNextSeq,
            node = node,
            requestFingerprint = fingerprint("read", expectedNextSeq),
        )
        assertTrue(decision is CapabilityDecision.Accept)
        assertEquals(value, (decision as CapabilityDecision.Accept).entry.value)
    }

    @Test
    fun `status command is accepted without seq match`() {
        val value = issueDefault()
        val decision = registry.present(
            capabilityValue = value,
            sessionId = sessionId,
            command = "status",
            seq = 99,
            node = "other-node",
            requestFingerprint = fingerprint("status"),
        )
        assertTrue(decision is CapabilityDecision.Accept)
    }

    // ---------------------------------------------------------------- bare read
    @Test
    fun `bare open of current link does not consume`() {
        val value = issueDefault()
        val decision = registry.present(
            capabilityValue = value,
            sessionId = sessionId,
            command = null,
            seq = null,
            node = node,
            requestFingerprint = "GET /gitana/nav/v1/s",
        )
        assertTrue(decision is CapabilityDecision.BareRead)
        assertEquals(CapabilityState.ISSUED, registry.lookup(value)!!.state)
    }

    @Test
    fun `bare open of blank command is treated as bare read`() {
        val value = issueDefault()
        val decision = registry.present(
            capabilityValue = value,
            sessionId = sessionId,
            command = "  ",
            seq = null,
            node = node,
            requestFingerprint = "GET /gitana/nav/v1/s",
        )
        assertTrue(decision is CapabilityDecision.BareRead)
    }

    // -------------------------------------------------------------- exact retry
    @Test
    fun `exact byte-identical retry inside the window returns cached reply`() {
        val value = issueDefault()
        val fp = fingerprint("read", expectedNextSeq)
        val accept = registry.present(value, sessionId, "read", expectedNextSeq, node, fp)
        assertTrue(accept is CapabilityDecision.Accept)

        val body = "OK_BODY".toByteArray()
        registry.consume(value, fp, 200, body)

        val retry = registry.present(value, sessionId, "read", expectedNextSeq, node, fp)
        assertTrue(retry is CapabilityDecision.ExactRetry)
        val exact = retry as CapabilityDecision.ExactRetry
        assertEquals(200, exact.status)
        assertArrayEquals(body, exact.body)
    }

    @Test
    fun `exact retry outside the window suspends the session`() {
        val value = issueDefault()
        val fp = fingerprint("read", expectedNextSeq)
        registry.present(value, sessionId, "read", expectedNextSeq, node, fp)
        registry.consume(value, fp, 200, "OK".toByteArray())

        clock.advance(CapabilityRegistry.DEFAULT_IDEMPOTENCY_WINDOW_MILLIS + 1)

        val decision = registry.present(value, sessionId, "read", expectedNextSeq, node, fp)
        assertTrue(decision is CapabilityDecision.Refuse)
        val refuse = decision as CapabilityDecision.Refuse
        assertEquals(CapabilityDecisionKind.LINK_REUSE, refuse.kind)
        assertTrue(refuse.suspendSession)
    }

    @Test
    fun `non-identical request on consumed capability suspends the session`() {
        val value = issueDefault()
        val fp1 = fingerprint("read", expectedNextSeq)
        registry.present(value, sessionId, "read", expectedNextSeq, node, fp1)
        registry.consume(value, fp1, 200, "OK".toByteArray())

        val fp2 = fingerprint("write", expectedNextSeq)
        val decision = registry.present(value, sessionId, "write", expectedNextSeq, node, fp2)
        assertTrue(decision is CapabilityDecision.Refuse)
        val refuse = decision as CapabilityDecision.Refuse
        assertEquals(CapabilityDecisionKind.LINK_REUSE, refuse.kind)
        assertTrue(refuse.suspendSession)
    }

    // ----------------------------------------------------------- refuse paths
    @Test
    fun `malformed capability fails validation`() {
        val cases = listOf(
            "",
            "cap_",
            "cap_short",
            "cap_!!!!!!!!!!!!!!!!!!!!!!",
            "CAP_AbCdEfGhIjKlMnOpQrStUv",
            "token_AbCdEfGhIjKlMnOpQrStUv",
        )
        for (bad in cases) {
            val decision = registry.present(bad, sessionId, "status", null, node, "fp")
            assertTrue("expected VALIDATION_FAILED for '$bad'", decision is CapabilityDecision.Refuse)
            assertEquals(
                CapabilityDecisionKind.VALIDATION_FAILED,
                (decision as CapabilityDecision.Refuse).kind,
            )
        }
    }

    @Test
    fun `unknown capability is refused without suspend`() {
        val value = "cap_AbCdEfGhIjKlMnOpQrStUv"
        val decision = registry.present(value, sessionId, "status", null, node, "fp")
        assertTrue(decision is CapabilityDecision.Refuse)
        val refuse = decision as CapabilityDecision.Refuse
        assertEquals(CapabilityDecisionKind.LINK_UNKNOWN, refuse.kind)
        assertFalse(refuse.suspendSession)
    }

    @Test
    fun `capability for a different session is unknown`() {
        val value = issueDefault()
        val decision = registry.present(value, "sess_other", "status", null, node, "fp")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(
            CapabilityDecisionKind.LINK_UNKNOWN,
            (decision as CapabilityDecision.Refuse).kind,
        )
    }

    @Test
    fun `expired capability is refused`() {
        val value = issueDefault()
        clock.advance(CapabilityRegistry.DEFAULT_LIFETIME_MILLIS + 1)
        val decision = registry.present(
            value, sessionId, "status", null, node, fingerprint("status"),
        )
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(
            CapabilityDecisionKind.LINK_EXPIRED,
            (decision as CapabilityDecision.Refuse).kind,
        )
        assertEquals(CapabilityState.EXPIRED, registry.lookup(value)!!.state)
    }

    @Test
    fun `command not in permitted set is binding mismatch`() {
        val value = issueDefault()
        val decision = registry.present(
            value, sessionId, "delete", expectedNextSeq, node, fingerprint("delete"),
        )
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(
            CapabilityDecisionKind.BINDING_MISMATCH,
            (decision as CapabilityDecision.Refuse).kind,
        )
    }

    @Test
    fun `wrong seq for non-status command is binding mismatch`() {
        val value = issueDefault()
        val decision = registry.present(
            value, sessionId, "read", expectedNextSeq + 5, node, fingerprint("read"),
        )
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(
            CapabilityDecisionKind.BINDING_MISMATCH,
            (decision as CapabilityDecision.Refuse).kind,
        )
    }

    @Test
    fun `wrong node for non-status command is binding mismatch`() {
        val value = issueDefault()
        val decision = registry.present(
            value, sessionId, "read", expectedNextSeq, "other-node", fingerprint("read"),
        )
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(
            CapabilityDecisionKind.BINDING_MISMATCH,
            (decision as CapabilityDecision.Refuse).kind,
        )
    }

    // ---------------------------------------------------------------- revoke
    @Test
    fun `revokeSession marks capabilities revoked and clears current`() {
        val value = issueDefault()
        registry.revokeSession(sessionId)
        assertNull(registry.currentCapability(sessionId))
        assertEquals(CapabilityState.REVOKED, registry.lookup(value)!!.state)

        val decision = registry.present(
            value, sessionId, "status", null, node, fingerprint("status"),
        )
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(
            CapabilityDecisionKind.LINK_UNKNOWN,
            (decision as CapabilityDecision.Refuse).kind,
        )
    }

    @Test
    fun `revokeSession does not affect other sessions`() {
        val other = "sess_other"
        val valueOther = registry.issue(other, grantDigest, node, expectedNextSeq, permitted)
        issueDefault()
        registry.revokeSession(sessionId)
        assertEquals(CapabilityState.ISSUED, registry.lookup(valueOther)!!.state)
        assertEquals(valueOther, registry.currentCapability(other))
    }

    // ---------------------------------------------------------------- consume
    @Test
    fun `consume is a no-op for unknown or already-consumed values`() {
        registry.consume("cap_AbCdEfGhIjKlMnOpQrStUv", "fp", 200, byteArrayOf())
        val value = issueDefault()
        registry.consume(value, "fp", 200, "A".toByteArray())
        // Second consume must not overwrite the first reply.
        registry.consume(value, "fp2", 500, "B".toByteArray())
        val entry = registry.lookup(value)!!
        assertEquals(CapabilityState.CONSUMED, entry.state)
        assertEquals(200, entry.cachedStatus)
        assertArrayEquals("A".toByteArray(), entry.cachedReply)
    }

    // ---------------------------------------------------------------- format
    @Test
    fun `deterministic random produces 22-char suffix`() {
        // SecureRandom is injected; use a fixed seed for a reproducible check that
        // 16 random bytes always encode to 22 unpadded base64url characters.
        val fixed = SecureRandom(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        val reg = CapabilityRegistry(clock = clock, random = fixed)
        val value = reg.issue(sessionId, grantDigest, node, expectedNextSeq, permitted)
        assertEquals(26, value.length)
        assertTrue(value.startsWith("cap_"))
    }

    private companion object {
        const val BASE64URL =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    }
}
