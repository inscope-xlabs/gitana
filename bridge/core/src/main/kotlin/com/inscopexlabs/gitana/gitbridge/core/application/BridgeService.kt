// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/application/BridgeService.kt
package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.ResponseEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline.PipelineResult
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline.TransitionOutcome
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Standard 1 – Stage 1: Happy‑path submit/status implemented.
 * Standard 1 – Stage 2: Real state stored in an in‑memory map (placeholder for
 *                       RequestStorePort, B11); state exposed through a sealed type.
 * Standard 1 – Stage 3: All failures (invalid request, pipeline rejection,
 *                       unexpected exception) are caught and returned as a
 *                       ResponseEnvelope with BridgeError; coroutine cancellation
 *                       propagates and unknown outcomes remain OUTCOME_UNKNOWN.
 * Standard 2 – Stage 4: The service runs entirely in the caller's scope: it
 *                       launches no coroutine of its own and owns no scope, so a
 *                       cancelled submit cancels the whole pipeline with it. The
 *                       cleanup that runs after a cancellation is the only part
 *                       that leaves the caller's scope, and it runs under
 *                       [NonCancellable] so the terminal state is still recorded.
 *                       The clock is injected, so no wall-clock read is hidden
 *                       in the service.
 * Standard 2 – Stage 5: The pipeline and the clock are constructor-injected and
 *                       nothing is read from a global, so the service is driven
 *                       in tests by a fake pipeline and a fixed clock
 *                       ([BridgeServiceB0Test], [BridgeServiceCancelTest]).
 *
 * S6: [cancelUndispatched] ends an owner's requests that were not yet dispatched when its session
 * ends.
 *
 * S5: every agent request carries a [RequestGuard]. [submit] still runs in the caller's
 * scope. [accept] answers as soon as a request is accepted and finishes it in [scope], which
 * the composition root supplies and owns, so the service starts no scope itself (`RTB-D21`).
 *
 * @param scope where [accept] continues a request; null makes [accept] refuse.
 * @param maxInFlight requests being processed at once (`DV-RTB-MAX-INFLIGHT`).
 */
