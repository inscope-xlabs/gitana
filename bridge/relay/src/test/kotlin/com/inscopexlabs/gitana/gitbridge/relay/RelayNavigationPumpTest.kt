package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.core.session.NavAnswer
import com.inscopexlabs.gitana.gitbridge.core.session.NavDelivery
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayNavigationPumpTest {

    private val mapper = RelayEnvelopeMapper(clock = TestRelayClock())
    private val handled = mutableListOf<NavDelivery>()
    private val sent = mutableListOf<String>()
    private var nextSeq = 6L

    private fun pump(answer: (NavDelivery) -> NavAnswer = { NavAnswer(200, "STATE ok", null) }) =
        RelayNavigationPump(
            mapper = mapper,
            nextOutboundSeq = { ++nextSeq },
            send = { json ->
                sent += json
                RelaySendResult.Sent(json.length)
            },
            handle = { delivery ->
                handled += delivery
                answer(delivery)
            },
        )

    private fun meta(json: String) =
        RelayEnvelopeMeta("nav_command", 2L, EnvelopeTestFixtures.DEFAULT_CORRELATION_ID, json)

    @Test
    fun `a navigation command is answered with the same correlation id`() = runTest {
        val result = pump().onEnvelope(EnvelopeTestFixtures.validCommandJson())

        assertTrue(result is RelaySendResult.Sent)
        val delivery = handled.single()
        assertEquals(EnvelopeTestFixtures.DEFAULT_CAPABILITY, delivery.capability)
        assertEquals("new", delivery.command)
        assertEquals(1L, delivery.commandSeq)
        assertEquals("op", delivery.params.single().name)
        assertEquals("read_file", delivery.params.single().value)

        val reply = (mapper.parse(sent.single()) as RelayFrameResult.Parsed).frame
        assertEquals(RelayFrameType.NAV_REPLY, reply.type)
        assertEquals(EnvelopeTestFixtures.DEFAULT_CORRELATION_ID, reply.correlationId)
        assertEquals(7L, reply.seq)
        assertEquals(200, reply.navReply?.httpStatus)
        assertEquals("STATE ok", reply.navReply?.body)
    }

    @Test
    fun `other frames are ignored`() = runTest {
        val pump = pump()

        assertNull(pump.onEnvelope(EnvelopeTestFixtures.validAckJson()))
        assertNull(pump.onEnvelope(EnvelopeTestFixtures.validReplyJson()))
        assertNull(pump.onEnvelope("not json"))

        assertTrue(handled.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a command that fails sends nothing and later commands are still answered`() = runTest {
        var calls = 0
        val pump = pump {
            if (++calls == 1) throw IllegalStateException("boom")
            NavAnswer(200, "STATE ok", null)
        }
        val command = EnvelopeTestFixtures.validCommandJson()

        pump.run(
            flowOf(
                RelayClientEvent.EnvelopeReceived(meta(command)),
                RelayClientEvent.EnvelopeReceived(meta(command)),
            ),
        )

        assertEquals(2, handled.size)
        assertEquals(1, sent.size)
    }
}
