package com.inscopexlabs.gitana.task.contract.messaging

/**
 * Shared agent messaging format (plan revision 2, section 3).
 * Pure Kotlin: no Android, transport or bridge types.
 */

enum class MessageCode {
    NOTE,
    ASK,
    DECIDE,
    ;

    companion object {
        fun fromWire(value: String): MessageCode? = when (value) {
            "NOTE" -> NOTE
            "ASK" -> ASK
            "DECIDE" -> DECIDE
            else -> null
        }
    }

    fun toWire(): String = name
}

enum class MessageSeverity {
    INFO,
    WARNING,
    ERROR,
    ;

    companion object {
        fun fromWire(value: String): MessageSeverity? = when (value) {
            "info" -> INFO
            "warning" -> WARNING
            "error" -> ERROR
            else -> null
        }
    }

    fun toWire(): String = name.lowercase()
}

enum class MessageStatus {
    PENDING,
    ANSWERED,
    DISMISSED,
    EXPIRED,
    DELIVERED,
    ;

    fun toWire(): String = name.lowercase()
}

/** One message in a request batch. [ref] is chosen by the agent. */
data class IncomingMessage(
    val ref: String,
    val code: MessageCode,
    val text: String,
    val severity: MessageSeverity? = null,
    val choices: List<String> = emptyList(),
)

/** Validated request envelope. */
data class MessageBatchRequest(
    val version: Int,
    val messages: List<IncomingMessage>,
)

/** One reply entry. */
data class MessageReply(
    val ref: String,
    val status: MessageStatus,
    val answer: String? = null,
)

/** Successful response envelope. */
data class MessageBatchReply(
    val version: Int = 1,
    val replies: List<MessageReply>,
)

/** Error envelope. [ref] is set only when the error is about one message. */
data class MessageError(
    val code: String,
    val message: String,
    val ref: String? = null,
)

sealed class ValidationResult {
    data class Ok(val request: MessageBatchRequest) : ValidationResult()
    data class Fail(val error: MessageError) : ValidationResult()
}

object MessageFormat {
    const val VERSION = 1
    const val MAX_BATCH = 3
    const val MAX_TEXT = 500
    const val MAX_CHOICE = 20
    const val MAX_REPLY = 1_000
    const val MAX_REF = 12
    const val MAX_PENDING = 3
    const val MAX_PER_MINUTE = 6
    const val EXPIRY_MILLIS = 10 * 60 * 1_000L

    private val REF_PATTERN = Regex("^[A-Za-z0-9]{1,$MAX_REF}$")

    fun isValidRef(ref: String): Boolean = REF_PATTERN.matches(ref)
}
