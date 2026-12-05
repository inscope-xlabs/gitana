/**
 * E5 — Agent ID syntax/length and asserted_by schema conformance.
 *
 * Plan reference: §10 "Deficiencies" bullet 2 (part 1 of 3).
 * Primary source: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayPrincipalMapper.kt
 * Schema snapshot (`schemas/relay-envelope.v1.json`):
 *   - `principal_assertion.properties.agent_id`: `"pattern": "^agent_[A-Za-z0-9_-]{1,128}$"`
 *     (6-char prefix + 1..128 allowed chars => total max length 134).
 *   - `principal_assertion.properties.asserted_by`: `"const": "relay"`.
 */
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayPrincipalSchemaValidationTest {

    private fun newMapper(): RelayPrincipalMapper = PrincipalTestFixtures.newMapper()

    @Test
    fun `agent_id with valid syntax is accepted`() {
        val mapper = newMapper()
        // Schema: ^agent_[A-Za-z0-9_-]{1,128}$
        val validIds = listOf(
            "agent_a",
            "agent_0",
            "agent_A1_b-2",
            "agent_cursor_session_99",
        )
        validIds.forEach { id ->
            val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(agentId = id))
            assertTrue("Expected Mapped for '$id', got $result", result is PrincipalMappingResult.Mapped)
            val mapped = result as PrincipalMappingResult.Mapped
            assertEquals("relay-agent:$id", mapped.principal.id)
            assertEquals(TransportKind.RELAY, mapped.principal.transport)
            assertEquals(id, mapped.agentId)
        }
    }

    @Test
    fun `agent_id at exact max length is accepted`() {
        val mapper = newMapper()
        // Schema: ^agent_[A-Za-z0-9_-]{1,128}$ => max 6 + 128 = 134 characters
        val maxAgentId = "agent_" + "a".repeat(128)
        assertEquals(134, maxAgentId.length)

        val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(agentId = maxAgentId))
        assertTrue("Expected Mapped for 134-char agent_id, got $result", result is PrincipalMappingResult.Mapped)
        val mapped = result as PrincipalMappingResult.Mapped
        assertEquals("relay-agent:$maxAgentId", mapped.principal.id)
    }

    @Test
    fun `agent_id one character over max length is refused`() {
        val mapper = newMapper()
        // Schema: ^agent_[A-Za-z0-9_-]{1,128}$ => 6 + 129 = 135 characters exceeds upper bound
        val overMaxAgentId = "agent_" + "a".repeat(129)
        assertEquals(135, overMaxAgentId.length)

        val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(agentId = overMaxAgentId))
        assertTrue("Expected Rejected for 135-char agent_id, got $result", result is PrincipalMappingResult.Rejected)
        assertEquals(PrincipalMappingRejection.MALFORMED_AGENT_ID, (result as PrincipalMappingResult.Rejected).kind)
    }

    @Test
    fun `agent_id with disallowed characters is refused`() {
        val mapper = newMapper()
        // Schema: ^agent_[A-Za-z0-9_-]{1,128}$
        val badIds = listOf(
            "user_123",                // missing agent_ prefix
            "agent_",                  // zero suffix characters
            "agent_with space",        // whitespace inside id
            " agent_leading_space",    // leading whitespace
            "agent_trailing_space ",   // trailing whitespace
            "agent_evil@domain",       // '@' disallowed
            "agent_evil.dot",          // '.' disallowed
            "agent_evil/slash",        // '/' disallowed
            "agent_ctrl\nchar",        // control char
            "agent_ünicode",           // non-ASCII
        )
        badIds.forEach { bad ->
            val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(agentId = bad))
            assertTrue("Expected Rejected for '$bad', got $result", result is PrincipalMappingResult.Rejected)
            assertEquals(
                "Wrong rejection kind for '$bad'",
                PrincipalMappingRejection.MALFORMED_AGENT_ID,
                (result as PrincipalMappingResult.Rejected).kind,
            )
        }
    }

    @Test
    fun `blank agent_id is refused`() {
        val mapper = newMapper()
        listOf("", "   ", "\t\n").forEach { blank ->
            val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(agentId = blank))
            assertTrue("Expected Rejected for blank '$blank', got $result", result is PrincipalMappingResult.Rejected)
            assertEquals(
                PrincipalMappingRejection.MALFORMED_AGENT_ID,
                (result as PrincipalMappingResult.Rejected).kind,
            )
        }
    }

    @Test
    fun `asserted_by with allowed value is accepted`() {
        val mapper = newMapper()
        // Schema: "asserted_by": { "const": "relay" }
        val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedBy = "relay"))
        assertTrue(result is PrincipalMappingResult.Mapped)
    }

    @Test
    fun `asserted_by with unknown value is refused`() {
        val mapper = newMapper()
        // Schema: "asserted_by": { "const": "relay" }
        val badAsserters = listOf("agent", "Relay", "RELAY", " relay", "relay ", "user", "unknown")
        badAsserters.forEach { asserter ->
            val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedBy = asserter))
            assertTrue("Expected Rejected for asserted_by='$asserter'", result is PrincipalMappingResult.Rejected)
            assertEquals(
                PrincipalMappingRejection.UNTRUSTED_ASSERTER,
                (result as PrincipalMappingResult.Rejected).kind,
            )
        }
    }

    @Test
    fun `missing asserted_by is refused`() {
        val mapper = newMapper()
        val blankResult = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedBy = ""))
        assertTrue(blankResult is PrincipalMappingResult.Rejected)
        assertEquals(PrincipalMappingRejection.UNTRUSTED_ASSERTER, (blankResult as PrincipalMappingResult.Rejected).kind)

        // Wire-level missing asserted_by field in JSON is also rejected by RelayEnvelopeMapper
        val wireMapper = RelayEnvelopeMapper(
            clock = PrincipalTestFixtures.newClock(),
            expectedDeviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
        )
        val wireWithoutAssertedBy = PrincipalTestFixtures.requestFrameJson(
            assertionOverride = kotlinx.serialization.json.buildJsonObject {
                put("agent_id", kotlinx.serialization.json.JsonPrimitive(PrincipalTestFixtures.DEFAULT_AGENT_ID))
                put("asserted_at", kotlinx.serialization.json.JsonPrimitive("2023-11-14T22:13:20Z"))
            },
        )
        val wireResult = wireMapper.parse(wireWithoutAssertedBy)
        assertTrue(wireResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MISSING_FIELD, (wireResult as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `privacy - schema rejection exception contains no assertion payload`() {
        val mapper = newMapper()
        val sensitiveAgentId = "agent_secret_leak_check_xyz!"
        val sensitiveAsserter = "rogue_asserter_token_abc123"
        val sensitiveToken = "ghp_SchemaLeakCheck987654321"

        val results = listOf(
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(agentId = sensitiveAgentId)),
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedBy = sensitiveAsserter)),
            mapper.mapFromAssertion(
                PrincipalTestFixtures.fakeAssertion(
                    agentId = "agent_bad!token",
                    scopes = listOf(sensitiveToken),
                ),
            ),
        )
        results.forEach { result ->
            val rejected = result as PrincipalMappingResult.Rejected
            assertNoSecretLeaks(
                rejected.reason + "|" + rejected.toString(),
                listOf(sensitiveAgentId, sensitiveAsserter, sensitiveToken, "agent_bad!token"),
            )
        }
    }
}
