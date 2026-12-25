package com.inscopexlabs.gitana.gitbridge.messaging

import com.inscopexlabs.gitana.bbranch.messaging.AgentMessagePort
import com.inscopexlabs.gitana.bbranch.messaging.AgentMessageView
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageService
import com.inscopexlabs.gitana.task.contract.messaging.MessageBatchRequest
import com.inscopexlabs.gitana.task.contract.messaging.MessageError
import kotlinx.coroutines.flow.StateFlow

/** Build Branch messages on the shared service. The owner is the task. */
class ServiceAgentMessagePort(private val service: MessageService) : AgentMessagePort {

    override val changes: StateFlow<Long> get() = service.changes

    override fun submit(taskId: String, request: MessageBatchRequest): MessageError? {
        val result = service.createBatch(
            owner = owner(taskId),
            request = request,
            persistent = true,
            lifetimeMillis = LIFETIME_MILLIS,
        )
        return (result as? MessageService.BatchResult.Rejected)?.error
    }

    override fun messages(taskId: String): List<AgentMessageView> =
        service.messagesFor(owner(taskId)).map {
            AgentMessageView(it.ref, it.code, it.text, it.choices, it.status, it.answer)
        }

    override fun answer(taskId: String, ref: String, answer: String): Boolean =
        service.answerByRef(owner(taskId), ref, answer)

    override fun dismiss(taskId: String, ref: String) = service.dismissByRef(owner(taskId), ref)

    private fun owner(taskId: String) = "task:$taskId"

    private companion object {
        const val LIFETIME_MILLIS = 24L * 60 * 60 * 1000
    }
}
