package com.inscopexlabs.gitana.bbranch.messaging

import com.inscopexlabs.gitana.task.contract.messaging.MessageBatchRequest
import com.inscopexlabs.gitana.task.contract.messaging.MessageCode
import com.inscopexlabs.gitana.task.contract.messaging.MessageError
import com.inscopexlabs.gitana.task.contract.messaging.MessageStatus
import kotlinx.coroutines.flow.StateFlow

/** One message of a task, as the task screen shows it. */
data class AgentMessageView(
    val ref: String,
    val code: MessageCode,
    val text: String,
    val choices: List<String>,
    val status: MessageStatus,
    val answer: String?,
)

/**
 * The message service, as Build Branch needs it. The host application implements this, so the
 * module keeps no dependency on the bridge.
 */
interface AgentMessagePort {
    /** Changes whenever any message changes. */
    val changes: StateFlow<Long>

    /** Raises the messages for [taskId]. Returns null on success. */
    fun submit(taskId: String, request: MessageBatchRequest): MessageError?

    fun messages(taskId: String): List<AgentMessageView>

    fun answer(taskId: String, ref: String, answer: String): Boolean

    fun dismiss(taskId: String, ref: String)
}
