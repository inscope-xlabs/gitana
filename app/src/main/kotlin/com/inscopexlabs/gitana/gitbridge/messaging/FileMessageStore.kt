package com.inscopexlabs.gitana.gitbridge.messaging

import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageService
import com.inscopexlabs.gitana.gitbridge.core.messaging.MessageStore
import com.inscopexlabs.gitana.task.contract.messaging.MessageCode
import com.inscopexlabs.gitana.task.contract.messaging.MessageSeverity
import com.inscopexlabs.gitana.task.contract.messaging.MessageStatus
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent messages in one app-private file. The file is excluded from backup by its
 * directory. A damaged file reads as empty rather than stopping the app.
 */
class FileMessageStore(private val file: File) : MessageStore {

    override fun load(): List<MessageService.StoredMessage> = runCatching {
        if (!file.exists()) return emptyList()
        val items = JSONArray(file.readText())
        (0 until items.length()).map { read(items.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    override fun save(messages: List<MessageService.StoredMessage>) {
        runCatching {
            val temp = File(file.path + ".tmp")
            temp.writeText(JSONArray(messages.map(::write)).toString())
            if (!temp.renameTo(file)) {
                file.writeText(temp.readText())
                temp.delete()
            }
        }
    }

    private fun write(m: MessageService.StoredMessage) = JSONObject()
        .put("internalId", m.internalId)
        .put("owner", m.owner)
        .put("ref", m.ref)
        .put("code", m.code.name)
        .put("text", m.text)
        .put("severity", m.severity?.name ?: "")
        .put("choices", JSONArray(m.choices))
        .put("status", m.status.name)
        .put("answer", m.answer ?: JSONObject.NULL)
        .put("createdAt", m.createdAtMillis)
        .put("expiresAt", m.expiresAtMillis)
        .put("token", m.actionToken)
        .put("fingerprint", m.contentFingerprint)

    private fun read(o: JSONObject): MessageService.StoredMessage {
        val choices = o.getJSONArray("choices")
        val severity = o.getString("severity")
        return MessageService.StoredMessage(
            internalId = o.getString("internalId"),
            owner = o.getString("owner"),
            ref = o.getString("ref"),
            code = MessageCode.valueOf(o.getString("code")),
            text = o.getString("text"),
            severity = if (severity.isEmpty()) null else MessageSeverity.valueOf(severity),
            choices = (0 until choices.length()).map { choices.getString(it) },
            status = MessageStatus.valueOf(o.getString("status")),
            answer = if (o.isNull("answer")) null else o.getString("answer"),
            createdAtMillis = o.getLong("createdAt"),
            expiresAtMillis = o.getLong("expiresAt"),
            actionToken = o.getString("token"),
            contentFingerprint = o.getString("fingerprint"),
            notificationId = null,
            persistent = true,
        )
    }
}
