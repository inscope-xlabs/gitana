// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/application/BridgeService.kt
package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.ResponseEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline.PipelineResult
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline.TransitionOutcome
import com.inscopexlabs.gitana.gitbridge.core.audit.AuditEmitter
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.exceedsRequestSizeLimit
import com.inscopexlabs.gitana.gitbridge.core.policy.RepoCanonicalizationResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.InMemoryRequestStore
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Standard 1 – Stage 1: Happy‑path submit/status implemented.
 * Standard 1 – Stage 2: Request metadata is persisted through [RequestStorePort] (B11);
 *                       state is exposed through sealed types and [StatusView].
 * Standard 1 – Stage 3: All failures (invalid request, pipeline rejection, storage
 *                       failure, unexpected exception) fail closed as a ResponseEnvelope
 *                       with BridgeError; coroutine cancellation propagates and unknown
 *                       outcomes remain OUTCOME_UNKNOWN.
 * Standard 2 – Stage 4: The service runs entirely in the caller's scope: it
 *                       launches no coroutine of its own and owns no scope, so a
 *                       cancelled submit cancels the whole pipeline with it. The
 *                       cleanup that runs after a cancellation is the only part
 *                       that leaves the caller's scope, and it runs under
 *                       [NonCancellable] so the terminal state is still recorded.
 *                       The clock is injected, so no wall-clock read is hidden
 *                       in the service.
 *                       B11: request storage suspends. Each storage step completes
 *                       once started; a cancellation is honoured before any
 *                       dispatch, and a pipeline result is persisted even if the
 *                       caller has gone.
 * Standard 2 – Stage 5: The pipeline, request store and clock are constructor-injected
 *                       and nothing is read from a global, so the service is driven
 *                       in tests by fakes and a fixed clock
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
 * @param requestStore durable metadata-only store ([RequestStorePort]).
 * @param audit writes one metadata-only event for each accepted request's outcome (F2); null writes none.
 * @param outcomeReconciler resolves an unknown outcome by read-back (B9); null leaves the outcome unknown.
 */
