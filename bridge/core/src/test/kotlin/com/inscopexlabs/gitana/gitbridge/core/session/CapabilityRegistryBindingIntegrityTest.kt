/**
 * E8 — Binding tuple integrity + capability format/entropy/uniqueness.
 */
package com.inscopexlabs.gitana.gitbridge.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityRegistryBindingIntegrityTest {

    // ---------------------------------------------------------------
    // Format
    // ---------------------------------------------------------------

    @Test
    fun `issued capability has cap_ prefix`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_fmt_1", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        assertTrue(cap.startsWith("cap_"))
    }

    @Test
    fun `issued capability has 22 base64url characters after prefix`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_fmt_2", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        val parsed = E8Fixture.capabilityBytes(cap)
        assertEquals("cap_", parsed.prefix)
        assertEquals(22, parsed.suffix.length)
        assertEquals(16, parsed.decodedBytes.size) // 128 bits
    }

    @Test
    fun `issued capability contains no non-base64url characters`() {
        val registry = E8Fixture.newRegistryUnderTest()
        repeat(50) { idx ->
            val cap = registry.issue("ses_fmt_$idx", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
            assertEquals(26, cap.length)
            assertFalse(cap.contains('='))
            assertFalse(cap.contains('+'))
            assertFalse(cap.contains('/'))
            assertTrue(cap.substring(4).all { it in E8Fixture.BASE64URL_ALPHABET })
        }
    }

    // ---------------------------------------------------------------
    // Entropy — SecureRandom and uniqueness
    // ---------------------------------------------------------------

    @Test
    fun `issued capabilities use SecureRandom not Random or Math random`() {
        val spyRandom = RecordingSecureRandomBytes()
        val registry = E8Fixture.newRegistryUnderTest(random = spyRandom)
        val cap = registry.issue("ses_rng_1", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        assertEquals(1, spyRandom.nextBytesCalls.get())
        assertEquals(listOf(16), spyRandom.requestedByteLengths.toList())
        assertEquals(16, E8Fixture.capabilityBytes(cap).decodedBytes.size)
    }

    @Test
    fun `100 issued capabilities are unique`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val values = (1..100).map {
            registry.issue("ses_uniq", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, it, E8Fixture.DEFAULT_COMMANDS)
        }
        assertEquals(100, values.toSet().size)
    }

    @Test
    fun `100 issued capabilities show no obvious sequential pattern`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val suffixSet = mutableSetOf<String>()
        val windowPrefixes = mutableSetOf<String>()
        repeat(100) { idx ->
            val cap = registry.issue("ses_ent_$idx", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
            val suffix = cap.substring(4)
            suffixSet += suffix
            windowPrefixes += suffix.take(8)
        }
        assertEquals(100, suffixSet.size)
        // 8 base64url chars = 48 bits; 100 random values must not repeat an 8-char prefix.
        assertEquals(100, windowPrefixes.size)
        val sorted = suffixSet.toList()
        for (i in 0 until sorted.size - 1) {
            assertNotEquals(sorted[i].dropLast(1), sorted[i + 1].dropLast(1))
        }
    }

    // ---------------------------------------------------------------
    // Binding — correct case
    // ---------------------------------------------------------------

    @Test
    fun `correct binding is accepted and dispatches`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val spy = DispatchSpy()
        val cap = registry.issue("ses_bind", "grant_xyz", "DRAFT", 3, setOf("set", "preview"))
        val fp = E8Fixture.retryFingerprint(rawQuery = "cmd=set&field=path&seq=3")

        val outcome = registry.presentAndExecute(cap, "ses_bind", "set", 3, "DRAFT", fp, "grant_xyz") {
            spy.record("set")
            CapabilityActionOutcome("OK".toByteArray(), consume = true, status = 200, replyBody = "OK".toByteArray())
        }
        assertTrue(outcome is CapabilityExecuteResult.Executed)
        assertEquals(1, spy.count.get())
    }

    // ---------------------------------------------------------------
    // Binding — each member refused when wrong
    // ---------------------------------------------------------------

    @Test
    fun `wrong session id is refused`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_owner", "grant_1", "HUB", 1, setOf("new"))
        val decision = registry.present(cap, "ses_intruder", "new", 1, "HUB", E8Fixture.retryFingerprint(), "grant_1")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.LINK_UNKNOWN, (decision as CapabilityDecision.Refuse).kind)
    }

    @Test
    fun `wrong grant digest is refused`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_g", "grant_1", "HUB", 1, setOf("new"))
        val decision = registry.present(cap, "ses_g", "new", 1, "HUB", E8Fixture.retryFingerprint(), expectedGrantDigest = "grant_2")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.BINDING_MISMATCH, (decision as CapabilityDecision.Refuse).kind)
    }

    @Test
    fun `wrong node is refused`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_n", "grant_1", "HUB", 1, setOf("new"))
        val decision = registry.present(cap, "ses_n", "new", 1, "PREVIEW", E8Fixture.retryFingerprint(), "grant_1")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.BINDING_MISMATCH, (decision as CapabilityDecision.Refuse).kind)
    }

    @Test
    fun `wrong expected sequence is refused`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_s", "grant_1", "HUB", 1, setOf("new"))
        val decision = registry.present(cap, "ses_s", "new", 2, "HUB", E8Fixture.retryFingerprint(), "grant_1")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.BINDING_MISMATCH, (decision as CapabilityDecision.Refuse).kind)
    }

    @Test
    fun `wrong permitted commands is refused`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_p", "grant_1", "HUB", 1, setOf("new", "status"))
        val decision = registry.present(cap, "ses_p", "commit", 1, "HUB", E8Fixture.retryFingerprint(), "grant_1")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.BINDING_MISMATCH, (decision as CapabilityDecision.Refuse).kind)
    }

    @Test
    fun `missing binding member is refused`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_m", "grant_1", "HUB", 1, setOf("new", "set"))
        val missingSeq = registry.present(cap, "ses_m", "new", null, "HUB", E8Fixture.retryFingerprint(), "grant_1")
        assertTrue(missingSeq is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.BINDING_MISMATCH, (missingSeq as CapabilityDecision.Refuse).kind)

        val missingNode = registry.present(cap, "ses_m", "new", 1, "", E8Fixture.retryFingerprint(), "grant_1")
        assertTrue(missingNode is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.BINDING_MISMATCH, (missingNode as CapabilityDecision.Refuse).kind)
    }

    // ---------------------------------------------------------------
    // Digest independence
    // ---------------------------------------------------------------

    @Test
    fun `bindingDigest cannot be substituted for full tuple check`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_d1", "grant_a", "HUB", 1, setOf("new"))
        val entry = registry.lookup(cap)!!
        // Valid bindingDigest on the stored entry cannot bypass member mismatches at presentation time.
        assertFalse(entry.bindingDigest.isBlank())
        val wrongSeq = registry.present(cap, "ses_d1", "new", 99, "HUB", E8Fixture.retryFingerprint(), "grant_a")
        assertEquals(CapabilityDecisionKind.BINDING_MISMATCH, (wrongSeq as CapabilityDecision.Refuse).kind)
    }

    @Test
    fun `altering one member without recomputing digest does not grant access`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_tamper", "grant_a", "HUB", 1, setOf("new"))
        val entry = registry.lookup(cap)!!
        val nodeField = CapabilityEntry::class.java.getDeclaredField("node")
        nodeField.isAccessible = true
        nodeField.set(entry, "TAMPERED_NODE")

        val decision = registry.present(cap, "ses_tamper", "new", 1, "TAMPERED_NODE", E8Fixture.retryFingerprint(), "grant_a")
        assertTrue(decision is CapabilityDecision.Refuse)
        assertEquals(CapabilityDecisionKind.BINDING_MISMATCH, (decision as CapabilityDecision.Refuse).kind)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `binding refusal does not echo the capability value`() {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_priv", "grant_a", "HUB", 1, setOf("new"))
        val decision = registry.present(cap, "ses_priv", "commit", 9, "PREVIEW", E8Fixture.retryFingerprint(), "grant_other")
        val refuse = decision as CapabilityDecision.Refuse
        assertFalse(refuse.reason.contains(cap))
        assertFalse(refuse.reason.contains("grant_other"))
    }
}
