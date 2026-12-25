package com.inscopexlabs.gitana.gitbridge.local.routes

import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageService
import com.inscopexlabs.gitana.task.contract.messaging.MessageBatchReply
import com.inscopexlabs.gitana.task.contract.messaging.MessageError
import com.inscopexlabs.gitana.task.contract.messaging.MessageReply
import com.inscopexlabs.gitana.task.contract.messaging.MessageValidator
import com.inscopexlabs.gitana.task.contract.messaging.ValidationResult
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respondText
import org.json.JSONArray
import org.json.JSONObject

/**
 * Loopback messaging routes (plan revision 2, Milestone 1).
 *
 * POST /api/v1/messages — batch request → reply object, HTTP 202
 * GET  /api/v1/messages/{ref} — reply object for one ref
 */
class MessageRoute(
    private val messages: MessageService,
) {
    suspend fun create(call: ApplicationCall, guard: RequestGuard) {
        val bodyText = try {
            String(call.receive<ByteArray>(), Charsets.UTF_8)
        } catch (_: Exception) {
            respondError(call, MessageError("VALIDATION_FAILED", "Request body is not valid UTF-8."), 400)
            return
        }

        when (val parsed = MessageValidator.parseAndValidate(bodyText)) {
            is ValidationResult.Fail -> {
                respondError(call, parsed.error, 400)
            }
            is ValidationResult.Ok -> {
                when (val result = messages.createBatch(guard.owner, parsed.request)) {
                    is MessageService.BatchResult.Ok ->
                        call.respondText(
                            replyJson(result.reply),
                            ContentType.Application.Json,
                            HttpStatusCode.Accepted,
                        )
                    is MessageService.BatchResult.Rejected ->
                        respondError(call, result.error, result.httpStatus)
                }
            }
        }
    }

    suspend fun get(call: ApplicationCall, ref: String, guard: RequestGuard) {
        when (val result = messages.getByRef(guard.owner, ref)) {
            is MessageService.BatchResult.Ok ->
                call.respondText(
                    replyJson(result.reply),
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            is MessageService.BatchResult.Rejected ->
                respondError(call, result.error, result.httpStatus)
        }
    }

    private suspend fun respondError(call: ApplicationCall, error: MessageError, httpStatus: Int) {
        call.respondText(
            errorJson(error),
            ContentType.Application.Json,
            HttpStatusCode.fromValue(httpStatus),
        )
    }

    private fun replyJson(reply: MessageBatchReply): String {
        val arr = JSONArray()
        for (r in reply.replies) {
            arr.put(replyItem(r))
        }
        return JSONObject().put("v", reply.version).put("replies", arr).toString()
    }

    private fun replyItem(r: MessageReply): JSONObject {
        val o = JSONObject().put("ref", r.ref).put("status", r.status.toWire())
        if (r.answer != null) o.put("answer", r.answer)
        return o
    }

    private fun errorJson(error: MessageError): String {
        val err = JSONObject()
            .put("code", error.code)
            .put("message", error.message)
        if (error.ref != null) err.put("ref", error.ref)
        return JSONObject().put("v", 1).put("error", err).toString()
    }
}
