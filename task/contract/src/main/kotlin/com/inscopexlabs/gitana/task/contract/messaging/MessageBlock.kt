package com.inscopexlabs.gitana.task.contract.messaging

/**
 * The text form of the shared format, for agents that reply by paste (plan revision 2,
 * section 5.2). A block is found inside whatever surrounds it in a chat answer.
 */
object MessageBlock {

    private const val END = "--- END GITANA MESSAGES v1 ---"
    private const val DELIVERY_BEGIN = "--- BEGIN GITANA DELIVERY v1 ---"
    private val BEGIN = Regex("^--- BEGIN GITANA MESSAGES v1 (\\S+) ---$")

    sealed class Parsed {
        data class Ok(val taskId: String, val request: MessageBatchRequest) : Parsed()

        /** [taskId] is null when no header could be read. */
        data class Fail(val taskId: String?, val error: MessageError) : Parsed()
    }

    fun beginLine(taskId: String): String = "--- BEGIN GITANA MESSAGES v1 $taskId ---"

    const val END_LINE: String = END

    /**
     * True when [text] carries a message block. A delivery envelope or a diff that merely
     * quotes a block is not one, so delivery intake is unchanged.
     */
    fun isMessageBlock(text: String): Boolean {
        val lines = text.lines().map { it.trimEnd() }
        val isDelivery = lines.any {
            it == DELIVERY_BEGIN || it.startsWith("diff --git ") || it.startsWith("@@ ")
        }
        return !isDelivery && lines.any { BEGIN.matches(it) }
    }

    /** The task named in the header, or null when [text] carries no block. */
    fun taskIdOf(text: String): String? =
        if (!isMessageBlock(text)) {
            null
        } else {
            text.lines().firstNotNullOfOrNull { BEGIN.matchEntire(it.trimEnd())?.groupValues?.get(1) }
        }

    fun parse(text: String): Parsed {
        val taskId = taskIdOf(text)
            ?: return Parsed.Fail(null, invalid("No message block was found."))
        val lines = text.lines().map { it.trimEnd() }
        val start = lines.indexOfFirst { BEGIN.matches(it) }
        val rest = lines.drop(start + 1)
        val end = rest.indexOf(END)
        if (end < 0) {
            return Parsed.Fail(taskId, invalid("The block has no end line."))
        }
        // Chat answers often wrap the JSON in a code fence.
        val json = rest.take(end).filterNot { it.trimStart().startsWith("```") }.joinToString("\n")
        return when (val result = MessageValidator.parseAndValidate(json)) {
            is ValidationResult.Ok -> Parsed.Ok(taskId, result.request)
            is ValidationResult.Fail -> Parsed.Fail(taskId, result.error)
        }
    }

    fun replies(taskId: String, replies: List<MessageReply>): String {
        val items = replies.joinToString(",") { reply ->
            val answer = reply.answer?.let { ",\"answer\":" + quote(it) }.orEmpty()
            "{\"ref\":" + quote(reply.ref) + ",\"status\":" + quote(reply.status.toWire()) + answer + "}"
        }
        return wrap(taskId, "{\"v\":1,\"replies\":[$items]}")
    }

    fun error(taskId: String, error: MessageError): String {
        val ref = error.ref?.let { ",\"ref\":" + quote(it) }.orEmpty()
        return wrap(
            taskId,
            "{\"v\":1,\"error\":{\"code\":" + quote(error.code) + ref +
                ",\"message\":" + quote(error.message) + "}}",
        )
    }

    private fun wrap(taskId: String, json: String): String =
        "--- BEGIN GITANA REPLIES v1 $taskId ---\n$json\n--- END GITANA REPLIES v1 ---"

    private fun quote(value: String): String = buildString {
        append('"')
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) {
                    append("\\u").append(c.code.toString(16).padStart(4, '0'))
                } else {
                    append(c)
                }
            }
        }
        append('"')
    }

    private fun invalid(message: String) = MessageError("VALIDATION_FAILED", message)
}