class BridgeService(
    private val pipeline: RequestPipeline,
    private val clock: ClockPort,
    private val scope: CoroutineScope? = null,
    private val maxInFlight: Int = DEFAULT_MAX_IN_FLIGHT,
) {

    // In‑memory store – will be replaced by RequestStorePort in B11.
    private val store = ConcurrentHashMap<String, RequestRecord>()
    private val mutex = Mutex()
    private val inFlight = AtomicInteger()

    /** Processing started by [accept], so that cancelling a request also ends its wait. */
    private val jobs = ConcurrentHashMap<String, Job>()

    /** How [accept] answered. */
    sealed interface Acceptance {
        /** Accepted; processing continues and the owner polls for the outcome. */
        data class Accepted(val requestId: String, val state: RequestState) : Acceptance

        /** Finished before it was accepted, normally as a refusal. */
        data class Completed(val response: ResponseEnvelope) : Acceptance
    }

    /** What an owner may read about a request. */
    data class StatusView(val state: RequestState, val error: BridgeError?)

    /**
     * Submits a new [RequestEnvelope] and returns the terminal (or [RequestState.OUTCOME_UNKNOWN])
     * [ResponseEnvelope]. Coroutine cancellation is never swallowed and always rethrows.
     */
    suspend fun submit(request: RequestEnvelope, guard: RequestGuard): ResponseEnvelope =
        process(request, guard)

    /**
     * Submits [request] and returns once it is accepted (passed the guard and policy) or has
     * finished without being accepted. Accepted processing runs in [scope], so the caller going
     * away does not stop it; [cancel] does.
     */
    suspend fun accept(request: RequestEnvelope, guard: RequestGuard): Acceptance {
        val owner = scope ?: return Acceptance.Completed(
            ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = ErrorCode.INTERNAL,
                    message = "The service cannot accept requests",
                    executionState = ExecutionState.NOT_STARTED,
                ),
            ),
        )
        val answer = CompletableDeferred<Acceptance>()
        val job = owner.launch {
            val own = currentCoroutineContext().job
            try {
                val response = process(
                    request = request,
                    guard = guard,
                    onInserted = { jobs[request.requestId] = own },
                    onState = {
                        if (it == RequestState.AUTHORIZED) {
                            answer.complete(Acceptance.Accepted(request.requestId, it))
                        }
                    },
                )
                answer.complete(Acceptance.Completed(response))
            } finally {
                jobs.remove(request.requestId, own)
            }
        }
        job.invokeOnCompletion {
            // Reached only if processing ended without answering: cancelled or crashed.
            if (!answer.isCompleted) {
                val state = store[request.requestId]?.state
                answer.complete(
                    Acceptance.Completed(
                        if (state == RequestState.CANCELLED) {
                            ResponseEnvelope(request.requestId, RequestState.CANCELLED)
                        } else {
                            ResponseEnvelope(
                                requestId = request.requestId,
                                state = state ?: RequestState.REJECTED,
                                error = toBridgeError(
                                    code = ErrorCode.INTERNAL,
                                    message = "The request could not be processed",
                                    executionState = ExecutionState.NOT_STARTED,
                                ),
                            )
                        },
                    ),
                )
            }
        }
        return answer.await()
    }

    private suspend fun process(
        request: RequestEnvelope,
        guard: RequestGuard,
        onInserted: () -> Unit = {},
        onState: (RequestState) -> Unit = {},
    ): ResponseEnvelope {
        // 1. Basic pre‑check (Stage 3: fail fast on missing ID)
        if (request.requestId.isBlank()) {
            return ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = ErrorCode.VALIDATION_FAILED,
                    message = "requestId must not be blank",
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
        }

        // Refused before a record exists, so the same request ID can be sent again.
        if (inFlight.incrementAndGet() > maxInFlight) {
            inFlight.decrementAndGet()
            return ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = ErrorCode.RATE_LIMITED,
                    message = "Too many requests in progress",
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
        }
        return try {
            run(request, guard, onInserted, onState)
        } finally {
            inFlight.decrementAndGet()
        }
    }

    private suspend fun run(
        request: RequestEnvelope,
        guard: RequestGuard,
        onInserted: () -> Unit,
        onState: (RequestState) -> Unit,
    ): ResponseEnvelope {
        // 2. Reject duplicate request IDs without overwriting active/existing records
        val initialRecord = RequestRecord(
            requestId = request.requestId,
            state = RequestState.RECEIVED,
            createdAt = java.time.Instant.now(),
            owner = guard.owner,
        )
        val inserted = mutex.withLock {
            if (store.containsKey(request.requestId)) {
                false
            } else {
                store[request.requestId] = initialRecord
                true
            }
        }
        if (!inserted) {
            return ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = ErrorCode.CONFLICT,
                    message = "Duplicate requestId '${request.requestId}'",
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
        }

        onInserted()

        // 3. Run the pipeline – cancellation propagates after NonCancellable cleanup;
        //    other failures map strictly according to current lifecycle state.
        val pipelineResult = try {
            pipeline.executeChecked(request, guard) { nextState ->
                val outcome = mutex.withLock {
                    val current = store[request.requestId]
                        ?: return@withLock TransitionOutcome.REJECTED_INVALID_STATE
                    if (current.state == RequestState.CANCELLED) {
                        return@withLock TransitionOutcome.CANCELLED
                    }
                    if (current.state == RequestState.EXPIRED) {
                        return@withLock TransitionOutcome.EXPIRED
                    }
                    if (current.state.terminal) {
                        return@withLock TransitionOutcome.REJECTED_INVALID_STATE
                    }
                    if (request.isExpired(clock.nowMillis())) {
                        if (RequestLifecycle.canTransition(current.state, RequestState.EXPIRED)) {
                            store[request.requestId] = current.copy(
                                state = RequestState.EXPIRED,
                                completedAt = java.time.Instant.now(),
                                terminalError = toBridgeError(
                                    code = ErrorCode.EXPIRED,
                                    message = "Request expired",
                                    executionState = ExecutionState.NOT_STARTED,
                                ),
                            )
                        }
                        return@withLock TransitionOutcome.EXPIRED
                    }
                    if (!RequestLifecycle.canTransition(current.state, nextState)) {
                        return@withLock TransitionOutcome.REJECTED_INVALID_STATE
                    }
                    store[request.requestId] = current.copy(state = nextState)
                    TransitionOutcome.APPLIED
                }
                if (outcome == TransitionOutcome.APPLIED) onState(nextState)
                outcome
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                mutex.withLock {
                    val current = store[request.requestId]
                    if (current != null && !current.state.terminal) {
                        when {
                            RequestLifecycle.canTransition(current.state, RequestState.CANCELLED) -> {
                                store[request.requestId] = current.copy(
                                    state = RequestState.CANCELLED,
                                    completedAt = java.time.Instant.now(),
                                    terminalError = null,
                                )
                            }
                            current.state == RequestState.EXECUTING && request.operation.mutating -> {
                                if (RequestLifecycle.canTransition(current.state, RequestState.OUTCOME_UNKNOWN)) {
                                    store[request.requestId] = current.copy(
                                        state = RequestState.OUTCOME_UNKNOWN,
                                        completedAt = null,
                                        terminalError = toBridgeError(
                                            code = ErrorCode.OUTCOME_UNKNOWN,
                                            message = "Request cancelled while upstream mutation may have occurred",
                                            executionState = ExecutionState.OUTCOME_UNKNOWN,
                                        ),
                                    )
                                }
                            }
                            current.state == RequestState.EXECUTING -> {
                                if (RequestLifecycle.canTransition(current.state, RequestState.FAILED)) {
                                    store[request.requestId] = current.copy(
                                        state = RequestState.FAILED,
                                        completedAt = java.time.Instant.now(),
                                        terminalError = toBridgeError(
                                            code = ErrorCode.INTERNAL,
                                            message = "Request cancelled during execution",
                                            executionState = ExecutionState.FAILED,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            throw cancelled
        } catch (e: Exception) {
            val currentState = mutex.withLock { store[request.requestId]?.state }
            if (currentState == RequestState.EXECUTING) {
                if (request.operation.mutating) {
                    PipelineResult.OutcomeUnknown(
                        "Pipeline crashed during mutating execution: ${e.message ?: "unknown error"}",
                    )
                } else {
                    PipelineResult.Fail(
                        "Pipeline crashed: ${e.message ?: "unknown error"}",
                        ErrorCode.INTERNAL,
                    )
                }
            } else {
                PipelineResult.Reject(
                    "Pipeline crashed: ${e.message ?: "unknown error"}",
                    ErrorCode.INTERNAL,
                )
            }
        }

        // 4. Map the pipeline result to a contract-aligned state and persist it atomically
        val (finalState, responseEnvelope) = when (pipelineResult) {
            is PipelineResult.Success -> RequestState.SUCCEEDED to ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.SUCCEEDED,
                result = pipelineResult.result,
            )
            is PipelineResult.Reject -> RequestState.REJECTED to ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = pipelineResult.errorCode,
                    message = pipelineResult.reason,
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
            is PipelineResult.Expire -> RequestState.EXPIRED to ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.EXPIRED,
                error = toBridgeError(
                    code = ErrorCode.EXPIRED,
                    message = pipelineResult.reason,
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
            is PipelineResult.Cancelled -> RequestState.CANCELLED to ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.CANCELLED,
            )
            is PipelineResult.OutcomeUnknown -> {
                val unknownError = pipelineResult.error?.copy(
                    code = ErrorCode.OUTCOME_UNKNOWN,
                    retryable = false,
                    executionState = ExecutionState.OUTCOME_UNKNOWN,
                ) ?: toBridgeError(
                    code = ErrorCode.OUTCOME_UNKNOWN,
                    message = pipelineResult.reason,
                    executionState = ExecutionState.OUTCOME_UNKNOWN,
                )
                RequestState.OUTCOME_UNKNOWN to ResponseEnvelope(
                    requestId = request.requestId,
                    state = RequestState.OUTCOME_UNKNOWN,
                    error = unknownError,
                )
            }
            is PipelineResult.Fail -> RequestState.FAILED to ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.FAILED,
                error = pipelineResult.error ?: toBridgeError(
                    code = pipelineResult.errorCode,
                    message = pipelineResult.reason,
                    executionState = ExecutionState.FAILED,
                ),
            )
            is PipelineResult.Continue -> {
                // Should never happen – pipeline always ends in a resolved outcome.
                RequestState.FAILED to ResponseEnvelope(
                    requestId = request.requestId,
                    state = RequestState.FAILED,
                    error = toBridgeError(
                        code = ErrorCode.INTERNAL,
                        message = "Pipeline ended in an intermediate state",
                        executionState = ExecutionState.FAILED,
                    ),
                )
            }
        }

        return mutex.withLock {
            val current = store[request.requestId]
            when {
                current == null -> {
                    store[request.requestId] = initialRecord.copy(
                        state = finalState,
                        completedAt = if (finalState.terminal) java.time.Instant.now() else null,
                        terminalError = responseEnvelope.error,
                    )
                    responseEnvelope
                }
                current.state.terminal -> {
                    envelopeForExistingTerminalState(request.requestId, current, responseEnvelope)
                }
                RequestLifecycle.canTransition(current.state, finalState) -> {
                    store[request.requestId] = current.copy(
                        state = finalState,
                        completedAt = if (finalState.terminal) java.time.Instant.now() else null,
                        terminalError = responseEnvelope.error,
                    )
                    responseEnvelope
                }
                else -> {
                    ResponseEnvelope(
                        requestId = request.requestId,
                        state = current.state,
                        error = toBridgeError(
                            code = ErrorCode.INTERNAL,
                            message = "Illegal state transition from ${current.state} to $finalState",
                            executionState = ExecutionState.FAILED,
                        ),
                    )
                }
            }
        }
    }

    /** Outcome of a cancellation request (A3). */
    sealed interface CancelResult {
        data class Ok(val state: RequestState) : CancelResult
        data object NotFound : CancelResult
        data class Conflict(val state: RequestState) : CancelResult
    }

    /**
     * Cancels [requestId] when in a cancellable state (pre-dispatch or [RequestState.MANUAL_REVIEW]).
     * Already-cancelled requests succeed idempotently.
     */
    suspend fun cancel(requestId: String): CancelResult {
        val result = markCancelled(requestId)
        // Only a request that has not been dispatched can be marked, so this stops no write.
        if (result is CancelResult.Ok) jobs[requestId]?.cancel()
        return result
    }

    /**
     * Cancels every request of [owner] that has not been dispatched: received, authorized, or
     * awaiting approval. A dispatched request, including one with an unknown outcome or in
     * manual review, is left alone to be reconciled, never recalled (S6, `RTB-D20`). Returns how
     * many requests were cancelled.
     */
    suspend fun cancelUndispatched(owner: String): Int {
        val cancelled = mutex.withLock {
            val now = java.time.Instant.now()
            store.values
                .filter { it.owner == owner && it.state in UNDISPATCHED }
                .map { current ->
                    store[current.requestId] = current.copy(
                        state = RequestState.CANCELLED,
                        completedAt = now,
                        terminalError = null,
                    )
                    current.requestId
                }
        }
        // Ends the wait for approval, or the work that follows it.
        cancelled.forEach { jobs[it]?.cancel() }
        return cancelled.size
    }

    /** [cancel] for an agent: another owner's request is reported as unknown. */
    suspend fun cancel(requestId: String, owner: String): CancelResult =
        if (isOwnedBy(requestId, owner)) cancel(requestId) else CancelResult.NotFound

    /** The state and error of [requestId], or null if unknown or not [owner]'s. */
    suspend fun status(requestId: String, owner: String): StatusView? = mutex.withLock {
        store[requestId]?.takeIf { it.owner == owner }?.let { StatusView(it.state, it.terminalError) }
    }

    private suspend fun isOwnedBy(requestId: String, owner: String): Boolean =
        mutex.withLock { store[requestId]?.owner == owner }

    private suspend fun markCancelled(requestId: String): CancelResult = mutex.withLock {
        if (requestId.isBlank()) return@withLock CancelResult.NotFound
        val current = store[requestId] ?: return@withLock CancelResult.NotFound
        if (current.state == RequestState.CANCELLED) {
            return@withLock CancelResult.Ok(RequestState.CANCELLED)
        }
        if (current.state.canTransitionTo(RequestState.CANCELLED)) {
            store[requestId] = current.copy(
                state = RequestState.CANCELLED,
                completedAt = java.time.Instant.now(),
                terminalError = null,
            )
            return@withLock CancelResult.Ok(RequestState.CANCELLED)
        }
        CancelResult.Conflict(current.state)
    }

    /**
     * Returns the current [RequestState] for [requestId], or null if unknown.
     * Safe to call from any thread.
     */
    suspend fun getStatus(requestId: String): RequestState? = mutex.withLock {
        store[requestId]?.state
    }

    /**
     * Thread-safe snapshot check used by [com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate]
     * implementations to ensure late approval actions cannot authorize a cancelled, expired, or
     * otherwise non-awaiting request.
     */
    fun isAwaitingApproval(requestId: String): Boolean =
        store[requestId]?.state == RequestState.AWAITING_APPROVAL

    internal suspend fun seedStateForTest(requestId: String, state: RequestState) {
        mutex.withLock {
            val now = java.time.Instant.now()
            store[requestId] = RequestRecord(
                requestId = requestId,
                state = state,
                createdAt = now,
                completedAt = if (state.terminal) now else null,
            )
        }
    }

    private fun envelopeForExistingTerminalState(
        requestId: String,
        current: RequestRecord,
        candidate: ResponseEnvelope,
    ): ResponseEnvelope = when (current.state) {
        RequestState.CANCELLED -> ResponseEnvelope(
            requestId = requestId,
            state = RequestState.CANCELLED,
        )
        RequestState.EXPIRED -> ResponseEnvelope(
            requestId = requestId,
            state = RequestState.EXPIRED,
            error = current.terminalError ?: toBridgeError(
                code = ErrorCode.EXPIRED,
                message = "Request expired",
                executionState = ExecutionState.NOT_STARTED,
            ),
        )
        RequestState.SUCCEEDED -> if (candidate.state == RequestState.SUCCEEDED) {
            candidate
        } else {
            ResponseEnvelope(
                requestId = requestId,
                state = RequestState.SUCCEEDED,
            )
        }
        RequestState.REJECTED, RequestState.FAILED -> ResponseEnvelope(
            requestId = requestId,
            state = current.state,
            error = current.terminalError ?: candidate.error ?: toBridgeError(
                code = ErrorCode.INTERNAL,
                message = "Request already reached terminal state ${current.state}",
                executionState = if (current.state == RequestState.REJECTED) {
                    ExecutionState.NOT_STARTED
                } else {
                    ExecutionState.FAILED
                },
            ),
        )
        else -> candidate
    }

    private fun toBridgeError(
        code: ErrorCode,
        message: String,
        executionState: ExecutionState,
    ): BridgeError = when (code) {
        ErrorCode.VALIDATION_FAILED -> BridgeError(code, ErrorCategory.VALIDATION, 400, false, executionState, message)
        ErrorCode.POLICY_DENIED -> BridgeError(code, ErrorCategory.POLICY, 403, false, executionState, message)
        ErrorCode.APPROVAL_DECLINED -> BridgeError(code, ErrorCategory.AUTHORIZATION, 403, false, executionState, message)
        ErrorCode.EXPIRED -> BridgeError(code, ErrorCategory.VALIDATION, 400, false, executionState, message)
        ErrorCode.CONFLICT -> BridgeError(code, ErrorCategory.PROVIDER, 409, false, executionState, message)
        ErrorCode.NOT_FOUND -> BridgeError(code, ErrorCategory.PROVIDER, 404, false, executionState, message)
        ErrorCode.UPSTREAM_UNAVAILABLE -> BridgeError(code, ErrorCategory.PROVIDER, 503, true, executionState, message)
        ErrorCode.RATE_LIMITED -> BridgeError(code, ErrorCategory.RESOURCE_LIMIT, 429, true, executionState, message)
        ErrorCode.TIMEOUT -> BridgeError(code, ErrorCategory.TRANSPORT, 504, false, executionState, message)
        ErrorCode.OUTCOME_UNKNOWN -> BridgeError(
            ErrorCode.OUTCOME_UNKNOWN,
            ErrorCategory.TRANSPORT,
            504,
            false,
            ExecutionState.OUTCOME_UNKNOWN,
            message,
        )
        ErrorCode.AUTH_FAILED -> BridgeError(code, ErrorCategory.AUTHENTICATION, 401, false, executionState, message)
        ErrorCode.FORBIDDEN, ErrorCode.SESSION_LOCKED, ErrorCode.SESSION_SUSPENDED ->
            BridgeError(code, ErrorCategory.AUTHORIZATION, 403, false, executionState, message)
        ErrorCode.SCOPE_VIOLATION -> BridgeError(code, ErrorCategory.POLICY, 403, false, executionState, message)
        ErrorCode.LINK_EXPIRED -> BridgeError(code, ErrorCategory.VALIDATION, 410, false, executionState, message)
        else -> BridgeError(code, ErrorCategory.INTERNAL, 500, false, executionState, message)
    }

    private companion object {
        /** `DV-RTB-MAX-INFLIGHT`. */
        const val DEFAULT_MAX_IN_FLIGHT = 2

        /** States before dispatch. `MANUAL_REVIEW` follows a dispatch, so it is not here. */
        val UNDISPATCHED = setOf(
            RequestState.RECEIVED,
            RequestState.AUTHORIZED,
            RequestState.AWAITING_APPROVAL,
        )
    }
}

// ------------------------------------------------------------------
// Simple in‑memory record – placeholder for the real RequestStorePort (B11).
// ------------------------------------------------------------------
data class RequestRecord(
    val requestId: String,
    val state: RequestState,
    val createdAt: java.time.Instant,
    val completedAt: java.time.Instant? = null,
    val terminalError: BridgeError? = null,
    /** The [RequestGuard.owner] that submitted it. */
    val owner: String? = null,
)
