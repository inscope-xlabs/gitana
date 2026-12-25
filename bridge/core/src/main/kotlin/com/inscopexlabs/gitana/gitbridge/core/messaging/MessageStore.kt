package com.inscopexlabs.gitana.gitbridge.core.messaging

/**
 * Keeps the messages that must survive an app restart. Implementations hold message text,
 * so they must write only to app-private storage and never log it.
 */
interface MessageStore {
    fun load(): List<MessageService.StoredMessage>

    /** Replaces everything stored with [messages]. */
    fun save(messages: List<MessageService.StoredMessage>)

    object None : MessageStore {
        override fun load(): List<MessageService.StoredMessage> = emptyList()
        override fun save(messages: List<MessageService.StoredMessage>) = Unit
    }
}
