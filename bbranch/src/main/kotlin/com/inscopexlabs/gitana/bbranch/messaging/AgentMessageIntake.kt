package com.inscopexlabs.gitana.bbranch.messaging

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.inscopexlabs.gitana.task.contract.messaging.MessageBlock
import com.inscopexlabs.gitana.task.contract.messaging.MessageError

/**
 * Takes pasted or shared text for one task. Pasting by the operator is the authorisation.
 */
class AgentMessageIntake(
    val port: AgentMessagePort,
    val taskId: String,
) {
    /** The last refusal, or null. */
    var error by mutableStateOf<MessageError?>(null)
        private set

    /** Returns false when [text] is not a message block, so the caller handles it as usual. */
    fun offer(text: String?): Boolean {
        if (text == null || !MessageBlock.isMessageBlock(text)) return false
        error = when (val parsed = MessageBlock.parse(text)) {
            is MessageBlock.Parsed.Fail -> parsed.error
            is MessageBlock.Parsed.Ok ->
                if (parsed.taskId != taskId) {
                    MessageError(
                        "VALIDATION_FAILED",
                        "Unknown task_id " + parsed.taskId + "; this task is " + taskId + ".",
                    )
                } else {
                    port.submit(taskId, parsed.request)
                }
        }
        return true
    }
}
