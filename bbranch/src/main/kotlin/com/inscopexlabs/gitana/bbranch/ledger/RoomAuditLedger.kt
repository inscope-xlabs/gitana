package com.inscopexlabs.gitana.bbranch.ledger

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.data.database.TaskEventDao
import com.inscopexlabs.gitana.bbranch.data.database.TaskEventEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The Room-backed [AuditLedger] (proof of concept).
 *
 * It stores its entries in the existing `task_events` table, so it needs no schema change.
 * Entries of kind [LEDGER_KIND] are chained ledger entries. Every other row of the table,
 * such as the operation events of the journal, is shown as an unchained entry, so the ledger
 * already covers the provisioning operations.
 *
 * Known limits of this proof of concept, to be settled in the upgrade:
 * - `task_events` rows are removed with their task (`ON DELETE CASCADE`), so a deleted task
 *   loses its ledger. A durable audit trail needs its own table without that cascade.
 * - Reading the last hash lists the task's rows, which is fine for a few hundred entries only.
 * - The chain is per task and detects edits, not a deletion of the newest entries.
 *
 * Use one instance for the whole application: the [Mutex] that orders the appends is per instance.
 */
class RoomAuditLedger(
    private val events: TaskEventDao,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : AuditLedger {

    private val mutex = Mutex()

    override suspend fun record(
        taskId: String,
        category: LedgerCategory,
        event: String,
        summary: String,
        actor: String,
        detail: String?,
    ): Boolean = mutex.withLock {
        runCatching {
            val prev = events.listByTask(taskId)
                .mapNotNull { toEntry(it) }
                .lastOrNull { it.chained }
                ?.hash
            val at = clock()
            val hash = entryHash(prev, taskId, at, category, event, actor, summary, detail)
            val payload = jsonObject(
                "v" to JsonValue.Text("1"),
                "category" to JsonValue.Text(category.wireName),
                "event" to JsonValue.Text(event),
                "actor" to JsonValue.Text(actor),
                "summary" to JsonValue.Text(summary),
                "detail" to (detail?.let { JsonValue.Text(it) } ?: JsonValue.Null),
                "prev_hash" to (prev?.let { JsonValue.Text(it) } ?: JsonValue.Null),
                "hash" to JsonValue.Text(hash),
            )
            events.insert(
                TaskEventEntity(
                    taskId = taskId,
                    kind = LEDGER_KIND,
                    payloadJson = Json.write(payload),
                    recordedAtMillis = at,
                ),
            )
        }.isSuccess
    }

    override suspend fun entries(taskId: String): List<AuditEntry> =
        events.listByTask(taskId).mapNotNull { toEntry(it) }

    private fun toEntry(row: TaskEventEntity): AuditEntry? {
        val payload = runCatching { Json.parse(row.payloadJson).asObject() }.getOrNull()
        if (row.kind == LEDGER_KIND) {
            payload ?: return null
            return AuditEntry(
                sequence = row.eventId,
                taskId = row.taskId,
                recordedAtMillis = row.recordedAtMillis,
                category = LedgerCategory.fromWire(payload.string("category")),
                event = payload.string("event") ?: row.kind,
                actor = payload.string("actor") ?: AuditEntry.ACTOR_SYSTEM,
                summary = payload.string("summary") ?: "",
                detail = payload.string("detail"),
                prevHash = payload.string("prev_hash"),
                hash = payload.string("hash"),
            )
        }
        // A row from before the ledger, or from another writer: shown, but not part of the chain.
        val category = if (row.kind.startsWith("operation_")) LedgerCategory.PROCESS else LedgerCategory.SYSTEM
        val operationId = payload?.string("operationId")
        return AuditEntry(
            sequence = row.eventId,
            taskId = row.taskId,
            recordedAtMillis = row.recordedAtMillis,
            category = category,
            event = row.kind,
            actor = AuditEntry.ACTOR_SYSTEM,
            summary = row.kind.replace('_', ' ') + (operationId?.let { ": $it" } ?: ""),
            detail = payload?.string("detail"),
        )
    }

    companion object {
        /** The `task_events.kind` of a chained ledger entry. */
        const val LEDGER_KIND: String = "ledger"
    }
}
