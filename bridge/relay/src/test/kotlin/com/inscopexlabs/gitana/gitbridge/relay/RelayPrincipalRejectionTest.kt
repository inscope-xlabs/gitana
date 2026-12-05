/**
 * E5 — Missing/malformed assertion or session principal must reject; no
 * anonymous or default privileged principal; navigation-assertion rejection.
 *
 * Plan reference: §10 "Deficiencies" bullet 6, plus `RTB-D22`:
 * "Navigation frames carrying an assertion are rejected."
 * Primary sources: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayPrincipalMapper.kt
 *                  bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayEnvelopeMapper.kt
 */
package com.inscopexlabs.gitana.gitbridge.relay

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayPrincipalRejectionTest {

    private fun newMapper(): RelayPrincipalMapper = PrincipalTestFixtures.newMapper()

    private fun newWireMapper(): RelayEnvelopeMapper = RelayEnvelopeMapper(
        clock = PrincipalTestFixtures.newClock(),
        expectedDeviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
    )

    @Test
    fun `null assertion is rejected not mapped to anonymous`() {
        val result = newMapper().mapFromAssertion(null)
        assertTrue("Expected Rejected for null assertion, got $result", result is PrincipalMappingResult.Rejected)
        val rejected = result as PrincipalMappingResult.Rejected
        assertEquals(PrincipalMappingRejection.MISSING_ASSERTION, rejected.kind)
        assertFalse(rejected.reason.contains("anonymous", ignoreCase = true))
    }

    @Test
    fun `empty assertion object is rejected`() {
        val wireJson = PrincipalTestFixtures.requestFrameJson(assertionOverride = buildJsonObject { })
        val wireResult = newWireMapper().parse(wireJson)
        assertTrue("Expected Rejected for {} assertion, got $wireResult", wireResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MISSING_FIELD, (wireResult as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `non-JSON assertion payload is rejected`() {
        val wireResult = newWireMapper().parse("{not-json-at-all-secret-agent_bad")
        assertTrue(wireResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MALFORMED_JSON, (wireResult as RelayFrameResult.Rejected).kind)

        val notObjectResult = newWireMapper().parse("\"just-a-string-secret-agent_bad\"")
        assertTrue(notObjectResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.NOT_AN_OBJECT, (notObjectResult as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `assertion missing required field is rejected`() {
        val wireMapper = newWireMapper()
        val missingAgentId = PrincipalTestFixtures.requestFrameJson(
            assertionOverride = buildJsonObject {
                put("asserted_by", "relay")
                put("asserted_at", "2023-11-14T22:13:20Z")
            },
        )
        val missingAssertedBy = PrincipalTestFixtures.requestFrameJson(
            assertionOverride = buildJsonObject {
                put("agent_id", PrincipalTestFixtures.DEFAULT_AGENT_ID)
                put("asserted_at", "2023-11-14T22:13:20Z")
            },
        )
        val missingAssertedAt = PrincipalTestFixtures.requestFrameJson(
            assertionOverride = buildJsonObject {
                put("agent_id", PrincipalTestFixtures.DEFAULT_AGENT_ID)
                put("asserted_by", "relay")
            },
        )
        val missingAssertionEntirely = PrincipalTestFixtures.requestFrameJson(includeAssertion = false)

        listOf(missingAgentId, missingAssertedBy, missingAssertedAt, missingAssertionEntirely).forEach { raw ->
            val res = wireMapper.parse(raw)
            assertTrue("Expected Rejected for $raw, got $res", res is RelayFrameResult.Rejected)
            assertEquals(RelayFrameRejection.MISSING_FIELD, (res as RelayFrameResult.Rejected).kind)
        }
    }

    @Test
    fun `assertion with wrong field types is rejected`() {
        val wireMapper = newWireMapper()
        val numericAgentId = PrincipalTestFixtures.requestFrameJson(
            assertionOverride = buildJsonObject {
                put("agent_id", 12345)
                put("asserted_by", "relay")
                put("asserted_at", "2023-11-14T22:13:20Z")
            },
        )
        val stringScopes = PrincipalTestFixtures.requestFrameJson(
            assertionOverride = buildJsonObject {
                put("agent_id", PrincipalTestFixtures.DEFAULT_AGENT_ID)
                put("asserted_by", "relay")
                put("asserted_at", "2023-11-14T22:13:20Z")
                put("scopes", JsonPrimitive("admin"))
            },
        )
        listOf(numericAgentId, stringScopes).forEach { raw ->
            val res = wireMapper.parse(raw)
            assertTrue("Expected Rejected for wrong type frame $raw", res is RelayFrameResult.Rejected)
            assertEquals(RelayFrameRejection.MISSING_FIELD, (res as RelayFrameResult.Rejected).kind)
        }
    }

    @Test
    fun `missing session principal is rejected`() {
        val result = newMapper().mapFromSession(sessionPrincipalId = null)
        assertTrue(result is PrincipalMappingResult.Rejected)
        assertEquals(
            PrincipalMappingRejection.MISSING_SESSION_PRINCIPAL,
            (result as PrincipalMappingResult.Rejected).kind,
        )
    }

    @Test
    fun `malformed session principal is rejected`() {
        val mapper = newMapper()
        val blankResult = mapper.mapFromSession(sessionPrincipalId = "   ")
        assertTrue(blankResult is PrincipalMappingResult.Rejected)
        assertEquals(
            PrincipalMappingRejection.MISSING_SESSION_PRINCIPAL,
            (blankResult as PrincipalMappingResult.Rejected).kind,
        )

        val oversizedId = "ses_" + "a".repeat(RelayPrincipalMapper.MAX_PRINCIPAL_ID_LENGTH + 1)
        val oversizedResult = mapper.mapFromSession(sessionPrincipalId = oversizedId)
        assertTrue(oversizedResult is PrincipalMappingResult.Rejected)
        assertEquals(
            PrincipalMappingRejection.MISSING_SESSION_PRINCIPAL,
            (oversizedResult as PrincipalMappingResult.Rejected).kind,
        )
    }

    @Test
    fun `no anonymous principal is produced on any rejection path`() {
        val mapper = newMapper()
        val rejectionInputs = listOf(
            mapper.mapFromAssertion(null),
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(agentId = "")),
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(agentId = "bad id")),
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedBy = "attacker")),
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = "banana")),
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(scopes = listOf("s".repeat(65)))),
            mapper.mapFromSession(null),
            mapper.mapFromSession(""),
            mapper.mapFromSession("relay-agent:owner", PrincipalTestFixtures.fakeAssertion()),
        )

        rejectionInputs.forEach { result ->
            assertTrue("Expected Rejected, got $result", result is PrincipalMappingResult.Rejected)
            val text = result.toString().lowercase()
            assertFalse("Unexpected anonymous fallback in $text", text.contains("anonymous"))
        }
    }

    @Test
    fun `no default privileged principal is produced on any rejection path`() {
        val mapper = newMapper()
        val privilegedMarkers = listOf("admin", "system", "root", "superuser", "privileged", "wildcard")
        val rejectionInputs = listOf(
            mapper.mapFromAssertion(null),
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(agentId = "invalid")),
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedBy = "evil")),
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = "")),
            mapper.mapFromSession(null),
            mapper.mapFromSession("relay-agent:owner", PrincipalTestFixtures.fakeAssertion()),
        )

        rejectionInputs.forEach { result ->
            assertTrue("Expected Rejected, got $result", result is PrincipalMappingResult.Rejected)
            val text = result.toString().lowercase()
            privilegedMarkers.forEach { marker ->
                assertFalse("Unexpected privileged fallback marker '$marker' in $text", text.contains(marker))
            }
        }
    }

    @Test
    fun `navigation frame carrying an assertion is rejected not mapped`() {
        // Wire level: nav_command with principal_assertion must be rejected as FORBIDDEN_FIELD
        val navWithAssertion = EnvelopeTestFixtures.withField(
            EnvelopeTestFixtures.validCommandJson(),
            "principal_assertion",
            buildJsonObject {
                put("agent_id", "agent_evil")
                put("asserted_by", "relay")
                put("asserted_at", "2023-11-14T22:13:20Z")
            },
        )
        val wireRejected = newWireMapper().parse(navWithAssertion)
        assertTrue(wireRejected is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.FORBIDDEN_FIELD, (wireRejected as RelayFrameResult.Rejected).kind)

        // Mapper level: mapFromSession refuses any non-null assertion
        val mapperRejected = newMapper().mapFromSession(
            sessionPrincipalId = PrincipalTestFixtures.DEFAULT_SESSION_PRINCIPAL_ID,
            assertionIfPresent = PrincipalTestFixtures.fakeAssertion(),
        )
        assertTrue(mapperRejected is PrincipalMappingResult.Rejected)
        assertEquals(
            PrincipalMappingRejection.ASSERTION_FORBIDDEN,
            (mapperRejected as PrincipalMappingResult.Rejected).kind,
        )
    }

    @Test
    fun `privacy - rejection exceptions contain no assertion content or session id`() {
        val mapper = newMapper()
        val secretAgentId = "agent_secret_rejection_999"
        val secretSessionId = "ses_secret_session_id_777"
        val secretToken = "ghp_SecretTokenNeverLeak123"

        val assertionRejections = listOf(
            mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(agentId = "$secretAgentId!")),
            mapper.mapFromAssertion(
                PrincipalTestFixtures.fakeAssertion(
                    agentId = secretAgentId,
                    assertedBy = "evil_$secretToken",
                ),
            ),
            mapper.mapFromSession(
                sessionPrincipalId = secretSessionId,
                assertionIfPresent = PrincipalTestFixtures.fakeAssertion(
                    agentId = secretAgentId,
                    scopes = listOf(secretToken),
                ),
            ),
            mapper.mapFromSession(sessionPrincipalId = "   $secretSessionId  ".repeat(20)),
        )

        assertionRejections.forEach { result ->
            val rejected = result as PrincipalMappingResult.Rejected
            assertNoSecretLeaks(
                rejected.reason + "|" + rejected.toString(),
                listOf(secretAgentId, secretSessionId, secretToken),
            )
        }
    }
}
