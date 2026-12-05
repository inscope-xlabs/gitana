package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.core.session.NavAnswer
import com.inscopexlabs.gitana.gitbridge.core.session.NavDelivery
import com.inscopexlabs.gitana.gitbridge.core.session.NavDeliveryParam
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow

/**
 * Connects the authenticated relay stream to the navigation adapter: each `nav_command` that
 * [RelayClient] has verified is handed to [handle], and the answer goes back as a `nav_reply`
 * with the same correlation id.
 *
 * Standard 1 – Stage 1: consume relay events, answer navigation commands.
 * Standard 1 – Stage 2: the client has already checked the MAC, the relay session, the sequence
 *                       and the expiry; this class checks only that the frame is a command.
 * Standard 1 – Stage 3: any other frame is ignored. A reply that cannot be built or sent is
 *                       dropped, and the relay reports an unknown outcome to the caller; a link
 *                       used by that command still answers an identical retry from the cache.
 */
class RelayNavigationPump(
    private val mapper: RelayEnvelopeMapper,
    private val nextOutboundSeq: () -> Long,
    private val send: (envelopeJson: String) -> RelaySendResult,
    private val handle: suspend (NavDelivery) -> NavAnswer,
) {

    /** Answers commands from [events], one after another, until the flow ends or is cancelled. */
    suspend fun run(events: Flow<RelayClientEvent>) {
        events.collect { event ->
            if (event is RelayClientEvent.EnvelopeReceived) onEnvelope(event.envelope.envelopeJson)
        }
    }

    /** Returns the result of sending the reply, or null if no reply was produced. */
    suspend fun onEnvelope(envelopeJson: String): RelaySendResult? {
        val frame = (mapper.parse(envelopeJson) as? RelayFrameResult.Parsed)?.frame ?: return null
        if (frame.type != RelayFrameType.NAV_COMMAND) return null
        val command = frame.navCommand ?: return null
        val correlationId = frame.correlationId ?: return null

        val delivery = NavDelivery(
            capability = command.capability,
            command = command.command,
            params = command.params.map { NavDeliveryParam(it.name, it.value) },
            commandSeq = command.seq,
        )
        val answer = try {
            handle(delivery)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // One failed command must not stop the pump for the commands after it.
            return null
        }
        val reply = mapper.buildNavReply(
            deviceId = frame.deviceId,
            sessionId = frame.sessionId,
            seq = nextOutboundSeq(),
            correlationId = correlationId,
            reply = RelayNavReply(answer.httpStatus, answer.body, answer.errorCode?.name),
        ) ?: return RelaySendResult.Failed(RelayFailure.Internal("The navigation reply could not be built"))
        return send(reply)
    }
}
