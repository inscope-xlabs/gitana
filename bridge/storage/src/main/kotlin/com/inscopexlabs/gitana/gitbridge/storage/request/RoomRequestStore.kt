package com.inscopexlabs.gitana.gitbridge.storage.request

import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.core.application.RequestLifecycle
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorageException
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorePort
import com.inscopexlabs.gitana.gitbridge.core.ports.atomicStorageStep
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Room-backed durable store for bounded request lifecycle metadata (`RTB-07`, `RTB-D26`, spec 8.3).
 *
 * Implements the single authoritative core contract [RequestStorePort] over the Room
 * `request_records` table. Never stores tool inputs, file contents, response bodies,
 * credentials, or operation results, and fails closed on SQLite or corrupt-row errors.
 *
 * Standard 1 – Stage 1: insert / find / CAS / prune / cancelOwnedInStates happy paths over Room.
 * Standard 1 – Stage 2: single [RequestStorePort] implementation bound in BridgeGraph; competing
 *                       storage-module port removed; metadata-only schema.
 * Standard 1 – Stage 3: every read and write is wrapped so a storage failure or a corrupt
 *                       row raises [RequestStorageException] instead of a raw SQLite error;
 *                       blank request identifiers are refused; illegal lifecycle edges are
 *                       rejected; owner-scoped cancellation preserves foreign and terminal
 *                       records (`RoomRequestStoreTest`).
 *
 * Standard 2 – Stage 4: every transaction runs on [ioDispatcher], never the caller's thread, and
 *                       is atomic under cancellation ([atomicStorageStep]). The store launches no
 *                       coroutine and owns no scope.
 * Standard 2 – Stage 5: the database, DAO and dispatcher are constructor-injected
 *                       (`RoomRequestStoreStage4B11Test`, `RequestStoreContractB11Test`).
 */
