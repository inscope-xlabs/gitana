package com.inscopexlabs.gitana.gitbridge.local.routes

import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.messaging.CreateMessageResult
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageKind
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageLookupResult
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageService
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageSeverity
import com.inscopexlabs.gitana.gitbridge.local.mapping.StrictJson
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respondText
import org.json.JSONArray
import org.json.JSONObject

/**
 * Loopback messaging routes (Milestone 1).
 *
 * POST /api/v1/messages
 * GET  /api/v1/messages/{id}
 *
 * Owner is taken from the authenticated session guard. Unknown fields and wrong types are rejected.
 */
class MessageRoute(
    private val messages: MessageService,
) {
    suspend fun create(call: ApplicationCall, guard: RequestGuard) {
        val bodyBytes = call.receive<ByteArray>()
        val bodyText = try {
            String(bodyBytes, Charsets.UTF_8)
        } catch (_: Exception) {
            reject(call, validation("Request body is not valid UTF-8."))
            return
        }
        if (!StrictJson.isStrictObject(bodyText)) {
            reject(call, validation("Request body is not valid JSON."))
            return
        }
        val root = try {
            JSONObject(bodyText)
        } catch (_: Exception) {
            reject(call, validation("Request body is not valid JSON."))
            return
        }

        // Reject unknown fields.
        val allowed = setOf("kind", "text", "severity", "choices")
        val keys = root.keys().asSequence().toSet()
        val unknown = keys - allowed
        if (unknown.isNotEmpty()) {
            reject(call, validation("Unknown field(s): ${unknown.sorted().joinToString(", ")}."))
            return
        }

        val kindWire = root.optString("kind", "")
        val kind = MessageKind.fromWire(kindWire)
            ?: return reject(call, validation("kind must be notice, decision or question."))

        if (!root.has("text") || root.opt("text") !is String) {
            return reject(call, validation("text must be a string."))
        }
        val text = root.getString("text")

        val severity: MessageSeverity? = if (root.has("severity")) {
            val s = root.opt("severity")
            if (s !is String) return reject(call, validation("severity must be a string."))
            MessageSeverity.fromWire(s)
                ?: return reject(call, validation("severity must be info, warning or error."))
        } else {
            null
        }

        val choices: List<String> = if (root.has("choices")) {
            val c = root.opt("choices")
            if (c !is JSONArray) return reject(call, validation("choices must be an array of strings."))
            (0 until c.length()).map { i ->
                val item = c.opt(i)
                if (item !is String) {
                    return reject(call, validation("each choice must be a string."))
                }
                item
            }
        } else {
            emptyList()
        }

        when (val result = messages.create(guard.owner, kind, text, severity, choices)) {
            is CreateMessageResult.Ok -> {
                val msg = result.message
                val statusCode = if (msg.status.name == "DELIVERED") {
                    HttpStatusCode.Accepted
                } else {
                    HttpStatusCode.Accepted
                }
                call.respondText(
                    JSONObject()
                        .put("id", msg.id)
                        .put("status", msg.status.toWire())
                        .toString(),
                    ContentType.Application.Json,
                    statusCode,
                )
            }
            is CreateMessageResult.Rejected -> {
                val (code, http) = when (result.code) {
                    "RATE_LIMITED" -> ErrorCode.RATE_LIMITED to 429
                    "FORBIDDEN" -> ErrorCode.FORBIDDEN to 403
                    "VALIDATION_FAILED" -> ErrorCode.VALIDATION_FAILED to 400
                    else -> ErrorCode.INTERNAL to 500
                }
                reject(
                    call,
                    BridgeError(
                        code,
                        when (code) {
                            ErrorCode.RATE_LIMITED -> ErrorCategory.RESOURCE_LIMIT
                            ErrorCode.FORBIDDEN -> ErrorCategory.AUTHORIZATION
                            ErrorCode.VALIDATION_FAILED -> ErrorCategory.VALIDATION
                            else -> ErrorCategory.INTERNAL
                        },
                        http,
                        false,
                        ExecutionState.FAILED,
                        result.message,
                    ),
                )
            }
        }
    }

    suspend fun get(call: ApplicationCall, id: String, guard: RequestGuard) {
        when (val result = messages.get(guard.owner, id)) {
            is MessageLookupResult.NotFound -> {
                reject(
                    call,
                    BridgeError(
                        ErrorCode.NOT_FOUND,
                        ErrorCategory.PROVIDER,
                        404,
                        false,
                        ExecutionState.FAILED,
                        "Unknown message id.",
                    ),
                )
            }
            is MessageLookupResult.Ok -> {
                val msg = result.message
                val json = JSONObject()
                    .put("id", msg.id)
                    .put("status", msg.status.toWire())
                if (msg.answer != null) {
                    json.put("answer", msg.answer)
                }
                call.respondText(
                    json.toString(),
                    ContentType.Application.Json,
                    HttpStatusCode.OK,
                )
            }
        }
    }

    private suspend fun reject(call: ApplicationCall, error: BridgeError) {
        call.respondText(
            errorJson(error),
            ContentType.Application.Json,
            HttpStatusCode.fromValue(error.httpStatus ?: 400),
        )
    }

    private fun validation(message: String): BridgeError = BridgeError(
        ErrorCode.VALIDATION_FAILED,
        ErrorCategory.VALIDATION,
        400,
        false,
        ExecutionState.FAILED,
        message,
    )

    private fun errorJson(error: BridgeError): String = JSONObject()
        .put(
            "error",
            JSONObject()
                .put("code", error.code.name)
                .put("category", error.category.name)
                .put("http_status", error.httpStatus)
                .put("retryable", error.retryable)
                .put("execution_state", error.executionState.name)
                .put("message", error.message),
        )
        .toString()
}
