package com.inscopexlabs.gitana.gitbridge.local.mapping

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.ResponseEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolArguments
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.format.DateTimeParseException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Maps local HTTP JSON bodies to and from the canonical contracts (D3).
 *
 * - The body must be one strict JSON object, and every field must have the type and the bounds
 *   its schema gives it; nothing is coerced.
 * - Unknown fields on the request envelope are rejected (RTB-08).
 * - RFC 3339 UTC timestamps become epoch millis at the boundary.
 * - Path [operation] must equal the envelope's `operation`.
 * - [ResponseEnvelope] with `state == SUCCEEDED` and a non-null `error` is rejected on the way out.
 */
class LocalEnvelopeMapper {

    sealed interface ParseResult {
        data class Ok(val envelope: RequestEnvelope) : ParseResult
        data class Fail(val error: BridgeError) : ParseResult
    }

    /**
     * The `Content-Type` a tool request must carry (`local-transport.v1.json`, `RequestHeaders`).
     * Returns the error to send, or null when [contentTypeHeaders] is acceptable.
     */
    fun checkContentType(contentTypeHeaders: List<String>): BridgeError? {
        val value = contentTypeHeaders.singleOrNull()?.trim()
        return if (value != null && JSON_CONTENT_TYPE.matches(value)) {
            null
        } else {
            validation("Content-Type must be application/json.")
        }
    }

