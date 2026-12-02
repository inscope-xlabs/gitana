package com.inscopexlabs.gitana.gitbridge.core.ports

import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.core.application.RequestLifecycle
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Bounded request lifecycle metadata (`RTB-07`, `RTB-D26`, spec 8.3).
 *
 * Explicitly excludes tool input, file contents, response bodies, credentials,
 * and stored operation results.
 */
data class RequestRecord(
    val requestId: String,
    val fingerprint: String = "",
    val state: RequestState,
    val operation: String? = null,
    val repo: String? = null,
    val targetPath: String? = null,
    val branch: String? = null,
    val owner: String? = null,
    val createdAtMillis: Long,
    val updatedAtMillis: Long = createdAtMillis,
    val completedAtMillis: Long? = null,
    val terminalError: BridgeError? = null,
) {
    val createdAt: Instant get() = Instant.ofEpochMilli(createdAtMillis)
    val completedAt: Instant? get() = completedAtMillis?.let(Instant::ofEpochMilli)
}

/** Raised when durable request storage is unavailable or detects a corrupt record. */
class RequestStorageException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Core-facing persistence contract for bounded request lifecycle metadata.
 *
 * Implementations live outside `bridge:core` (e.g., Room in `bridge:storage`)
 * and must fail closed on storage or record corruption errors.
 */
interface RequestStorePort {
    /** Atomically inserts [record] if absent; returns `false` if [record.requestId] already exists. */
    fun insert(record: RequestRecord): Boolean

    /** Returns the persisted [RequestRecord] for [requestId], or `null` if absent. */
    fun find(requestId: String): RequestRecord?

    /**
     * Atomically transitions [requestId] from [expectedState] to [nextState] only if
     * the persisted state currently equals [expectedState] and [RequestLifecycle.canTransition]
     * permits the edge. Returns `false` on missing record, stale expected state, or illegal edge.
     */
    fun compareAndSetState(
        requestId: String,
        expectedState: RequestState,
        nextState: RequestState,
        atMillis: Long,
        completedAtMillis: Long? = null,
        terminalError: BridgeError? = null,
    ): Boolean

    /** Updates state directly when a legal transition from the current state is required. */
    fun updateState(requestId: String, state: RequestState, atMillis: Long)

    /**
     * Deletes only terminal records whose [RequestRecord.updatedAtMillis] is at or before
     * [olderThanMillis], preserving all active and unreconciled records (`RECEIVED`,
     * `AUTHORIZED`, `AWAITING_APPROVAL`, `EXECUTING`, `OUTCOME_UNKNOWN`, `RECONCILING`,
     * `MANUAL_REVIEW`). Returns the count of deleted records.
     */
    fun pruneExpiredTerminalRecords(olderThanMillis: Long): Int
}

/**
 * Process-memory [RequestStorePort] implementation for unit tests and non-Android harnesses.
 */
class InMemoryRequestStore : RequestStorePort {
    private val records = ConcurrentHashMap<String, RequestRecord>()
    private val lock = Any()

    override fun insert(record: RequestRecord): Boolean = synchronized(lock) {
        if (records.containsKey(record.requestId)) {
            false
        } else {
            records[record.requestId] = record
            true
        }
    }

    override fun find(requestId: String): RequestRecord? = records[requestId]

    override fun compareAndSetState(
        requestId: String,
        expectedState: RequestState,
        nextState: RequestState,
        atMillis: Long,
        completedAtMillis: Long?,
        terminalError: BridgeError?,
    ): Boolean = synchronized(lock) {
        val current = records[requestId] ?: return false
        if (current.state != expectedState) return false
        if (!RequestLifecycle.canTransition(expectedState, nextState)) return false
        records[requestId] = current.copy(
            state = nextState,
            updatedAtMillis = atMillis,
            completedAtMillis = completedAtMillis ?: current.completedAtMillis,
            terminalError = terminalError ?: current.terminalError,
        )
        true
    }

    override fun updateState(requestId: String, state: RequestState, atMillis: Long) {
        synchronized(lock) {
            val current = records[requestId] ?: return
            records[requestId] = current.copy(
                state = state,
                updatedAtMillis = atMillis,
                completedAtMillis = if (state.terminal) atMillis else current.completedAtMillis,
            )
        }
    }

    override fun pruneExpiredTerminalRecords(olderThanMillis: Long): Int = synchronized(lock) {
        var removed = 0
        val iterator = records.entries.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next().value
            if (record.state.terminal && record.updatedAtMillis <= olderThanMillis) {
                iterator.remove()
                removed++
            }
        }
        removed
    }
}