class BridgeService(
    private val pipeline: RequestPipeline,
    private val clock: ClockPort,
    private val scope: CoroutineScope? = null,
    maxInFlight: Int? = null,
    private val requestStore: RequestStorePort = InMemoryRequestStore(),
    private val duplicateDetector: DuplicateDetector = DuplicateDetector(
        store = InMemoryDuplicateRecordStore(),
        retentionWindowMillis = DuplicateDetector.DEFAULT_RETENTION_WINDOW_MILLIS,
        clock = clock,
    ),
    private val audit: AuditEmitter? = null,
    private val outcomeReconciler: OutcomeReconciler? = null,
    private val resourceLimits: ResourceLimits = ResourceLimits.DEFAULT,
) {
    private val explicitMaxInFlight: Int? = maxInFlight

    init {
        val initialLimit = explicitMaxInFlight ?: resourceLimits.maxInFlightOperations
        require(initialLimit > 0) {
            "maxInFlight must be > 0 (was $initialLimit)"
        }
    }

    /**
     * Who sent each request still in flight, so a cancellation by the session can be audited with
     * the right principal. Held in memory only; an entry ends with the request's terminal event.
     */
    private val principals = ConcurrentHashMap<String, Principal>()

    private val mutex = Mutex()
    private val inFlight = AtomicInteger()

    /**
     * Requests currently in [RequestState.AWAITING_APPROVAL], so [isAwaitingApproval] can answer on
     * the operator's thread without a storage read. Approval waiters live only in this process.
     */
    private val awaitingApproval: MutableSet<String> = ConcurrentHashMap.newKeySet()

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
    suspend fun accept(
        request: RequestEnvelope,
        guard: RequestGuard,
        onFinished: (ResponseEnvelope) -> Unit = {},
    ): Acceptance {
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
        // Null means processing ended without answering.
        val answer = CompletableDeferred<Acceptance?>()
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
                onFinished(response)
                answer.complete(Acceptance.Completed(response))
            } finally {
                jobs.remove(request.requestId, own)
            }
        }
        // Reached only if processing ended without answering: cancelled or crashed.
        job.invokeOnCompletion { answer.complete(null) }
        return answer.await() ?: unanswered(request.requestId)
    }

    /** The answer for a request whose processing ended before it could answer [accept]. */
    private suspend fun unanswered(requestId: String): Acceptance {
        val state = try {
            requestStore.find(requestId)?.state
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        return Acceptance.Completed(
            if (state == RequestState.CANCELLED) {
                ResponseEnvelope(requestId, RequestState.CANCELLED)
            } else {
                ResponseEnvelope(
                    requestId = requestId,
                    state = state ?: RequestState.REJECTED,
                    error = toBridgeError(
                        code = ErrorCode.INTERNAL,
                        message = "The request could not be processed",
                        executionState = ExecutionState.NOT_STARTED,
                    ),
                )
            },
        )
    }

    private suspend fun process(
        request: RequestEnvelope,
        guard: RequestGuard,
        onInserted: () -> Unit = {},
        onState: (RequestState) -> Unit = {},
    ): ResponseEnvelope {
        // 1. Basic pre-check (Stage 3: fail fast on missing ID)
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
        if (!tryAcquireInFlight()) {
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

    private fun tryAcquireInFlight(): Boolean {
        val maxLimit = (explicitMaxInFlight ?: resourceLimits.maxInFlightOperations).coerceAtLeast(1)
        while (true) {
            val current = inFlight.get()
            if (current >= maxLimit) return false
            if (inFlight.compareAndSet(current, current + 1)) return true
        }
    }

    private sealed interface AdmissionOutcome {
        data object Claimed : AdmissionOutcome
        data class Replay(val cachedResult: ToolResult?) : AdmissionOutcome
        data class Immediate(val response: ResponseEnvelope) : AdmissionOutcome
    }

    private suspend fun run(
        request: RequestEnvelope,
        guard: RequestGuard,
        onInserted: () -> Unit,
        onState: (RequestState) -> Unit,
    ): ResponseEnvelope {
        // 2. Validate envelope structure/version and size bounds before computing canonical fingerprint or claiming IDs.
        val preValidation = pipeline.validateRequestEnvelope(request)
        if (preValidation != null) {
            return ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = preValidation.errorCode,
                    message = preValidation.reason,
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
        }
        if (exceedsRequestSizeLimit(request, resourceLimits.maxRequestBytes)) {
            return ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = ErrorCode.PAYLOAD_TOO_LARGE,
                    message = "Request payload exceeds the ${resourceLimits.maxRequestBytes} byte ceiling",
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
        }

        val canonicalPath = pipeline.normalizeTargetPathOrNull(request)
        val fingerprint = duplicateDetector.fingerprint(request, canonicalPath)

        // 3. Atomic duplicate detection, conflict rejection (`REPLAY_DETECTED`), and B11 metadata claim.
        //    Fail closed on storage or duplicate-store errors before approval or dispatch.
        val nowMillis = clock.nowMillis()
        val initialRecord = RequestRecord(
            requestId = request.requestId,
            fingerprint = fingerprint,
            state = RequestState.RECEIVED,
            operation = request.operation.wireName,
            repo = canonicalRepoName(request.arguments.repo),
            targetPath = canonicalPath ?: extractTargetPath(request),
            branch = extractTargetBranch(request),
            owner = guard.owner,
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
        )
        val admission = try {
            mutex.withLock {
                val cutoffMillis = if (nowMillis >= Long.MIN_VALUE + duplicateDetector.retentionWindowMillis) {
                    nowMillis - duplicateDetector.retentionWindowMillis
                } else {
                    Long.MIN_VALUE
                }
                requestStore.pruneExpiredTerminalRecords(cutoffMillis)

                val existing = requestStore.find(request.requestId)
                if (existing != null) {
                    classifyExistingRecord(existing, fingerprint, guard)
                } else {
                    when (val decision = duplicateDetector.check(request, canonicalPath)) {
                        is DuplicateDecision.NewRequest -> {
                            val inserted = try {
                                requestStore.insert(initialRecord)
                            } catch (e: Exception) {
                                runCatching { duplicateDetector.releaseBeforeDispatch(request.requestId, fingerprint) }
                                throw e
                            }
                            if (inserted) {
                                AdmissionOutcome.Claimed
                            } else {
                                runCatching { duplicateDetector.releaseBeforeDispatch(request.requestId, fingerprint) }
                                AdmissionOutcome.Immediate(
                                    conflictEnvelope(request.requestId, "Duplicate requestId '${request.requestId}'"),
                                )
                            }
                        }
                        is DuplicateDecision.Replay -> AdmissionOutcome.Replay(decision.result)
                        is DuplicateDecision.InProgress -> AdmissionOutcome.Immediate(
                            conflictEnvelope(request.requestId, "Request '${request.requestId}' is already in progress"),
                        )
                        is DuplicateDecision.OutcomeUnknown -> AdmissionOutcome.Immediate(
                            outcomeUnknownEnvelope(request.requestId, null),
                        )
                        DuplicateDecision.RequestIdConflict -> AdmissionOutcome.Immediate(
                            replayDetectedEnvelope(request.requestId),
                        )
                        DuplicateDecision.CapacityExceeded -> AdmissionOutcome.Immediate(
                            ResponseEnvelope(
                                requestId = request.requestId,
                                state = RequestState.REJECTED,
                                error = toBridgeError(
                                    code = ErrorCode.RATE_LIMITED,
                                    message = "Duplicate detection capacity exceeded",
                                    executionState = ExecutionState.NOT_STARTED,
                                ),
                            ),
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = ErrorCode.INTERNAL,
                    message = "Request storage unavailable",
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
        }

        when (admission) {
            is AdmissionOutcome.Immediate -> return admission.response
            is AdmissionOutcome.Replay -> return handleReplay(request, canonicalPath, fingerprint, guard, admission.cachedResult)
            AdmissionOutcome.Claimed -> Unit
        }

        principals[request.requestId] = request.principal
        onInserted()

        // 3. Run the pipeline – cancellation propagates after NonCancellable cleanup;
        //    other failures map strictly according to current lifecycle state.
        val pipelineResult = try {
            pipeline.executeChecked(request, guard) { nextState ->
                val outcome = try {
                    mutex.withLock {
                        val current = requestStore.find(request.requestId)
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
                        val transitionTime = clock.nowMillis()
                        if (request.isExpired(transitionTime)) {
                            if (RequestLifecycle.canTransition(current.state, RequestState.EXPIRED)) {
                                requestStore.compareAndSetState(
                                    requestId = request.requestId,
                                    expectedState = current.state,
                                    nextState = RequestState.EXPIRED,
                                    atMillis = transitionTime,
                                    completedAtMillis = transitionTime,
                                    terminalError = toBridgeError(
                                        code = ErrorCode.EXPIRED,
                                        message = "Request expired",
                                        executionState = ExecutionState.NOT_STARTED,
                                    ),
                                )
                            }
                            awaitingApproval.remove(request.requestId)
                            return@withLock TransitionOutcome.EXPIRED
                        }
                        if (!RequestLifecycle.canTransition(current.state, nextState)) {
                            return@withLock TransitionOutcome.REJECTED_INVALID_STATE
                        }
                        val applied = requestStore.compareAndSetState(
                            requestId = request.requestId,
                            expectedState = current.state,
                            nextState = nextState,
                            atMillis = transitionTime,
                        )
                        if (applied) {
                            trackApproval(request.requestId, nextState)
                            TransitionOutcome.APPLIED
                        } else {
                            TransitionOutcome.REJECTED_INVALID_STATE
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    TransitionOutcome.REJECTED_INVALID_STATE
                }
                if (outcome == TransitionOutcome.APPLIED) onState(nextState)
                // A storage step completes once started; stop here, before any dispatch, if the
                // caller was cancelled while it ran.
                currentCoroutineContext().ensureActive()
                outcome
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                awaitingApproval.remove(request.requestId)
                var cleanedUp: RequestState? = null
                try {
                    mutex.withLock {
                        val current = requestStore.find(request.requestId)
                        if (current != null && !current.state.terminal) {
                            val cleanupMillis = clock.nowMillis()
                            when {
                                RequestLifecycle.canTransition(current.state, RequestState.CANCELLED) -> {
                                    cleanedUp = RequestState.CANCELLED
                                    requestStore.compareAndSetState(
                                        requestId = request.requestId,
                                        expectedState = current.state,
                                        nextState = RequestState.CANCELLED,
                                        atMillis = cleanupMillis,
                                        completedAtMillis = cleanupMillis,
                                        terminalError = null,
                                    )
                                    runCatching { duplicateDetector.releaseBeforeDispatch(request.requestId, fingerprint) }
                                }
                                current.state == RequestState.EXECUTING && request.operation.mutating -> {
                                    if (RequestLifecycle.canTransition(current.state, RequestState.OUTCOME_UNKNOWN)) {
                                        cleanedUp = RequestState.OUTCOME_UNKNOWN
                                        requestStore.compareAndSetState(
                                            requestId = request.requestId,
                                            expectedState = current.state,
                                            nextState = RequestState.OUTCOME_UNKNOWN,
                                            atMillis = cleanupMillis,
                                            completedAtMillis = null,
                                            terminalError = toBridgeError(
                                                code = ErrorCode.OUTCOME_UNKNOWN,
                                                message = "Request cancelled while upstream mutation may have occurred",
                                                executionState = ExecutionState.OUTCOME_UNKNOWN,
                                            ),
                                        )
                                        runCatching { duplicateDetector.markOutcomeUnknown(request.requestId, fingerprint) }
                                        outcomeReconciler?.let { reconciler ->
                                            ReconciliationTarget.fromRequest(request, canonicalPath)?.let { target ->
                                                reconciler.rememberTarget(request.requestId, target)
                                            }
                                        }
                                    }
                                }
                                current.state == RequestState.EXECUTING -> {
                                    if (RequestLifecycle.canTransition(current.state, RequestState.FAILED)) {
                                        cleanedUp = RequestState.FAILED
                                        requestStore.compareAndSetState(
                                            requestId = request.requestId,
                                            expectedState = current.state,
                                            nextState = RequestState.FAILED,
                                            atMillis = cleanupMillis,
                                            completedAtMillis = cleanupMillis,
                                            terminalError = toBridgeError(
                                                code = ErrorCode.INTERNAL,
                                                message = "Request cancelled during execution",
                                                executionState = ExecutionState.FAILED,
                                            ),
                                        )
                                        runCatching { duplicateDetector.releaseBeforeDispatch(request.requestId, fingerprint) }
                                    }
                                }
                            }
                        } else if (current?.state == RequestState.OUTCOME_UNKNOWN ||
                            current?.state == RequestState.RECONCILING ||
                            current?.state == RequestState.MANUAL_REVIEW
                        ) {
                            runCatching { duplicateDetector.markOutcomeUnknown(request.requestId, fingerprint) }
                        } else {
                            runCatching { duplicateDetector.releaseBeforeDispatch(request.requestId, fingerprint) }
                        }
                    }
                } catch (_: Exception) {
                    // Preserve original CancellationException even if storage fails during cleanup.
                }
                cleanedUp?.let { auditRequest(request, it, null, null, canonicalPath) }
            }
            throw cancelled
        } catch (e: Exception) {
            val currentState = safeFind(request.requestId)?.state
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

        awaitingApproval.remove(request.requestId)
        var audited: ResponseEnvelope? = null
        // The pipeline has a result: persist it even if the caller has gone, so a dispatched
        // request is not left in EXECUTING.
        val finalResponse = try {
            withContext(NonCancellable) {
                mutex.withLock {
                    val current = requestStore.find(request.requestId)
                    val terminalMillis = clock.nowMillis()
                    val completedAtMillis = if (finalState.terminal) terminalMillis else null
                    when {
                        current == null -> {
                            requestStore.insert(
                                initialRecord.copy(
                                    state = finalState,
                                    updatedAtMillis = terminalMillis,
                                    completedAtMillis = completedAtMillis,
                                    terminalError = responseEnvelope.error,
                                ),
                            )
                            syncDuplicateOutcome(request.requestId, fingerprint, finalState, pipelineResult)
                            audited = responseEnvelope
                            responseEnvelope
                        }
                        current.state.terminal -> {
                            syncDuplicateOutcome(request.requestId, fingerprint, current.state, pipelineResult)
                            envelopeForExistingTerminalState(request.requestId, current, responseEnvelope)
                        }
                        RequestLifecycle.canTransition(current.state, finalState) -> {
                            val applied = requestStore.compareAndSetState(
                                requestId = request.requestId,
                                expectedState = current.state,
                                nextState = finalState,
                                atMillis = terminalMillis,
                                completedAtMillis = completedAtMillis,
                                terminalError = responseEnvelope.error,
                            )
                            if (applied) {
                                syncDuplicateOutcome(request.requestId, fingerprint, finalState, pipelineResult)
                                audited = responseEnvelope
                                responseEnvelope
                            } else {
                                val refreshed = requestStore.find(request.requestId)
                                if (refreshed != null && refreshed.state.terminal) {
                                    syncDuplicateOutcome(request.requestId, fingerprint, refreshed.state, pipelineResult)
                                    envelopeForExistingTerminalState(request.requestId, refreshed, responseEnvelope)
                                } else {
                                    if (finalState == RequestState.OUTCOME_UNKNOWN) {
                                        runCatching { duplicateDetector.markOutcomeUnknown(request.requestId, fingerprint) }
                                    } else {
                                        runCatching { duplicateDetector.releaseBeforeDispatch(request.requestId, fingerprint) }
                                    }
                                    ResponseEnvelope(
                                        requestId = request.requestId,
                                        state = refreshed?.state ?: current.state,
                                        error = toBridgeError(
                                            code = ErrorCode.INTERNAL,
                                            message = "State transition conflicted during completion",
                                            executionState = ExecutionState.FAILED,
                                        ),
                                    )
                                }
                            }
                        }
                        else -> {
                            if (current.state == RequestState.OUTCOME_UNKNOWN ||
                                current.state == RequestState.RECONCILING ||
                                current.state == RequestState.MANUAL_REVIEW ||
                                finalState == RequestState.OUTCOME_UNKNOWN
                            ) {
                                runCatching { duplicateDetector.markOutcomeUnknown(request.requestId, fingerprint) }
                            } else {
                                runCatching { duplicateDetector.releaseBeforeDispatch(request.requestId, fingerprint) }
                            }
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
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (finalState == RequestState.OUTCOME_UNKNOWN ||
                (request.operation.mutating && finalState == RequestState.SUCCEEDED)
            ) {
                runCatching { duplicateDetector.markOutcomeUnknown(request.requestId, fingerprint) }
                ResponseEnvelope(
                    requestId = request.requestId,
                    state = RequestState.OUTCOME_UNKNOWN,
                    error = toBridgeError(
                        code = ErrorCode.OUTCOME_UNKNOWN,
                        message = "Request storage failed after mutating dispatch",
                        executionState = ExecutionState.OUTCOME_UNKNOWN,
                    ),
                )
            } else {
                runCatching { duplicateDetector.releaseBeforeDispatch(request.requestId, fingerprint) }
                ResponseEnvelope(
                    requestId = request.requestId,
                    state = RequestState.FAILED,
                    error = toBridgeError(
                        code = ErrorCode.INTERNAL,
                        message = "Request storage failed while finalizing request",
                        executionState = ExecutionState.FAILED,
                    ),
                )
            }
        }
        // B9: an unknown outcome is resolved by read-back, never by replaying the mutation.
        val reconciled = if (finalResponse.state == RequestState.OUTCOME_UNKNOWN) {
            reconcileUnknownOutcome(request, canonicalPath, fingerprint)
        } else {
            null
        }
        val response = reconciled ?: finalResponse

        // Written outside the lock: the sink may block on storage. Only a write made here is
        // recorded, so a request already ended by a cancellation is not recorded twice. The event of
        // a successful dispatch was written by the pipeline, where a failure to write it changes the outcome.
        // The pipeline writes no event for an unknown outcome, so the reconciled outcome is the one
        // recorded when the read-back resolved it.
        if (reconciled != null) {
            auditRequest(request, response.state, response.result, response.error, canonicalPath)
        } else {
            audited?.let {
                if (it.state != RequestState.SUCCEEDED) auditRequest(request, it.state, it.result, it.error, canonicalPath)
            }
        }
        if (response.state.terminal) principals.remove(request.requestId)
        return response
    }

    /**
     * Resolves an unknown outcome by read-back only (B9, `RTB-43`, `RTB-44`): the mutation is
     * never replayed. Returns the resolved envelope, or null when the outcome stays unknown.
     */
    private suspend fun reconcileUnknownOutcome(
        request: RequestEnvelope,
        canonicalPath: String?,
        fingerprint: String,
    ): ResponseEnvelope? {
        val reconciler = outcomeReconciler ?: return null
        val record = try {
            requestStore.find(request.requestId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return null
        if (record.state != RequestState.OUTCOME_UNKNOWN) {
            // The record is not in the state the read-back resolves; the outcome stays unknown.
            return null
        }
        val target = ReconciliationTarget.fromRequest(request, canonicalPath)
        if (target != null) {
            reconciler.rememberTarget(request.requestId, target)
        }
        val result = try {
            reconciler.reconcile(request.requestId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed read-back leaves the outcome unknown; it is not a failure of the request.
            return null
        }
        syncDuplicateOutcomeAfterReconciliation(request.requestId, result, fingerprint)
        return envelopeForReconciliation(request.requestId, result)
    }

    /** Keeps the duplicate replay cache in step with a reconciled outcome (B8). */
    private fun syncDuplicateOutcomeAfterReconciliation(
        requestId: String,
        result: ReconciliationResult,
        fingerprint: String?,
    ) {
        when (result) {
            is ReconciliationResult.ResolvedSucceeded ->
                if (fingerprint != null) {
                    runCatching { duplicateDetector.recordSuccess(requestId, fingerprint, result.result) }
                }
            is ReconciliationResult.ResolvedFailed ->
                if (fingerprint != null) {
                    runCatching { duplicateDetector.releaseConfirmedFailure(requestId, fingerprint) }
                }
            else -> Unit
        }
    }

    /** The envelope that answers a reconciled outcome. */
    private fun envelopeForReconciliation(requestId: String, result: ReconciliationResult): ResponseEnvelope? =
        when (result) {
            is ReconciliationResult.ResolvedSucceeded ->
                ResponseEnvelope(requestId, RequestState.SUCCEEDED, result = result.result)
            is ReconciliationResult.ResolvedFailed ->
                ResponseEnvelope(requestId, RequestState.FAILED, error = result.error)
            is ReconciliationResult.NeedsManualReview ->
                ResponseEnvelope(requestId, RequestState.MANUAL_REVIEW, error = result.error)
            is ReconciliationResult.AlreadyTerminal ->
                ResponseEnvelope(requestId, result.state, error = result.error)
            is ReconciliationResult.InProgress ->
                ResponseEnvelope(requestId, result.state)
            ReconciliationResult.NotFound -> null
        }

    /**
     * Reconciles a request whose outcome is unknown, by read-back only (B9, `RTB-44`). The
     * mutation is never replayed. Safe to call again while the outcome is still unknown.
     */
    suspend fun reconcile(requestId: String): ReconciliationResult {
        val reconciler = outcomeReconciler
            ?: return ReconciliationResult.NeedsManualReview(
                error = toBridgeError(
                    code = ErrorCode.NOT_IMPLEMENTED,
                    message = "Outcome reconciliation is not configured",
                    executionState = ExecutionState.OUTCOME_UNKNOWN,
                ),
            )
        val result = reconciler.reconcile(requestId)
        // The read-back has resolved: keep the replay cache, audit trail, and principal table in step
        // even if the caller has gone.
        val (record, resolved) = withContext(NonCancellable) {
            val found = runCatching { requestStore.find(requestId) }.getOrNull()
            syncDuplicateOutcomeAfterReconciliation(requestId, result, found?.fingerprint)
            auditDeferredReconciliation(requestId, found, result)
            found to result
        }
        return resolved
    }

    private suspend fun auditDeferredReconciliation(
        requestId: String,
        record: RequestRecord?,
        result: ReconciliationResult,
    ) {
        when (result) {
            is ReconciliationResult.ResolvedSucceeded -> {
                val principal = principals.remove(requestId)
                val emitter = audit ?: return
                if (principal != null && record != null) {
                    emitter.recordStored(record, principal, RequestState.SUCCEEDED, null, result.result)
                } else {
                    emitter.noteFailure()
                }
            }
            is ReconciliationResult.ResolvedFailed -> {
                val principal = principals.remove(requestId)
                val emitter = audit ?: return
                if (principal != null && record != null) {
                    emitter.recordStored(record, principal, RequestState.FAILED, result.error)
                } else {
                    emitter.noteFailure()
                }
            }
            is ReconciliationResult.AlreadyTerminal -> {
                principals.remove(requestId)
            }
            else -> Unit
        }
    }

    /** Writes the audit event for [request]; a failure to audit never changes its outcome. */
    private suspend fun auditRequest(
        request: RequestEnvelope,
        state: RequestState,
        result: ToolResult?,
        error: BridgeError?,
        canonicalPath: String?,
    ) {
        audit?.record(request, state, result, error, canonicalPath)
        if (state.terminal) principals.remove(request.requestId)
    }

    /** Audits a cancellation made by [cancel] or [cancelUndispatched], which hold no envelope. */
    private suspend fun auditCancelled(record: RequestRecord) {
        val emitter = audit ?: return
        val principal = principals.remove(record.requestId)
        if (principal == null) {
            emitter.noteFailure()
            return
        }
        emitter.recordStored(record, principal, RequestState.CANCELLED, null)
    }

    private fun classifyExistingRecord(
        existing: RequestRecord,
        fingerprint: String,
        guard: RequestGuard,
    ): AdmissionOutcome {
        if (existing.fingerprint.isNotEmpty() && existing.fingerprint != fingerprint) {
            return AdmissionOutcome.Immediate(replayDetectedEnvelope(existing.requestId))
        }
        // A request ID stays its owner's: no other owner learns its state or its error (S5).
        if (existing.owner != null && existing.owner != guard.owner) {
            return AdmissionOutcome.Immediate(otherOwnerEnvelope(existing.requestId))
        }
        return when (existing.state) {
            RequestState.OUTCOME_UNKNOWN,
            RequestState.RECONCILING,
            RequestState.MANUAL_REVIEW,
            -> AdmissionOutcome.Immediate(outcomeUnknownEnvelope(existing.requestId, existing.terminalError))

            RequestState.SUCCEEDED -> AdmissionOutcome.Replay(cachedResult = null)

            RequestState.RECEIVED,
            RequestState.AUTHORIZED,
            RequestState.AWAITING_APPROVAL,
            RequestState.EXECUTING,
            -> AdmissionOutcome.Immediate(
                conflictEnvelope(existing.requestId, "Request '${existing.requestId}' is already in progress"),
            )

            RequestState.FAILED,
            RequestState.REJECTED,
            RequestState.EXPIRED,
            RequestState.CANCELLED,
            -> AdmissionOutcome.Immediate(
                conflictEnvelope(
                    existing.requestId,
                    "Duplicate requestId '${existing.requestId}' already reached terminal state ${existing.state}",
                ),
            )
        }
    }

    private fun otherOwnerEnvelope(requestId: String) = ResponseEnvelope(
        requestId = requestId,
        state = RequestState.REJECTED,
        error = toBridgeError(
            code = ErrorCode.FORBIDDEN,
            message = "Request '$requestId' belongs to another owner",
            executionState = ExecutionState.NOT_STARTED,
        ),
    )

    private suspend fun handleReplay(
        request: RequestEnvelope,
        canonicalPath: String?,
        fingerprint: String,
        guard: RequestGuard,
        preFetchedResult: ToolResult?,
    ): ResponseEnvelope {
        val rejection = pipeline.authorizeReplay(request, canonicalPath, guard)
        if (rejection != null) {
            return ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = rejection.errorCode,
                    message = rejection.reason,
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
        }

        val cachedResult = preFetchedResult ?: try {
            mutex.withLock {
                duplicateDetector.cachedResult(request.requestId, fingerprint)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = ErrorCode.INTERNAL,
                    message = "Duplicate replay cache unavailable",
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
        }

        if (cachedResult == null) {
            return conflictEnvelope(
                request.requestId,
                "Duplicate requestId '${request.requestId}' already succeeded; cached result unavailable after restart",
            )
        }

        val filtered = try {
            guard.filter(cachedResult)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return ResponseEnvelope(
                requestId = request.requestId,
                state = RequestState.REJECTED,
                error = toBridgeError(
                    code = ErrorCode.INTERNAL,
                    message = "Result filtering failed during replay",
                    executionState = ExecutionState.NOT_STARTED,
                ),
            )
        }

        return ResponseEnvelope(
            requestId = request.requestId,
            state = RequestState.SUCCEEDED,
            result = filtered,
        )
    }

    private fun syncDuplicateOutcome(
        requestId: String,
        fingerprint: String,
        recordedState: RequestState,
        pipelineResult: PipelineResult,
    ) {
        when (recordedState) {
            RequestState.SUCCEEDED -> {
                if (pipelineResult is PipelineResult.Success) {
                    runCatching { duplicateDetector.recordSuccess(requestId, fingerprint, pipelineResult.result) }
                }
            }
            RequestState.OUTCOME_UNKNOWN,
            RequestState.RECONCILING,
            RequestState.MANUAL_REVIEW,
            -> runCatching { duplicateDetector.markOutcomeUnknown(requestId, fingerprint) }
            else -> runCatching { duplicateDetector.releaseBeforeDispatch(requestId, fingerprint) }
        }
    }

    private fun canonicalRepoName(rawRepo: String): String? {
        if (rawRepo.isBlank()) return null
        return when (val result = RepositoryAllowList.canonicalize(rawRepo)) {
            is RepoCanonicalizationResult.Canonical -> result.canonicalName
            is RepoCanonicalizationResult.Rejected -> rawRepo.lowercase(Locale.ROOT)
        }
    }

    private fun conflictEnvelope(requestId: String, message: String): ResponseEnvelope =
        ResponseEnvelope(
            requestId = requestId,
            state = RequestState.REJECTED,
            error = toBridgeError(
                code = ErrorCode.CONFLICT,
                message = message,
                executionState = ExecutionState.NOT_STARTED,
            ),
        )

    private fun replayDetectedEnvelope(requestId: String): ResponseEnvelope =
        ResponseEnvelope(
            requestId = requestId,
            state = RequestState.REJECTED,
            error = toBridgeError(
                code = ErrorCode.REPLAY_DETECTED,
                message = "Duplicate requestId '$requestId' conflicts with an existing operation fingerprint",
                executionState = ExecutionState.NOT_STARTED,
            ),
        )

    private fun outcomeUnknownEnvelope(requestId: String, existingError: BridgeError?): ResponseEnvelope {
        val error = existingError?.copy(
            code = ErrorCode.OUTCOME_UNKNOWN,
            retryable = false,
            executionState = ExecutionState.OUTCOME_UNKNOWN,
        ) ?: toBridgeError(
            code = ErrorCode.OUTCOME_UNKNOWN,
            message = "Request '$requestId' has an unknown outcome and must be reconciled before retry",
            executionState = ExecutionState.OUTCOME_UNKNOWN,
        )
        return ResponseEnvelope(
            requestId = requestId,
            state = RequestState.OUTCOME_UNKNOWN,
            error = error,
        )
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
    suspend fun cancel(requestId: String): CancelResult = try {
        cancelOrThrow(requestId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        CancelResult.NotFound
    }

    private suspend fun cancelOrThrow(requestId: String): CancelResult {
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
            val nowMillis = clock.nowMillis()
            val records = requestStore.cancelOwnedInStates(owner, UNDISPATCHED, nowMillis)
            records.forEach { record ->
                awaitingApproval.remove(record.requestId)
                if (record.fingerprint.isNotEmpty()) {
                    runCatching { duplicateDetector.releaseBeforeDispatch(record.requestId, record.fingerprint) }
                }
            }
            for (record in records) {
                auditCancelled(record)
            }
            records.map { it.requestId }
        }
        // Ends the wait for approval, or the work that follows it.
        cancelled.forEach { jobs[it]?.cancel() }
        return cancelled.size
    }

    /**
     * [cancel] for an agent: another owner's request is reported as unknown. A storage failure
     * is thrown, so that it is never mistaken for an unknown request.
     */
    suspend fun cancel(requestId: String, owner: String): CancelResult =
        if (isOwnedBy(requestId, owner)) cancelOrThrow(requestId) else CancelResult.NotFound

    /**
     * The state and error of [requestId], or null if unknown or not [owner]'s. A storage failure
     * is thrown, so that it is never mistaken for an unknown request.
     */
    suspend fun status(requestId: String, owner: String): StatusView? = mutex.withLock {
        requestStore.find(requestId)
            ?.takeIf { it.owner == owner }
            ?.let { StatusView(it.state, it.terminalError) }
    }

    private suspend fun isOwnedBy(requestId: String, owner: String): Boolean =
        mutex.withLock { requestStore.find(requestId)?.owner == owner }

    private suspend fun markCancelled(requestId: String): CancelResult =
        mutex.withLock {
            if (requestId.isBlank()) return@withLock CancelResult.NotFound
            val current = requestStore.find(requestId) ?: return@withLock CancelResult.NotFound
            if (current.state == RequestState.CANCELLED) {
                return@withLock CancelResult.Ok(RequestState.CANCELLED)
            }
            val cancelledAt = clock.nowMillis()
            if (current.state.canTransitionTo(RequestState.CANCELLED) &&
                requestStore.compareAndSetState(
                    requestId = requestId,
                    expectedState = current.state,
                    nextState = RequestState.CANCELLED,
                    atMillis = cancelledAt,
                    completedAtMillis = cancelledAt,
                    terminalError = null,
                )
            ) {
                awaitingApproval.remove(requestId)
                auditCancelled(current)
                return@withLock CancelResult.Ok(RequestState.CANCELLED)
            }
            val latest = requestStore.find(requestId)?.state ?: current.state
            CancelResult.Conflict(latest)
        }

    /**
     * Returns the current [RequestState] for [requestId], or null if unknown.
     * Safe to call from any thread.
     */
    suspend fun getStatus(requestId: String): RequestState? = try {
        mutex.withLock {
            requestStore.find(requestId)?.state
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /**
     * Thread-safe snapshot check used by [com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate]
     * implementations to ensure late approval actions cannot authorize a cancelled, expired, or
     * otherwise non-awaiting request. Reads process memory only, so it is safe on the main thread;
     * an unknown request is `false` (fails closed). The persisted state is checked again before
     * any dispatch.
     */
    fun isAwaitingApproval(requestId: String): Boolean = requestId in awaitingApproval

    private fun trackApproval(requestId: String, state: RequestState) {
        if (state == RequestState.AWAITING_APPROVAL) {
            awaitingApproval.add(requestId)
        } else {
            awaitingApproval.remove(requestId)
        }
    }

    internal suspend fun getRecordForTest(requestId: String): RequestRecord? = requestStore.find(requestId)

    internal suspend fun seedStateForTest(requestId: String, state: RequestState) {
        mutex.withLock {
            val nowMillis = clock.nowMillis()
            requestStore.insert(
                RequestRecord(
                    requestId = requestId,
                    state = state,
                    createdAtMillis = nowMillis,
                    updatedAtMillis = nowMillis,
                    completedAtMillis = if (state.terminal) nowMillis else null,
                ),
            )
        }
    }

    /** Used to classify a crashed pipeline, which must finish even if the caller has gone. */
    private suspend fun safeFind(requestId: String): RequestRecord? = withContext(NonCancellable) {
        runCatching { mutex.withLock { requestStore.find(requestId) } }.getOrNull()
    }

    private fun extractTargetPath(request: RequestEnvelope): String? = when (val args = request.arguments) {
        is ReadFileArgs -> args.path
        is WriteFileArgs -> args.path
        is DeleteFileArgs -> args.path
        else -> null
    }

    private fun extractTargetBranch(request: RequestEnvelope): String? = when (val args = request.arguments) {
        is CreateBranchArgs -> args.newBranch
        is ReadFileArgs -> args.ref
        is WriteFileArgs -> args.branch
        is DeleteFileArgs -> args.branch
        is CreatePullRequestArgs -> args.head
        else -> null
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
        ErrorCode.AUTH_FAILED -> BridgeError(code, ErrorCategory.AUTHENTICATION, 401, false, executionState, message)
        ErrorCode.FORBIDDEN,
        ErrorCode.APPROVAL_DECLINED,
        ErrorCode.SESSION_LOCKED,
        ErrorCode.SESSION_SUSPENDED,
        -> BridgeError(code, ErrorCategory.AUTHORIZATION, 403, false, executionState, message)

        ErrorCode.POLICY_DENIED,
        ErrorCode.SCOPE_VIOLATION,
        ErrorCode.REPO_NOT_PRIVATE,
        -> BridgeError(code, ErrorCategory.POLICY, 403, false, executionState, message)

        ErrorCode.VALIDATION_FAILED,
        ErrorCode.UNSUPPORTED_VERSION,
        ErrorCode.EXPIRED,
        -> BridgeError(code, ErrorCategory.VALIDATION, 400, false, executionState, message)

        ErrorCode.REPLAY_DETECTED,
        ErrorCode.LINK_CONSUMED,
        ErrorCode.SEQ_INVALID,
        ErrorCode.DRAFT_HASH_MISMATCH,
        -> BridgeError(code, ErrorCategory.VALIDATION, 409, false, executionState, message)

        ErrorCode.LINK_EXPIRED -> BridgeError(code, ErrorCategory.VALIDATION, 410, false, executionState, message)
        ErrorCode.UNSUPPORTED_CONTENT -> BridgeError(code, ErrorCategory.VALIDATION, 422, false, executionState, message)
        ErrorCode.NOT_FOUND -> BridgeError(code, ErrorCategory.PROVIDER, 404, false, executionState, message)
        ErrorCode.CONFLICT -> BridgeError(code, ErrorCategory.PROVIDER, 409, false, executionState, message)
        ErrorCode.UPSTREAM_UNAVAILABLE -> BridgeError(code, ErrorCategory.PROVIDER, 503, true, executionState, message)
        ErrorCode.PAYLOAD_TOO_LARGE,
        ErrorCode.DRAFT_LIMIT,
        -> BridgeError(code, ErrorCategory.RESOURCE_LIMIT, 413, false, executionState, message)

        ErrorCode.RATE_LIMITED -> BridgeError(code, ErrorCategory.RESOURCE_LIMIT, 429, true, executionState, message)
        ErrorCode.TIMEOUT -> BridgeError(code, ErrorCategory.TRANSPORT, 504, false, executionState, message)
        ErrorCode.DEVICE_OFFLINE -> BridgeError(code, ErrorCategory.TRANSPORT, 503, true, executionState, message)
        ErrorCode.OUTCOME_UNKNOWN -> BridgeError(
            ErrorCode.OUTCOME_UNKNOWN,
            ErrorCategory.TRANSPORT,
            504,
            false,
            ExecutionState.OUTCOME_UNKNOWN,
            message,
        )
        ErrorCode.NOT_IMPLEMENTED -> BridgeError(code, ErrorCategory.INTERNAL, 501, false, executionState, message)
        ErrorCode.INTERNAL -> BridgeError(code, ErrorCategory.INTERNAL, 500, false, executionState, message)
    }

    private companion object {
        /** States before dispatch. `MANUAL_REVIEW` follows a dispatch, so it is not here. */
        val UNDISPATCHED = setOf(
            RequestState.RECEIVED,
            RequestState.AUTHORIZED,
            RequestState.AWAITING_APPROVAL,
        )
    }
}
