/**
 * E5 — Scopes shape validation against exact schema.
 *
 * Plan reference: §10 "Deficiencies" bullet 2 (part 3 of 3).
 * Primary sources: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayEnvelopeMapper.kt
 *                  bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayPrincipalMapper.kt
 * Schema snapshot (`schemas/relay-envelope.v1.json`):
 *   - `principal_assertion.properties.scopes` is optional.
 *   - When present: `type: "array"`, `uniqueItems: true`, `items: { "type": "string", "maxLength": 64 }`.
 */
package com.inscopexlabs.gitana.gitbridge.relay

import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayPrincipalScopesShapeTest {

    private fun newWireMapper(): RelayEnvelopeMapper = RelayEnvelopeMapper(
        clock = PrincipalTestFixtures.newClock(),
        expectedDeviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
    )

    private fun parseRequestWithScopes(scopesElement: JsonElement): RelayFrameResult {
        val raw = PrincipalTestFixtures.requestFrameJson(
            includeScopes = true,
            scopesElement = scopesElement,
        )
        return newWireMapper().parse(raw)
    }

    @Test
    fun `scopes as an array of strings is accepted per schema`() {
        val result = parseRequestWithScopes(
            JsonArray(listOf(JsonPrimitive("read:repo"), JsonPrimitive("write:branch"))),
        )
        assertTrue("Expected Parsed, got $result", result is RelayFrameResult.Parsed)
        val assertion = (result as RelayFrameResult.Parsed).frame.principalAssertion!!
        assertEquals(listOf("read:repo", "write:branch"), assertion.scopes)

        val mapped = PrincipalTestFixtures.newMapper().mapFromAssertion(assertion)
        assertTrue(mapped is PrincipalMappingResult.Mapped)
        assertEquals(listOf("read:repo", "write:branch"), (mapped as PrincipalMappingResult.Mapped).advisoryScopes)
    }

    @Test
    fun `empty scopes array is accepted per contract`() {
        val result = parseRequestWithScopes(JsonArray(emptyList()))
        assertTrue("Expected Parsed for empty scopes array, got $result", result is RelayFrameResult.Parsed)
        val assertion = (result as RelayFrameResult.Parsed).frame.principalAssertion!!
        assertEquals(emptyList<String>(), assertion.scopes)

        val mapped = PrincipalTestFixtures.newMapper().mapFromAssertion(assertion)
        assertTrue(mapped is PrincipalMappingResult.Mapped)
        assertEquals(emptyList<String>(), (mapped as PrincipalMappingResult.Mapped).advisoryScopes)
    }

    @Test
    fun `missing scopes field is accepted per contract`() {
        // `scopes` is optional in relay-envelope.v1.json (`required: ["agent_id", "asserted_by", "asserted_at"]`).
        val raw = PrincipalTestFixtures.requestFrameJson(includeScopes = false)
        val result = newWireMapper().parse(raw)
        assertTrue("Expected Parsed when scopes omitted, got $result", result is RelayFrameResult.Parsed)
        val assertion = (result as RelayFrameResult.Parsed).frame.principalAssertion!!
        assertEquals(emptyList<String>(), assertion.scopes)
    }

    @Test
    fun `scopes as a bare string is refused`() {
        val result = parseRequestWithScopes(JsonPrimitive("admin"))
        assertTrue("Expected Rejected for bare string scopes, got $result", result is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MISSING_FIELD, (result as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `scopes as an object is refused`() {
        val obj = buildJsonObject { put("read", true) }
        val result = parseRequestWithScopes(obj)
        assertTrue("Expected Rejected for object scopes, got $result", result is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MISSING_FIELD, (result as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `scopes containing a null element is refused`() {
        val result = parseRequestWithScopes(JsonArray(listOf(JsonPrimitive("read:repo"), JsonNull)))
        assertTrue("Expected Rejected for null element in scopes, got $result", result is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MISSING_FIELD, (result as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `scopes containing a non-string element is refused`() {
        val numericResult = parseRequestWithScopes(JsonArray(listOf(JsonPrimitive(123))))
        assertTrue("Expected Rejected for numeric element in scopes", numericResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MISSING_FIELD, (numericResult as RelayFrameResult.Rejected).kind)

        val nestedObjResult = parseRequestWithScopes(JsonArray(listOf(buildJsonObject { put("scope", "read") })))
        assertTrue("Expected Rejected for nested object element in scopes", nestedObjResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MISSING_FIELD, (nestedObjResult as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `duplicate or oversized scope elements are refused per schema`() {
        // uniqueItems: true on scopes array
        val duplicateWire = parseRequestWithScopes(JsonArray(listOf(JsonPrimitive("read"), JsonPrimitive("read"))))
        assertTrue(duplicateWire is RelayFrameResult.Rejected)

        val duplicateMapper = PrincipalTestFixtures.newMapper().mapFromAssertion(
            PrincipalTestFixtures.fakeAssertion(scopes = listOf("read", "read")),
        )
        assertTrue(duplicateMapper is PrincipalMappingResult.Rejected)
        assertEquals(PrincipalMappingRejection.MALFORMED_SCOPES, (duplicateMapper as PrincipalMappingResult.Rejected).kind)

        // maxLength: 64 on scope item
        val overMaxScope = "s".repeat(RelayPrincipalMapper.MAX_SCOPE_LENGTH + 1)
        val oversizedWire = parseRequestWithScopes(JsonArray(listOf(JsonPrimitive(overMaxScope))))
        assertTrue(oversizedWire is RelayFrameResult.Rejected)

        val oversizedMapper = PrincipalTestFixtures.newMapper().mapFromAssertion(
            PrincipalTestFixtures.fakeAssertion(scopes = listOf(overMaxScope)),
        )
        assertTrue(oversizedMapper is PrincipalMappingResult.Rejected)
        assertEquals(PrincipalMappingRejection.MALFORMED_SCOPES, (oversizedMapper as PrincipalMappingResult.Rejected).kind)
    }

    @Test
    fun `unknown scope name is accepted as advisory per open string schema`() {
        // Schema places no enum on scope item strings (open advisory strings <= 64 chars).
        val result = parseRequestWithScopes(
            JsonArray(listOf(JsonPrimitive("custom:vendor:superadmin"))),
        )
        assertTrue("Expected Parsed for unknown advisory scope name, got $result", result is RelayFrameResult.Parsed)
        val mapped = PrincipalTestFixtures.newMapper().mapFromAssertion(
            (result as RelayFrameResult.Parsed).frame.principalAssertion,
        )
        assertTrue(mapped is PrincipalMappingResult.Mapped)
        assertEquals(listOf("custom:vendor:superadmin"), (mapped as PrincipalMappingResult.Mapped).advisoryScopes)
    }

    @Test
    fun `privacy - scopes shape rejection does not leak scope content into exception`() {
        val secretScope = "secret_scope_value_should_not_leak_9876"
        val badWire = parseRequestWithScopes(JsonArray(listOf(JsonPrimitive(secretScope), JsonNull))) as RelayFrameResult.Rejected
        assertNoSecretLeaks(badWire.reason + "|" + badWire.toString(), listOf(secretScope))

        val oversizedSecret = "leak_${"x".repeat(70)}"
        val badMapper = PrincipalTestFixtures.newMapper().mapFromAssertion(
            PrincipalTestFixtures.fakeAssertion(
                scopes = listOf(oversizedSecret),
                assertedAt = Instant.ofEpochMilli(TestRelayClock.DEFAULT_NOW_MILLIS).toString(),
            ),
        ) as PrincipalMappingResult.Rejected
        assertNoSecretLeaks(badMapper.reason + "|" + badMapper.toString(), listOf(oversizedSecret))
    }
}
