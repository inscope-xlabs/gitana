package com.inscopexlabs.gitana.gitbridge.core.ports

import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.core.application.RequestLifecycle
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
 * Runs one storage operation as an indivisible step with respect to coroutine cancellation.
 *
 * A caller that is already cancelled never starts [block]. Once started, [block] finishes and its
 * result is returned, so a caller never loses the answer to a write that was committed. The
 * cancellation is then observed at the caller's next suspension point.
 */
suspend fun <T> atomicStorageStep(block: suspend () -> T): T {
    currentCoroutineContext().ensureActive()
    return withContext(NonCancellable) { block() }
}

/**
 * Core-facing persistence contract for bounded request lifecycle metadata.
 *
 * Implementations live outside `bridge:core` (e.g., Room in `bridge:storage`)
 * and must fail closed on storage or record corruption errors.
 *
 * Standard 1 – Stage 1: insert / find / CAS / prune / cancelOwnedInStates.
 * Standard 1 – Stage 2: single port; Room implementation bound in BridgeGraph;
 *                       InMemory for pure-JVM tests.
 * Standard 1 – Stage 3: fail-closed on corruption; owner-scoped cancellation;
 *                       terminal-only prune; illegal lifecycle edges rejected.
 *
 * Standard 2 – Stage 4: every operation suspends, so an implementation can move storage work off
 *                       the caller's thread; each is atomic under cancellation (see
 *                       [atomicStorageStep]). No implementation owns a coroutine scope.
 * Standard 2 – Stage 5: both implementations are held to one behaviour by a shared contract test
 *                       (`RequestStoreContractB11Test`).
 */
interface RequestStorePort {
    /** Atomically inserts [record] if absent; returns `false` if [record.requestId] already exists. */
    suspend fun insert(record: RequestRecord): Boolean

    /** Returns the persisted [RequestRecord] for [requestId], or `null` if absent. */
    suspend fun find(requestId: String): RequestRecord?

    /**
     * Atomically transitions [requestId] from [expectedState] to [nextState] only if
     * the persisted state currently equals [expectedState] and [RequestLifecycle.canTransition]
     * permits the edge. Returns `false` on missing record, stale expected state, or illegal edge.
     */
    suspend fun compareAndSetState(
        requestId: String,
        expectedState: RequestState,
        nextState: RequestState,
        atMillis: Long,
        completedAtMillis: Long? = null,
        terminalError: BridgeError? = null,
    ): Boolean

    /**
     * Moves [requestId] to [state], keeping its recorded error. Does nothing for an unknown ID.
     *
     * @throws RequestStorageException if the lifecycle does not permit the edge.
     */
    suspend fun updateState(requestId: String, state: RequestState, atMillis: Long)

    /**
     * Deletes only terminal records whose [RequestRecord.updatedAtMillis] is at or before
     * [olderThanMillis], preserving all active and unreconciled records (`RECEIVED`,
     * `AUTHORIZED`, `AWAITING_APPROVAL`, `EXECUTING`, `OUTCOME_UNKNOWN`, `RECONCILING`,
     * `MANUAL_REVIEW`). Returns the count of deleted records.
     */
    suspend fun pruneExpiredTerminalRecords(olderThanMillis: Long): Int

    /**
     * Atomically transitions every record owned by [owner] whose current state is in [states]
     * to [RequestState.CANCELLED] at [atMillis] (with `completedAtMillis = atMillis` and
     * `terminalError = null`) when [RequestLifecycle.canTransition] permits it, and returns
     * the transitioned [RequestRecord]s.
     */
    suspend fun cancelOwnedInStates(
        owner: String,
        states: Set<RequestState>,
        atMillis: Long,
    ): List<RequestRecord>
}

/**
 * Process-memory [RequestStorePort] implementation for unit tests and non-Android harnesses.
 */
class InMemoryRequestStore : RequestStorePort {
    private val records = ConcurrentHashMap<String, RequestRecord>()
    private val lock = Any()

    override suspend fun insert(record: RequestRecord): Boolean = atomicStorageStep {
        synchronized(lock) {
            if (record.requestId.isBlank()) {
                throw RequestStorageException("requestId must not be blank")
            }
            if (records.containsKey(record.requestId)) {
                false
            } else {
                records[record.requestId] = record
                true
            }
        }
    }

    override suspend fun find(requestId: String): RequestRecord? = atomicStorageStep { records[requestId] }

    override suspend fun compareAndSetState(
        requestId: String,
        expectedState: RequestState,
        nextState: RequestState,
        atMillis: Long,
        completedAtMillis: Long?,
        terminalError: BridgeError?,
    ): Boolean = atomicStorageStep {
        synchronized(lock) {
            val current = records[requestId] ?: return@synchronized false
            if (current.state != expectedState) return@synchronized false
            if (!RequestLifecycle.canTransition(expectedState, nextState)) return@synchronized false
            records[requestId] = current.copy(
                state = nextState,
                updatedAtMillis = atMillis,
                completedAtMillis = completedAtMillis ?: current.completedAtMillis,
                terminalError = terminalError,
            )
            true
        }
    }

    override suspend fun updateState(requestId: String, state: RequestState, atMillis: Long) = atomicStorageStep {
        synchronized(lock) {
            val current = records[requestId] ?: return@synchronized
            if (current.state != state && !RequestLifecycle.canTransition(current.state, state)) {
                throw RequestStorageException("Illegal state transition ${current.state} -> $state")
            }
            records[requestId] = current.copy(
                state = state,
                updatedAtMillis = atMillis,
                completedAtMillis = if (state.terminal) atMillis else current.completedAtMillis,
            )
        }
    }

    override suspend fun pruneExpiredTerminalRecords(olderThanMillis: Long): Int = atomicStorageStep {
        synchronized(lock) {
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

    override suspend fun cancelOwnedInStates(
        owner: String,
        states: Set<RequestState>,
        atMillis: Long,
    ): List<RequestRecord> = atomicStorageStep {
        synchronized(lock) {
            if (owner.isBlank() || states.isEmpty()) return@synchronized emptyList()
            val cancelled = mutableListOf<RequestRecord>()
            for (entry in records.entries) {
                val current = entry.value
                if (current.owner == owner &&
                    current.state in states &&
                    RequestLifecycle.canTransition(current.state, RequestState.CANCELLED)
                ) {
                    val updated = current.copy(
                        state = RequestState.CANCELLED,
                        updatedAtMillis = atMillis,
                        completedAtMillis = atMillis,
                        terminalError = null,
                    )
                    entry.setValue(updated)
                    cancelled += updated
                }
            }
            cancelled
        }
    }
}
