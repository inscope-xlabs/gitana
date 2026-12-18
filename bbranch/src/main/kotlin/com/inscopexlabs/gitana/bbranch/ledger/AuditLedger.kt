package com.inscopexlabs.gitana.bbranch.ledger

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The durable, task-based audit ledger of Build Branch.
 *
 * The ledger is append-only: there is no operation that changes or removes an entry.
 * Each entry carries the hash of the entry before it, so a change made outside the
 * ledger is found by [verify].
 *
 * A secret must never be passed to [record]. The ledger stores what it is given, and an
 * operator can copy and export it.
 */
interface AuditLedger {

    /**
     * Appends one entry to the ledger of [taskId].
     *
     * @return true when the entry was stored. The ledger never throws to the caller, because a
     * failing audit write must not stop the workflow it describes; the caller may show the failure.
     */
    suspend fun record(
        taskId: String,
        category: LedgerCategory,
        event: String,
        summary: String,
        actor: String = AuditEntry.ACTOR_SYSTEM,
        detail: String? = null,
    ): Boolean

    /** Every entry of [taskId], oldest first. */
    suspend fun entries(taskId: String): List<AuditEntry>

    /** Checks the hash chain of [taskId]. */
    suspend fun verify(taskId: String): LedgerVerification = verifyChain(entries(taskId))
}

/** A ledger that records nothing. It is the default where no ledger is wired in. */
object NoOpAuditLedger : AuditLedger {
    override suspend fun record(
        taskId: String,
        category: LedgerCategory,
        event: String,
        summary: String,
        actor: String,
        detail: String?,
    ): Boolean = false

    override suspend fun entries(taskId: String): List<AuditEntry> = emptyList()
}

/** A ledger that keeps its entries in memory, for tests and previews. It is not durable. */
class InMemoryAuditLedger(
    private val clock: () -> Long = { System.currentTimeMillis() },
) : AuditLedger {

    private val mutex = Mutex()
    private val rows = mutableListOf<AuditEntry>()
    private var nextSequence = 1L

    override suspend fun record(
        taskId: String,
        category: LedgerCategory,
        event: String,
        summary: String,
        actor: String,
        detail: String?,
    ): Boolean = mutex.withLock {
        val prev = rows.lastOrNull { it.taskId == taskId && it.chained }?.hash
        val at = clock()
        rows += AuditEntry(
            sequence = nextSequence++,
            taskId = taskId,
            recordedAtMillis = at,
            category = category,
            event = event,
            actor = actor,
            summary = summary,
            detail = detail,
            prevHash = prev,
            hash = entryHash(prev, taskId, at, category, event, actor, summary, detail),
        )
        true
    }

    override suspend fun entries(taskId: String): List<AuditEntry> =
        mutex.withLock { rows.filter { it.taskId == taskId } }
}

/**
 * The hash of an entry: SHA-256 over the canonical JSON of the previous hash and every field
 * that the entry states. The sequence is left out on purpose, because the store assigns it
 * after the hash is computed.
 */
internal fun entryHash(
    prevHash: String?,
    taskId: String,
    recordedAtMillis: Long,
    category: LedgerCategory,
    event: String,
    actor: String,
    summary: String,
    detail: String?,
): String {
    val canonical = Json.write(
        jsonObject(
            "prev_hash" to (prevHash?.let { JsonValue.Text(it) } ?: JsonValue.Null),
            "task_id" to JsonValue.Text(taskId),
            "at" to JsonValue.Num(recordedAtMillis.toString()),
            "category" to JsonValue.Text(category.wireName),
            "event" to JsonValue.Text(event),
            "actor" to JsonValue.Text(actor),
            "summary" to JsonValue.Text(summary),
            "detail" to (detail?.let { JsonValue.Text(it) } ?: JsonValue.Null),
        ),
    )
    return sha256Hex(canonical.toByteArray(Charsets.UTF_8))
}

/** Checks the links and the hashes of [entries], which must be one task's, oldest first. */
internal fun verifyChain(entries: List<AuditEntry>): LedgerVerification {
    var previous: String? = null
    var checked = 0
    var unchained = 0
    for (entry in entries) {
        if (!entry.chained) {
            unchained++
            continue
        }
        val expected = entryHash(
            entry.prevHash, entry.taskId, entry.recordedAtMillis,
            entry.category, entry.event, entry.actor, entry.summary, entry.detail,
        )
        if (entry.prevHash != previous || entry.hash != expected) {
            return LedgerVerification(checked, unchained, brokenAtSequence = entry.sequence)
        }
        previous = entry.hash
        checked++
    }
    return LedgerVerification(checked, unchained)
}
