/**
 * E4 — Strict frame type/payload pairing.
 *
 * Plan reference: §9 "Deficiencies" item 5.
 * Primary source: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayEnvelopeMapper.kt
 */
package com.inscopexlabs.gitana.gitbridge.relay

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelayEnvelopeMapperStrictPairingTest {

    private fun newMapper(
        clock: TestRelayClock = TestRelayClock(),
        expectedDeviceId: String = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
    ): RelayEnvelopeMapper = RelayEnvelopeMapper(
        clock = clock,
        expectedDeviceId = expectedDeviceId,
    )

    @Test
    fun `nav_command payload with nav_reply type is refused`() {
        val mapper = newMapper()
        val mutated = EnvelopeTestFixtures.withTypeField(
            EnvelopeTestFixtures.validCommandJson(),
            RelayFrameType.NAV_REPLY.wireName,
        )

        val result = mapper.parse(mutated)
        assertTrue("Expected Rejected, got $result", result is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MALFORMED_PAYLOAD, (result as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `nav_reply payload with nav_command type is refused`() {
        val mapper = newMapper()
        val mutated = EnvelopeTestFixtures.withTypeField(
            EnvelopeTestFixtures.validReplyJson(),
            RelayFrameType.NAV_COMMAND.wireName,
        )

        val result = mapper.parse(mutated)
        assertTrue("Expected Rejected, got $result", result is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MALFORMED_PAYLOAD, (result as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `session_hello payload with other frame types and assertion rules are refused`() {
        val mapper = newMapper()
        val helloJson = EnvelopeTestFixtures.validHelloJson()

        // session_hello payload tagged as nav_command lacks correlation_id and valid command payload.
        val asNavCmdNoCorr = EnvelopeTestFixtures.withTypeField(helloJson, RelayFrameType.NAV_COMMAND.wireName)
        val noCorrResult = mapper.parse(asNavCmdNoCorr)
        assertTrue(noCorrResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MISSING_FIELD, (noCorrResult as RelayFrameResult.Rejected).kind)

        // session_hello payload tagged as nav_command with correlation_id still fails payload pairing.
        val asNavCmdWithCorr = EnvelopeTestFixtures.withField(
            asNavCmdNoCorr,
            "correlation_id",
            EnvelopeTestFixtures.jsonString("corr_pair_1"),
        )
        val cmdPayloadResult = mapper.parse(asNavCmdWithCorr)
        assertTrue(cmdPayloadResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MALFORMED_PAYLOAD, (cmdPayloadResult as RelayFrameResult.Rejected).kind)

        // session_hello payload tagged as request requires principal_assertion + correlation_id.
        val asRequest = EnvelopeTestFixtures.withField(
            EnvelopeTestFixtures.withTypeField(helloJson, RelayFrameType.REQUEST.wireName),
            "correlation_id",
            EnvelopeTestFixtures.jsonString("corr_req_1"),
        )
        val reqResult = mapper.parse(asRequest)
        assertTrue(reqResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MISSING_FIELD, (reqResult as RelayFrameResult.Rejected).kind)

        // nav_command carrying principal_assertion is explicitly forbidden (RTB-D22 / O5).
        val navWithAssertion = EnvelopeTestFixtures.withField(
            EnvelopeTestFixtures.validCommandJson(),
            "principal_assertion",
            buildJsonObject {
                put("agent_id", "agent_evil")
                put("asserted_by", "relay")
                put("asserted_at", "2023-11-14T22:13:20Z")
            },
        )
        val forbiddenResult = mapper.parse(navWithAssertion)
        assertTrue(forbiddenResult is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.FORBIDDEN_FIELD, (forbiddenResult as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `unsupported frame type discriminant is refused before downstream delivery`() = runTest {
        val mapper = newMapper()
        val unknownJson = EnvelopeTestFixtures.withTypeField(
            EnvelopeTestFixtures.validAckJson(),
            "unknown_frame_v9",
        )

        // Mapper parses unknown discriminant cleanly as type = null so RelayClient drops it safely.
        val parsed = mapper.parse(unknownJson) as RelayFrameResult.Parsed
        assertNull(parsed.frame.type)
        assertEquals("unknown_frame_v9", parsed.frame.rawType)

        // End-to-end at RelayClient: unknown discriminant is refused/dropped via FrameDropped and never emitted as EnvelopeReceived.
        val clock = TestRelayClock()
        lateinit var receiveKey: ByteArray
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                receiveKey = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID).toPhone
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)
        val events = mutableListOf<RelayClientEvent>()
        val collector = launch { client.events().take(2).toList(events) }

        val connected = client.connect() as RelayConnectResult.Connected
        assertEquals(EnvelopeTestFixtures.DEFAULT_SESSION_ID, connected.sessionId)
        harness.upgrades.single().socket.sendFromServer(signWireFrame(receiveKey, unknownJson))
        runCurrent()
        client.close()
        collector.join()

        assertTrue(events.none { it is RelayClientEvent.EnvelopeReceived })
        val dropped = events.filterIsInstance<RelayClientEvent.FrameDropped>().single()
        assertEquals(RelayFailure.UnknownFrameType("unknown_frame_v9"), dropped.failure)
    }

    @Test
    fun `nav_command missing a required field is refused`() {
        val mapper = newMapper()
        val base = EnvelopeTestFixtures.validCommandJson()

        val cases = listOf(
            EnvelopeTestFixtures.withoutPayloadField(base, "t") to RelayFrameRejection.MALFORMED_PAYLOAD,
            EnvelopeTestFixtures.withoutField(base, "correlation_id") to RelayFrameRejection.MISSING_FIELD,
            EnvelopeTestFixtures.withoutField(base, "payload") to RelayFrameRejection.MISSING_FIELD,
            // cmd without seq violates O5 rule (seq required iff cmd present)
            EnvelopeTestFixtures.withoutPayloadField(base, "seq") to RelayFrameRejection.MALFORMED_PAYLOAD,
            // seq without cmd also violates O5 rule
            EnvelopeTestFixtures.withoutPayloadField(base, "cmd") to RelayFrameRejection.MALFORMED_PAYLOAD,
            // non-capability value in `t`
            EnvelopeTestFixtures.withPayloadField(base, "t", EnvelopeTestFixtures.jsonString("not_a_cap")) to RelayFrameRejection.MALFORMED_PAYLOAD,
        )

        cases.forEach { (badJson, expectedKind) ->
            val result = mapper.parse(badJson)
            assertTrue("Expected Rejected for $badJson, got $result", result is RelayFrameResult.Rejected)
            assertEquals("Wrong rejection kind for $badJson", expectedKind, (result as RelayFrameResult.Rejected).kind)
        }
    }

    @Test
    fun `nav_command with extra unexpected field is refused per contract`() {
        val mapper = newMapper()
        val base = EnvelopeTestFixtures.validCommandJson()

        // Extra field inside nav_command payload
        val extraPayloadField = EnvelopeTestFixtures.withPayloadField(
            base,
            "unexpected_nav_field",
            EnvelopeTestFixtures.jsonString("injected"),
        )
        val payloadRejected = mapper.parse(extraPayloadField)
        assertTrue(payloadRejected is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MALFORMED_PAYLOAD, (payloadRejected as RelayFrameResult.Rejected).kind)

        // Extra field at top level of envelope
        val extraEnvelopeField = EnvelopeTestFixtures.withField(
            base,
            "extra_top_level",
            EnvelopeTestFixtures.jsonString("injected"),
        )
        val topLevelRejected = mapper.parse(extraEnvelopeField)
        assertTrue(topLevelRejected is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.FORBIDDEN_FIELD, (topLevelRejected as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `privacy - mapper rejection error does not echo payload content`() {
        val mapper = newMapper()
        val sensitiveBody = "SENSITIVE_FILE_CONTENT_SHOULD_NOT_ECHO_98765"
        val sensitiveToken = "ghp_TopSecretLeakCheckToken1234567890"
        val badCommand = EnvelopeTestFixtures.withPayloadField(
            EnvelopeTestFixtures.validCommandJson(),
            "unexpected_secret",
            EnvelopeTestFixtures.jsonString("$sensitiveBody|$sensitiveToken"),
        )
        val swappedReplyAsCommand = EnvelopeTestFixtures.withTypeField(
            EnvelopeTestFixtures.validReplyJson(body = sensitiveBody, errorCode = sensitiveToken),
            RelayFrameType.NAV_COMMAND.wireName,
        )

        listOf(badCommand, swappedReplyAsCommand, "not json $sensitiveBody $sensitiveToken").forEach { input ->
            val rejected = mapper.parse(input) as RelayFrameResult.Rejected
            assertNoSecretLeaks(
                rejected.reason + "|" + rejected.toString(),
                listOf(sensitiveBody, sensitiveToken, EnvelopeTestFixtures.DEFAULT_CAPABILITY),
            )
        }
    }
}
