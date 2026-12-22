package com.inscopexlabs.gitana.bbranch.ledger

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.data.database.AuditLedgerDao
import com.inscopexlabs.gitana.bbranch.data.database.AuditLedgerEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEventDao
import com.inscopexlabs.gitana.bbranch.data.database.TaskEventEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The Room-backed [AuditLedger].
 *
 * Chained entries live in the `audit_ledger` table (schema v3). That table has no foreign key, so
 * its rows outlive their task and may belong to a subject that is not a task yet, such as a
 * wizard draft. Database triggers refuse `UPDATE` and `DELETE` on it.
 *
 * The operation events that the journal writes to `task_events` are shown beside the chained
 * entries, as entries without a hash, when [events] is given. Rows of kind [LEGACY_LEDGER_KIND]
 * in `task_events` are the proof-of-concept entries that the v2 to v3 migration copied; they are
 * ignored here, because the copies are in `audit_ledger`.
 *
 * The numbers of the entries ([AuditEntry.sequence]) are the 1-based positions in the merged,
 * time-ordered list, so the two sources never collide.
 *
 * Limits that remain: the chain is per subject and detects edits and removal of middle entries,
 * not removal of the newest entries; the append lock is per instance, so use one instance for the
 * whole application.
 */
class RoomAuditLedger(
    private val ledger: AuditLedgerDao,
    private val events: TaskEventDao? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val database: RoomDatabase? = null,
    private val extraSecretsProvider: () -> Collection<String> = { emptyList() },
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
            val write: suspend () -> Long = {
                appendStrict(
                    ledger = ledger,
                    subjectId = taskId,
                    recordedAtMillis = clock(),
                    category = category,
                    event = event,
                    actor = actor,
                    summary = summary,
                    detail = detail,
                    explicitSecrets = extraSecretsProvider(),
                )
            }
            if (database != null) database.withTransaction { write() } else write()
        }.isSuccess
    }

    override suspend fun verify(taskId: String): LedgerVerification {
        val chained = ledger.listBySubject(taskId).sortedBy { it.ledgerSeq }.map { it.toEntry() }
        val unchainedCount = events?.listByTask(taskId).orEmpty().count { it.kind != LEGACY_LEDGER_KIND }
        return verifyChain(chained).copy(unchained = unchainedCount)
    }

    override suspend fun entries(taskId: String): List<AuditEntry> {
        val chained = ledger.listBySubject(taskId).map { row ->
            Sourced(order = 1, id = row.ledgerSeq, at = row.recordedAtMillis, entry = row.toEntry())
        }
        val journal = events?.listByTask(taskId).orEmpty()
            .filter { it.kind != LEGACY_LEDGER_KIND }
            .map { row -> Sourced(order = 0, id = row.eventId, at = row.recordedAtMillis, entry = row.toEntry()) }
        return (journal + chained)
            .sortedWith(compareBy({ it.at }, { it.order }, { it.id }))
            .mapIndexed { index, sourced -> sourced.entry.copy(sequence = index + 1L) }
    }

    private class Sourced(val order: Int, val id: Long, val at: Long, val entry: AuditEntry)

    private fun AuditLedgerEntity.toEntry() = AuditEntry(
        sequence = ledgerSeq,
        taskId = subjectId,
        recordedAtMillis = recordedAtMillis,
        category = LedgerCategory.fromWire(category),
        event = event,
        actor = actor,
        summary = summary,
        detail = detail,
        prevHash = prevHash,
        hash = hash,
    )

    /** A row of the journal, shown but not part of the chain. */
    private fun TaskEventEntity.toEntry(): AuditEntry {
        val payload = runCatching { Json.parse(payloadJson).asObject() }.getOrNull()
        val operationId = payload?.string("operationId")
        return AuditEntry(
            sequence = eventId,
            taskId = taskId,
            recordedAtMillis = recordedAtMillis,
            category = if (kind.startsWith("operation_")) LedgerCategory.PROCESS else LedgerCategory.SYSTEM,
            event = kind,
            actor = AuditEntry.ACTOR_SYSTEM,
            summary = kind.replace('_', ' ') + (operationId?.let { ": $it" } ?: ""),
            detail = payload?.string("detail"),
        )
    }

    companion object {
        /** The `task_events.kind` that the proof of concept used for its chained entries. */
        const val LEGACY_LEDGER_KIND: String = "ledger"

        /**
         * Appends one hash-chained, redacted row directly inside the caller's active Room
         * transaction. Unlike [record], exceptions propagate so the surrounding transaction rolls
         * back state, event, and ledger together (LIF-6, closeout Q14 A).
         */
        suspend fun appendStrict(
            ledger: AuditLedgerDao,
            subjectId: String,
            recordedAtMillis: Long,
            category: LedgerCategory,
            event: String,
            actor: String,
            summary: String,
            detail: String? = null,
            explicitSecrets: Collection<String> = emptyList(),
        ): Long {
            val safeSummary = LedgerRedactor.redact(summary, explicitSecrets)
            val safeDetail = LedgerRedactor.redactOrNull(detail, explicitSecrets)
            val prev = ledger.lastHash(subjectId)
            val hash = entryHash(
                prevHash = prev,
                taskId = subjectId,
                recordedAtMillis = recordedAtMillis,
                category = category,
                event = event,
                actor = actor,
                summary = safeSummary,
                detail = safeDetail,
            )
            return ledger.insert(
                AuditLedgerEntity(
                    subjectId = subjectId,
                    recordedAtMillis = recordedAtMillis,
                    category = category.wireName,
                    event = event,
                    actor = actor,
                    summary = safeSummary,
                    detail = safeDetail,
                    prevHash = prev,
                    hash = hash,
                ),
            )
        }
    }
}