    /** As [parseRequest] for the bytes received. Bytes that are not UTF-8 are refused, not replaced. */
    fun parseRequest(pathOperation: String, body: ByteArray): ParseResult {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(body))
                .toString()
        } catch (_: CharacterCodingException) {
            return ParseResult.Fail(validation("Request body is not valid UTF-8."))
        }
        return parseRequest(pathOperation, text)
    }

    /**
     * @param pathOperation wire name from `/api/v1/tools/{operation}`
     * @param body raw JSON request body (already size-bounded by D1)
     */
    fun parseRequest(pathOperation: String, body: String): ParseResult = try {
        parseEnvelope(pathOperation, body)
    } catch (invalid: InvalidField) {
        ParseResult.Fail(validation(invalid.reason))
    }

    private fun parseEnvelope(pathOperation: String, body: String): ParseResult {
        val operation = ToolOperation.fromWireName(pathOperation)
            ?: return ParseResult.Fail(validation("Unknown operation."))

        if (!StrictJson.isStrictObject(body)) {
            return ParseResult.Fail(validation("Request body is not valid JSON."))
        }
        val root = try {
            JSONObject(body)
        } catch (_: JSONException) {
            return ParseResult.Fail(validation("Request body is not valid JSON."))
        }

        val keys = root.keys().asSequence().toSet()
        if (!keys.containsAll(REQUIRED_ENVELOPE_KEYS)) {
            val missing = REQUIRED_ENVELOPE_KEYS - keys
            return ParseResult.Fail(validation("Missing required field(s): ${missing.sorted().joinToString()}."))
        }
        val unknown = keys - ALLOWED_ENVELOPE_KEYS
        if (unknown.isNotEmpty()) {
            return ParseResult.Fail(validation("Unknown field(s): ${describe(unknown)}."))
        }

        val contractVersion = ContractVersion.parse(root.string("contract_version"))
            ?: return ParseResult.Fail(
                BridgeError(
                    ErrorCode.UNSUPPORTED_VERSION,
                    ErrorCategory.VALIDATION,
                    400,
                    false,
                    ExecutionState.NOT_STARTED,
                    "Unsupported or malformed contract_version.",
                ),
            )
        if (!contractVersion.isCompatibleWith(ContractVersion.CURRENT)) {
            return ParseResult.Fail(
                BridgeError(
                    ErrorCode.UNSUPPORTED_VERSION,
                    ErrorCategory.VALIDATION,
                    400,
                    false,
                    ExecutionState.NOT_STARTED,
                    "Incompatible contract_version '$contractVersion'.",
                ),
            )
        }

        val requestId = root.string("request_id")
        if (!REQUEST_ID.matches(requestId)) {
            return ParseResult.Fail(validation("request_id is malformed."))
        }

        val issuedAt = parseTimestamp(root.string("issued_at"))
            ?: return ParseResult.Fail(validation("issued_at must be RFC 3339 UTC (…Z)."))
        val expiresAt = parseTimestamp(root.string("expires_at"))
            ?: return ParseResult.Fail(validation("expires_at must be RFC 3339 UTC (…Z)."))
        if (expiresAt <= issuedAt) {
            return ParseResult.Fail(validation("expires_at must be after issued_at."))
        }

        val principalObj = root.objectValue("principal")
        val principalKeys = principalObj.keys().asSequence().toSet()
        if (principalKeys != setOf("id", "transport")) {
            return ParseResult.Fail(validation("principal must contain only id and transport."))
        }
        val principalId = principalObj.string("id")
        if (principalId.isBlank() || principalId.length > 128) {
            return ParseResult.Fail(validation("principal.id is invalid."))
        }
        val transport = when (principalObj.string("transport")) {
            "localhost" -> TransportKind.LOCALHOST
            "relay" -> TransportKind.RELAY
            else -> return ParseResult.Fail(validation("principal.transport is invalid."))
        }
        // Local transport only accepts localhost principals.
        if (transport != TransportKind.LOCALHOST) {
            return ParseResult.Fail(validation("Local transport requires principal.transport=localhost."))
        }

        if (root.string("operation") != pathOperation) {
            return ParseResult.Fail(validation("Path operation '$pathOperation' does not match the envelope operation."))
        }

        val arguments = parseArguments(operation, root.objectValue("arguments"))

        return ParseResult.Ok(
            RequestEnvelope(
                contractVersion = contractVersion,
                requestId = requestId,
                issuedAtMillis = issuedAt,
                expiresAtMillis = expiresAt,
                principal = Principal(principalId, transport),
                operation = operation,
                arguments = arguments,
            ),
        )
    }

    /** Serializes a [ResponseEnvelope]. Rejects SUCCEEDED+error (schema constraint). */
    fun toResponseJson(envelope: ResponseEnvelope): String {
        require(!(envelope.state == RequestState.SUCCEEDED && envelope.error != null)) {
            "SUCCEEDED response must not carry an error"
        }
        require(!(envelope.state == RequestState.SUCCEEDED && envelope.result == null)) {
            "SUCCEEDED response must carry a result"
        }

        val root = JSONObject()
        root.put("request_id", envelope.requestId)
        root.put("state", envelope.state.name)
        envelope.correlationId?.let { root.put("correlation_id", it) }
        envelope.result?.let { root.put("result", resultToJson(it)) }
        envelope.error?.let { root.put("error", errorToJson(it)) }
        return root.toString()
    }

    fun toAcceptedJson(requestId: String, state: RequestState): String =
        JSONObject()
            .put("request_id", requestId)
            .put("state", state.name)
            .toString()

    fun toStatusJson(requestId: String, state: RequestState, error: BridgeError? = null): String {
        val root = JSONObject()
            .put("request_id", requestId)
            .put("state", state.name)
        error?.let { root.put("error", errorToJson(it)) }
        return root.toString()
    }

    fun toHealthJson(): String = JSONObject().put("status", "ok").toString()

    fun toCapabilitiesJson(): String {
        val ops = JSONArray()
        ToolOperation.entries.forEach { ops.put(it.wireName) }
        return JSONObject()
            .put("contract_version", ContractVersion.CURRENT.toString())
            .put("operations", ops)
            .toString()
    }

    fun validationErrorJson(error: BridgeError): String =
        JSONObject().put("error", errorToJson(error)).toString()

    private fun parseArguments(operation: ToolOperation, obj: JSONObject): ToolArguments = when (operation) {
        ToolOperation.LIST_BRANCHES -> {
            obj.requireKeys(operation, setOf("repo"), setOf("page", "per_page"))
            ListBranchesArgs(
                repo = obj.repository(),
                page = obj.optionalInt("page", 1..Int.MAX_VALUE),
                perPage = obj.optionalInt("per_page", 1..100),
            )
        }
        ToolOperation.CREATE_BRANCH -> {
            obj.requireKeys(operation, setOf("repo", "base", "new_branch"))
            CreateBranchArgs(
                repo = obj.repository(),
                base = obj.branch("base"),
                newBranch = obj.branch("new_branch"),
            )
        }
        ToolOperation.READ_FILE -> {
            obj.requireKeys(operation, setOf("repo", "path", "ref"))
            ReadFileArgs(
                repo = obj.repository(),
                path = obj.repoPath(),
                ref = obj.checked("ref", ArgumentRules::isGitRef),
            )
        }
        ToolOperation.WRITE_FILE -> {
            obj.requireKeys(operation, setOf("repo", "path", "content", "branch", "message"))
            WriteFileArgs(
                repo = obj.repository(),
                path = obj.repoPath(),
                content = obj.bounded("content", 0, MAX_CONTENT_CHARS),
                branch = obj.branch("branch"),
                message = obj.bounded("message", 1, MAX_MESSAGE_CHARS),
            )
        }
        ToolOperation.DELETE_FILE -> {
            obj.requireKeys(operation, setOf("repo", "path", "branch", "message"))
            DeleteFileArgs(
                repo = obj.repository(),
                path = obj.repoPath(),
                branch = obj.branch("branch"),
                message = obj.bounded("message", 1, MAX_MESSAGE_CHARS),
            )
        }
        ToolOperation.CREATE_PULL_REQUEST -> {
            obj.requireKeys(operation, setOf("repo", "head", "base", "title"), setOf("body"))
            CreatePullRequestArgs(
                repo = obj.repository(),
                head = obj.checked("head", ArgumentRules::isPullRequestHead),
                base = obj.branch("base"),
                title = obj.bounded("title", 1, MAX_TITLE_CHARS),
                body = if (obj.has("body")) obj.bounded("body", 0, MAX_BODY_CHARS) else null,
            )
        }
    }

    private fun JSONObject.requireKeys(
        operation: ToolOperation,
        required: Set<String>,
        optional: Set<String> = emptySet(),
    ) {
        val keys = keys().asSequence().toSet()
        if (!keys.containsAll(required) || keys.any { it !in required && it !in optional }) {
            invalid("arguments have missing or unknown fields for operation '${operation.wireName}'.")
        }
    }

    /** `get` and a type test, because `getString` converts other types on Android. */
    private fun JSONObject.string(key: String): String =
        opt(key) as? String ?: invalid("$key must be a string.")

    private fun JSONObject.objectValue(key: String): JSONObject =
        opt(key) as? JSONObject ?: invalid("$key must be an object.")

    private fun JSONObject.optionalInt(key: String, range: IntRange): Int? {
        if (!has(key)) return null
        // Only an integer literal that fits an Int: no strings, fractions or truncation.
        val value = opt(key) as? Int
        if (value == null || value !in range) invalid("$key is not an integer in range.")
        return value
    }

    private fun JSONObject.checked(key: String, rule: (String) -> Boolean): String {
        val value = string(key)
        if (!rule(value)) invalid("$key is invalid.")
        return value
    }

    private fun JSONObject.bounded(key: String, min: Int, max: Int): String =
        checked(key) { ArgumentRules.hasLength(it, min, max) }

    private fun JSONObject.repository(): String = checked("repo", ArgumentRules::isRepository)

    private fun JSONObject.branch(key: String): String = checked(key, ArgumentRules::isBranchName)

    private fun JSONObject.repoPath(): String = checked("path", ArgumentRules::isRepoPath)

    /** Names a few client-supplied keys without letting them outgrow the error message bound. */
    private fun describe(keys: Set<String>): String =
        keys.sorted().take(MAX_NAMED_KEYS).joinToString { it.take(MAX_NAMED_KEY_CHARS) }

    private fun invalid(reason: String): Nothing = throw InvalidField(reason)

    private class InvalidField(val reason: String) : Exception(reason)

    private fun resultToJson(result: ToolResult): JSONObject = when (result) {
        is ToolResult.BranchList -> JSONObject()
            .put("branches", JSONArray(result.branches))
            .put("has_more", result.hasMore)
        is ToolResult.BranchCreated -> JSONObject()
            .put("ref", result.ref)
            .put("sha", result.sha)
        is ToolResult.FileContent -> JSONObject()
            .put("path", result.path)
            .put("ref", result.ref)
            .put("sha", result.sha)
            .put("content", result.content)
        is ToolResult.FileWritten -> JSONObject()
            .put("path", result.path)
            .put("commit_sha", result.commitSha)
        is ToolResult.FileDeleted -> JSONObject()
            .put("path", result.path)
            .put("commit_sha", result.commitSha)
        is ToolResult.PullRequestCreated -> JSONObject()
            .put("number", result.number)
            .put("url", result.url)
            .put("already_existed", result.alreadyExisted)
            .also { if (result.note != null) it.put("note", result.note) }
    }

    private fun errorToJson(error: BridgeError): JSONObject {
        val o = JSONObject()
            .put("code", error.code.name)
            .put("category", error.category.name)
            .put("retryable", error.retryable)
            .put("execution_state", error.executionState.name)
            .put("message", error.message)
        error.httpStatus?.let { o.put("http_status", it) }
        error.correlationId?.let { o.put("correlation_id", it) }
        return o
    }

    private fun parseTimestamp(text: String): Long? {
        if (!TIMESTAMP.matches(text)) return null
        return try {
            Instant.parse(text).toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun validation(message: String) = BridgeError(
        ErrorCode.VALIDATION_FAILED,
        ErrorCategory.VALIDATION,
        400,
        false,
        ExecutionState.NOT_STARTED,
        message,
    )

    private companion object {
        val REQUIRED_ENVELOPE_KEYS = setOf(
            "contract_version", "request_id", "issued_at", "expires_at",
            "principal", "operation", "arguments",
        )
        val ALLOWED_ENVELOPE_KEYS = REQUIRED_ENVELOPE_KEYS
        val JSON_CONTENT_TYPE = Regex("^application/json(\\s*;\\s*charset=utf-8)?$", RegexOption.IGNORE_CASE)
        const val MAX_CONTENT_CHARS = 2_097_152
        const val MAX_MESSAGE_CHARS = 2_048
        const val MAX_TITLE_CHARS = 256
        const val MAX_BODY_CHARS = 65_536
        const val MAX_NAMED_KEYS = 5
        const val MAX_NAMED_KEY_CHARS = 64
        val REQUEST_ID = Regex("^[A-Za-z0-9._:-]{8,128}$")
        val TIMESTAMP = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]+)?Z$")
    }
}
