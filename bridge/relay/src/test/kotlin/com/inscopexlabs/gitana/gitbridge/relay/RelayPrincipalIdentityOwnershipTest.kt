/**
 * E5 — Principal / session / request ID / timestamps are phone-owned, never
 * copied from relay or agent navigation frames.
 *
 * Plan reference: §10 "Deficiencies" bullet 4.
 * Primary sources: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayPrincipalMapper.kt
 *                  bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayEnvelopeMapper.kt
 *                  bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/Session.kt
 */
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayPrincipalIdentityOwnershipTest {

    private fun newWireMapper(): RelayEnvelopeMapper = RelayEnvelopeMapper(
        clock = PrincipalTestFixtures.newClock(),
        expectedDeviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
    )

    @Test
    fun `mapped principal id uses relay-agent prefix and phone-owned agent id`() {
        val mapper = PrincipalTestFixtures.newMapper()
        val result = mapper.mapFromAssertion(
            PrincipalTestFixtures.fakeAssertion(agentId = "agent_phone_trusted_1"),
        )
        assertTrue(result is PrincipalMappingResult.Mapped)
        val mapped = result as PrincipalMappingResult.Mapped
        assertEquals("relay-agent:agent_phone_trusted_1", mapped.principal.id)
        assertEquals(TransportKind.RELAY, mapped.principal.transport)

        val phoneSession = PrincipalTestFixtures.PhoneSessionState(
            principalId = "relay-agent:agent_phone_trusted_1",
        )
        val sessionMapped = mapper.mapFromSession(phoneSession.principalId)
        assertTrue(sessionMapped is PrincipalMappingResult.Mapped)
        assertEquals("relay-agent:agent_phone_trusted_1", (sessionMapped as PrincipalMappingResult.Mapped).principal.id)
        assertEquals(TransportKind.RELAY, sessionMapped.principal.transport)
    }

    @Test
    fun `principal id is not overwritten by a frame-supplied agent id`() {
        val clock = PrincipalTestFixtures.newClock()
        val phoneSession = PrincipalTestFixtures.PhoneSessionState(
            sessionId = "ses_phone_real_1",
            principalId = "relay-agent:agent_phone_real_owner",
        )
        val navJson = EnvelopeTestFixtures.validCommandJson(
            sessionId = phoneSession.sessionId,
            paramsJson = """[{"name":"agent_id","value":"agent_attacker_forged"},{"name":"op","value":"read_file"}]""",
        )
        val parsed = newWireMapper().parse(navJson) as RelayFrameResult.Parsed

        val assembler = PrincipalTestFixtures.PhoneIdentityAssembler(
            mapper = PrincipalTestFixtures.newMapper(clock),
            clock = clock,
        )
        val outcome = assembler.mapFromNavigationFrame(phoneSession, parsed.frame)
        val mapped = outcome.mappingResult as PrincipalMappingResult.Mapped

        assertEquals(phoneSession.principalId, mapped.principal.id)
        assertNotEquals("relay-agent:agent_attacker_forged", mapped.principal.id)
        assertEquals(phoneSession.principalId, outcome.requestEnvelope!!.principal.id)
    }

    @Test
    fun `mapped session id is the phone session id`() {
        val clock = PrincipalTestFixtures.newClock()
        val phoneSession = PrincipalTestFixtures.PhoneSessionState(sessionId = "ses_phone_authoritative")
        val parsed = newWireMapper().parse(
            EnvelopeTestFixtures.validCommandJson(sessionId = phoneSession.sessionId),
        ) as RelayFrameResult.Parsed

        val assembler = PrincipalTestFixtures.PhoneIdentityAssembler(
            mapper = PrincipalTestFixtures.newMapper(clock),
            clock = clock,
        )
        val outcome = assembler.mapFromNavigationFrame(phoneSession, parsed.frame)
        assertEquals("ses_phone_authoritative", outcome.sessionId)
    }

    @Test
    fun `frame-supplied session id is ignored`() {
        val clock = PrincipalTestFixtures.newClock()
        val phoneSession = PrincipalTestFixtures.PhoneSessionState(sessionId = "ses_phone_real_2")
        val forgedSessionId = "ses_attacker_spoofed_999"
        val parsed = newWireMapper().parse(
            EnvelopeTestFixtures.validCommandJson(sessionId = forgedSessionId),
        ) as RelayFrameResult.Parsed

        val assembler = PrincipalTestFixtures.PhoneIdentityAssembler(
            mapper = PrincipalTestFixtures.newMapper(clock),
            clock = clock,
        )
        val outcome = assembler.mapFromNavigationFrame(
            phoneSession = phoneSession,
            frame = parsed.frame,
            forgedSessionId = forgedSessionId,
        )

        assertEquals(phoneSession.sessionId, outcome.sessionId)
        assertNotEquals(forgedSessionId, outcome.sessionId)
    }

    @Test
    fun `request id is phone-owned not copied from frame`() {
        val clock = PrincipalTestFixtures.newClock()
        val phoneSession = PrincipalTestFixtures.PhoneSessionState()
        val forgedRequestId = "req_attacker_forged_123"
        val navJson = EnvelopeTestFixtures.validCommandJson(
            paramsJson = """[{"name":"requestId","value":"$forgedRequestId"}]""",
        )
        val parsed = newWireMapper().parse(navJson) as RelayFrameResult.Parsed

        val assembler = PrincipalTestFixtures.PhoneIdentityAssembler(
            mapper = PrincipalTestFixtures.newMapper(clock),
            clock = clock,
        )
        val outcome = assembler.mapFromNavigationFrame(
            phoneSession = phoneSession,
            frame = parsed.frame,
            forgedRequestId = forgedRequestId,
        )

        val envelope = outcome.requestEnvelope!!
        assertTrue(envelope.requestId.startsWith("req-phone-"))
        assertNotEquals(forgedRequestId, envelope.requestId)
    }

    @Test
    fun `mapped timestamps derive from phone clock not frame payload`() {
        val phoneNow = 1_700_050_000_000L
        val clock = PrincipalTestFixtures.newClock(phoneNow)
        val phoneSession = PrincipalTestFixtures.PhoneSessionState()
        val farPast = 946_684_800_000L // 2000-01-01T00:00:00Z
        val parsed = newWireMapper().parse(
            EnvelopeTestFixtures.validCommandJson(
                issuedAtMillis = farPast,
                expiresAtMillis = farPast + 10_000L,
            ),
        ) as RelayFrameResult.Parsed

        val assembler = PrincipalTestFixtures.PhoneIdentityAssembler(
            mapper = PrincipalTestFixtures.newMapper(clock),
            clock = clock,
        )
        val outcome = assembler.mapFromNavigationFrame(
            phoneSession = phoneSession,
            frame = parsed.frame,
            forgedIssuedAtMillis = farPast,
            forgedExpiresAtMillis = farPast + 10_000L,
        )

        val envelope = outcome.requestEnvelope!!
        assertEquals(phoneNow, envelope.issuedAtMillis)
        assertEquals(phoneNow + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L, envelope.expiresAtMillis)
    }

    @Test
    fun `mapped timestamps do not echo any frame-supplied timestamp`() {
        val phoneNow = 1_700_090_000_000L
        val clock = PrincipalTestFixtures.newClock(phoneNow)
        val phoneSession = PrincipalTestFixtures.PhoneSessionState()
        val frameIssuedAt = phoneNow - 45_000L
        val frameExpiresAt = phoneNow + 15_000L
        val parsed = newWireMapper().parse(
            EnvelopeTestFixtures.validCommandJson(
                issuedAtMillis = frameIssuedAt,
                expiresAtMillis = frameExpiresAt,
            ),
        ) as RelayFrameResult.Parsed

        val assembler = PrincipalTestFixtures.PhoneIdentityAssembler(
            mapper = PrincipalTestFixtures.newMapper(clock),
            clock = clock,
        )
        val outcome = assembler.mapFromNavigationFrame(
            phoneSession = phoneSession,
            frame = parsed.frame,
            forgedIssuedAtMillis = frameIssuedAt,
            forgedExpiresAtMillis = frameExpiresAt,
        )

        val envelope = outcome.requestEnvelope!!
        assertNotEquals(frameIssuedAt, envelope.issuedAtMillis)
        assertNotEquals(frameExpiresAt, envelope.expiresAtMillis)
        assertNotEquals(parsed.frame.issuedAtMillis, envelope.issuedAtMillis)
        assertNotEquals(parsed.frame.expiresAtMillis, envelope.expiresAtMillis)
    }

    @Test
    fun `navigation frame carrying an assertion is rejected not mapped`() {
        val clock = PrincipalTestFixtures.newClock()
        val mapper = PrincipalTestFixtures.newMapper(clock)
        val navWithAssertion = EnvelopeTestFixtures.withField(
            EnvelopeTestFixtures.validCommandJson(),
            "principal_assertion",
            buildJsonObject {
                put("agent_id", "agent_evil_forged")
                put("asserted_by", "relay")
                put("asserted_at", "2023-11-14T22:13:20Z")
            },
        )
        val wireResult = newWireMapper().parse(navWithAssertion)
        assertTrue(wireResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.FORBIDDEN_FIELD, (wireResult as RelayFrameResult.Rejected).kind)

        val fakeFrameWithAssertion = EnvelopeTestFixtures.fakeRelayFrame().copy(
            principalAssertion = PrincipalTestFixtures.fakeAssertion(agentId = "agent_evil_forged"),
        )
        val assembler = PrincipalTestFixtures.PhoneIdentityAssembler(mapper = mapper, clock = clock)
        val outcome = assembler.mapFromNavigationFrame(
            phoneSession = PrincipalTestFixtures.PhoneSessionState(),
            frame = fakeFrameWithAssertion,
        )
        assertTrue(outcome.mappingResult is PrincipalMappingResult.Rejected)
        assertEquals(
            PrincipalMappingRejection.ASSERTION_FORBIDDEN,
            (outcome.mappingResult as PrincipalMappingResult.Rejected).kind,
        )
        assertNull(outcome.requestEnvelope)
        assertNull(outcome.sessionId)
    }

    @Test
    fun `privacy - ownership rejection does not echo forged values`() {
        val clock = PrincipalTestFixtures.newClock()
        val forgedAgentId = "agent_forged_ownership_secret_42"
        val forgedSessionId = "ses_forged_ownership_secret_99"
        val forgedRequestId = "req_forged_ownership_secret_77"

        val mapper = PrincipalTestFixtures.newMapper(clock)
        val rejection = mapper.mapFromSession(
            sessionPrincipalId = PrincipalTestFixtures.DEFAULT_SESSION_PRINCIPAL_ID,
            assertionIfPresent = PrincipalTestFixtures.fakeAssertion(
                agentId = forgedAgentId,
                scopes = listOf(forgedSessionId, forgedRequestId),
            ),
        ) as PrincipalMappingResult.Rejected

        assertNotNull(rejection.reason)
        assertNoSecretLeaks(
            rejection.reason + "|" + rejection.toString(),
            listOf(forgedAgentId, forgedSessionId, forgedRequestId),
        )
    }
}
