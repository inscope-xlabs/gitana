package com.inscopexlabs.gitana.gitbridge.local.routes

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.ResponseEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.local.mapping.LocalEnvelopeMapper
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText

/**
 * POST /api/v1/tools/{operation}
 *
 * Path operation must equal the envelope's `operation`. Only the six canonical tools are routable.
 * Read ops → 200 + ResponseEnvelope. Mutating ops → 202 + AcceptedResponse as soon as the
 * request is accepted (poll status); one that finishes without being accepted gets its error
 * status and a ResponseEnvelope. Every request runs under the session's [RequestGuard].
 */
class ToolRoute(
    private val bridge: BridgeService,
    private val mapper: LocalEnvelopeMapper = LocalEnvelopeMapper(),
) {
    suspend fun handle(call: ApplicationCall, pathOperation: String, guard: RequestGuard) {
        val operation = ToolOperation.fromWireName(pathOperation)
        if (operation == null) {
            call.respondText(
                """{"error":{"code":"NOT_FOUND","category":"PROVIDER","http_status":404,"retryable":false,"execution_state":"FAILED","message":"Unknown route."}}""",
                ContentType.Application.Json,
                HttpStatusCode.NotFound,
            )
            return
        }

        val body = call.receiveText()
        when (val parsed = mapper.parseRequest(pathOperation, body)) {
            is LocalEnvelopeMapper.ParseResult.Fail -> {
                call.respondText(
                    mapper.validationErrorJson(parsed.error),
                    ContentType.Application.Json,
                    HttpStatusCode.fromValue(parsed.error.httpStatus ?: 400),
                )
            }
            is LocalEnvelopeMapper.ParseResult.Ok -> {
                if (!operation.mutating) {
                    respond(call, bridge.submit(parsed.envelope, guard), HttpStatusCode.OK)
                    return
                }
                when (val answer = bridge.accept(parsed.envelope, guard)) {
                    // 202 Accepted — client polls GET /api/v1/requests/{id}
                    is BridgeService.Acceptance.Accepted -> call.respondText(
                        mapper.toAcceptedJson(answer.requestId, answer.state),
                        ContentType.Application.Json,
                        HttpStatusCode.Accepted,
                    )
                    is BridgeService.Acceptance.Completed -> {
                        val status = answer.response.error?.httpStatus
                            ?.let { HttpStatusCode.fromValue(it) } ?: HttpStatusCode.OK
                        respond(call, answer.response, status)
                    }
                }
            }
        }
    }

    private suspend fun respond(call: ApplicationCall, response: ResponseEnvelope, status: HttpStatusCode) {
        call.respondText(mapper.toResponseJson(response), ContentType.Application.Json, status)
    }
}
