package com.inscopexlabs.gitana.gitbridge.core.messaging

/**
 * Agent-to-operator message kinds for the messaging service (Milestone 1).
 * Kept separate from [com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation]
 * so messaging does not touch policy, approval, audit or relay tool paths.
 */
enum class MessageKind {
    NOTICE,
    DECISION,
    QUESTION,
    ;

    companion object {
        fun fromWire(value: String): MessageKind? = when (value.lowercase()) {
            "notice" -> NOTICE
            "decision" -> DECISION
            "question" -> QUESTION
            else -> null
        }
    }

    fun toWire(): String = name.lowercase()
}

/** Lifecycle of a message after it is accepted. */
enum class MessageStatus {
    PENDING,
    ANSWERED,
    DISMISSED,
    EXPIRED,
    DELIVERED,
    ;

    fun toWire(): String = name.lowercase()
}

/** Severity for notice messages. */
enum class MessageSeverity {
    INFO,
    WARNING,
    ERROR,
    ;

    companion object {
        fun fromWire(value: String): MessageSeverity? = when (value.lowercase()) {
            "info" -> INFO
            "warning" -> WARNING
            "error" -> ERROR
            else -> null
        }
    }

    fun toWire(): String = name.lowercase()
}

/**
 * In-memory record of one agent message. Never logged with [text] or [answer].
 *
 * @property owner the session principal that posted the message; only that owner may read it.
 * @property actionToken one-time random token bound into notification actions; receiver must match both id and token.
 */
data class AgentMessage(
    val id: String,
    val owner: String,
    val kind: MessageKind,
    val text: String,
    val severity: MessageSeverity? = null,
    val choices: List<String> = emptyList(),
    val status: MessageStatus,
    val answer: String? = null,
    val createdAtMillis: Long,
    val expiresAtMillis: Long,
    val actionToken: String,
    val notificationId: Int? = null,
)

/** Result of attempting to create a message. */
sealed class CreateMessageResult {
    data class Ok(val message: AgentMessage) : CreateMessageResult()
    data class Rejected(val code: String, val message: String) : CreateMessageResult()
}

/** Result of reading or answering a message. */
sealed class MessageLookupResult {
    data class Ok(val message: AgentMessage) : MessageLookupResult()
    data object NotFound : MessageLookupResult()
}