class RoomRequestStore(
    private val database: BridgeDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val dao: RequestRecordDao = database.requestRecordDao(),
) : RequestStorePort {

    override suspend fun insert(record: RequestRecord): Boolean {
        if (record.requestId.isBlank()) {
            throw RequestStorageException("requestId must not be blank")
        }
        return inStorageTransaction("insert") {
            dao.insertIfAbsent(record.toEntity()) != -1L
        }
    }

    override suspend fun find(requestId: String): RequestRecord? {
        if (requestId.isBlank()) return null
        return inStorageTransaction("find") {
            dao.findById(requestId)?.toDomain()
        }
    }

    override suspend fun compareAndSetState(
        requestId: String,
        expectedState: RequestState,
        nextState: RequestState,
        atMillis: Long,
        completedAtMillis: Long?,
        terminalError: BridgeError?,
    ): Boolean {
        if (requestId.isBlank()) return false
        return inStorageTransaction("compareAndSetState") {
            val existing = dao.findById(requestId) ?: return@inStorageTransaction false
            val persistedState = decodeState(existing.state)
            if (persistedState != expectedState) {
                return@inStorageTransaction false
            }
            if (!RequestLifecycle.canTransition(expectedState, nextState)) {
                return@inStorageTransaction false
            }
            val effectiveCompletedAt = completedAtMillis ?: existing.completedAtMillis
            val sanitizedError = terminalError?.sanitizeForStorage()
            dao.compareAndSetStateRow(
                requestId = requestId,
                expectedState = expectedState.name,
                nextState = nextState.name,
                updatedAtMillis = atMillis,
                completedAtMillis = effectiveCompletedAt,
                terminalErrorCode = sanitizedError?.code?.name,
                terminalErrorCategory = sanitizedError?.category?.name,
                terminalErrorHttpStatus = sanitizedError?.httpStatus,
                terminalErrorRetryable = sanitizedError?.retryable,
                terminalErrorExecutionState = sanitizedError?.executionState?.name,
                terminalErrorMessage = sanitizedError?.message,
            ) == 1
        }
    }

    override suspend fun updateState(requestId: String, state: RequestState, atMillis: Long) {
        if (requestId.isBlank()) return
        inStorageTransaction("updateState") {
            val existing = dao.findById(requestId) ?: return@inStorageTransaction
            val currentState = decodeState(existing.state)
            if (currentState != state && !RequestLifecycle.canTransition(currentState, state)) {
                throw RequestStorageException("Illegal state transition $currentState -> $state")
            }
            dao.compareAndSetStateRow(
                requestId = requestId,
                expectedState = currentState.name,
                nextState = state.name,
                updatedAtMillis = atMillis,
                completedAtMillis = if (state.terminal) atMillis else existing.completedAtMillis,
                terminalErrorCode = existing.terminalErrorCode,
                terminalErrorCategory = existing.terminalErrorCategory,
                terminalErrorHttpStatus = existing.terminalErrorHttpStatus,
                terminalErrorRetryable = existing.terminalErrorRetryable,
                terminalErrorExecutionState = existing.terminalErrorExecutionState,
                terminalErrorMessage = existing.terminalErrorMessage,
            )
        }
    }

    override suspend fun pruneExpiredTerminalRecords(olderThanMillis: Long): Int =
        inStorageTransaction("pruneExpiredTerminalRecords") {
            dao.deleteExpiredTerminal(
                terminalStates = TERMINAL_STATE_NAMES,
                olderThanMillis = olderThanMillis,
            )
        }

    override suspend fun cancelOwnedInStates(
        owner: String,
        states: Set<RequestState>,
        atMillis: Long,
    ): List<RequestRecord> {
        if (owner.isBlank() || states.isEmpty()) return emptyList()
        val legalStates = states.filter { RequestLifecycle.canTransition(it, RequestState.CANCELLED) }
        if (legalStates.isEmpty()) return emptyList()
        return inStorageTransaction("cancelOwnedInStates") {
            val matching = dao.findByOwnerAndStates(owner, legalStates.map { it.name })
            val cancelled = mutableListOf<RequestRecord>()
            for (entity in matching) {
                val currentState = decodeState(entity.state)
                if (currentState !in legalStates || !RequestLifecycle.canTransition(currentState, RequestState.CANCELLED)) {
                    continue
                }
                val updatedRows = dao.compareAndSetStateRow(
                    requestId = entity.requestId,
                    expectedState = currentState.name,
                    nextState = RequestState.CANCELLED.name,
                    updatedAtMillis = atMillis,
                    completedAtMillis = atMillis,
                    terminalErrorCode = null,
                    terminalErrorCategory = null,
                    terminalErrorHttpStatus = null,
                    terminalErrorRetryable = null,
                    terminalErrorExecutionState = null,
                    terminalErrorMessage = null,
                )
                if (updatedRows == 1) {
                    cancelled += entity.toDomain().copy(
                        state = RequestState.CANCELLED,
                        updatedAtMillis = atMillis,
                        completedAtMillis = atMillis,
                        terminalError = null,
                    )
                }
            }
            cancelled
        }
    }

    private suspend fun <T> inStorageTransaction(operationName: String, block: () -> T): T =
        atomicStorageStep {
            withContext(ioDispatcher) {
                try {
                    database.runInTransaction<T> { block() }
                } catch (e: RequestStorageException) {
                    throw e
                } catch (e: Exception) {
                    throw RequestStorageException(
                        "Request storage $operationName failed: ${e.message ?: e::class.simpleName}",
                        e,
                    )
                }
            }
        }

    private fun RequestRecord.toEntity(): RequestRecordEntity {
        val sanitizedError = terminalError?.sanitizeForStorage()
        return RequestRecordEntity(
            requestId = requestId,
            fingerprint = fingerprint.take(MAX_METADATA_FIELD_LENGTH),
            state = state.name,
            operation = operation?.take(MAX_METADATA_FIELD_LENGTH),
            repo = repo?.take(MAX_METADATA_FIELD_LENGTH),
            targetPath = targetPath?.take(MAX_METADATA_FIELD_LENGTH),
            branch = branch?.take(MAX_METADATA_FIELD_LENGTH),
            owner = owner?.take(MAX_METADATA_FIELD_LENGTH),
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis,
            completedAtMillis = completedAtMillis,
            terminalErrorCode = sanitizedError?.code?.name,
            terminalErrorCategory = sanitizedError?.category?.name,
            terminalErrorHttpStatus = sanitizedError?.httpStatus,
            terminalErrorRetryable = sanitizedError?.retryable,
            terminalErrorExecutionState = sanitizedError?.executionState?.name,
            terminalErrorMessage = sanitizedError?.message,
        )
    }

    private fun RequestRecordEntity.toDomain(): RequestRecord = RequestRecord(
        requestId = requestId,
        fingerprint = fingerprint,
        state = decodeState(state),
        operation = operation,
        repo = repo,
        targetPath = targetPath,
        branch = branch,
        owner = owner,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        completedAtMillis = completedAtMillis,
        terminalError = decodeTerminalError(this),
    )

    private fun decodeState(raw: String): RequestState =
        RequestState.entries.firstOrNull { it.name == raw }
            ?: throw RequestStorageException("Corrupt request state value '$raw'")

    private fun decodeTerminalError(entity: RequestRecordEntity): BridgeError? {
        val codeRaw = entity.terminalErrorCode
        val categoryRaw = entity.terminalErrorCategory
        val httpStatus = entity.terminalErrorHttpStatus
        val retryable = entity.terminalErrorRetryable
        val execStateRaw = entity.terminalErrorExecutionState
        val message = entity.terminalErrorMessage
        val anyPresent = listOf(codeRaw, categoryRaw, httpStatus, retryable, execStateRaw, message).any { it != null }
        if (!anyPresent) return null

        val code = ErrorCode.entries.firstOrNull { it.name == codeRaw }
            ?: throw RequestStorageException("Corrupt terminalErrorCode '$codeRaw'")
        val category = ErrorCategory.entries.firstOrNull { it.name == categoryRaw }
            ?: throw RequestStorageException("Corrupt terminalErrorCategory '$categoryRaw'")
        val executionState = ExecutionState.entries.firstOrNull { it.name == execStateRaw }
            ?: throw RequestStorageException("Corrupt terminalErrorExecutionState '$execStateRaw'")
        val retry = retryable ?: throw RequestStorageException("Corrupt null terminalErrorRetryable")
        val msg = message ?: throw RequestStorageException("Corrupt null terminalErrorMessage")
        return BridgeError(
            code = code,
            category = category,
            // Optional in the contract: errors raised without an HTTP exchange have none.
            httpStatus = httpStatus,
            retryable = retry,
            executionState = executionState,
            message = msg,
        )
    }

    private fun BridgeError.sanitizeForStorage(): BridgeError {
        val cleanMessage = message
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
            .take(MAX_ERROR_MESSAGE_LENGTH)
        return copy(message = cleanMessage)
    }

    private companion object {
        const val MAX_ERROR_MESSAGE_LENGTH = 256
        const val MAX_METADATA_FIELD_LENGTH = 512
        val TERMINAL_STATE_NAMES: List<String> = RequestState.entries
            .filter { it.terminal }
            .map { it.name }
    }
}
