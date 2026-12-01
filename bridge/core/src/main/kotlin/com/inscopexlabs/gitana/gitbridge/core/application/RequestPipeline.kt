// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/application/RequestPipeline.kt
package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PathNormalizationResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PathNormalizer
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Request pipeline with B7 write serialization and the agent [RequestGuard] (S5).
 *
 * The caller must inject the shared [WriteCoordinator] from the application
 * composition root. All write dispatches for an identical repository/target
 * are serialized before reaching the GitHub adapter.
 *
 * Standard 2 – Stage 4: The pipeline runs in the caller's scope and launches
 *                       nothing of its own. Every step checks for cancellation
 *                       before it acts, a cancelled dispatch propagates as
 *                       cancellation rather than as a mapped failure, and the
 *                       write lock is released by the coordinator when the
 *                       dispatch ends. The clock is injected, so the expiry
 *                       checks read no hidden wall clock.
 * Standard 2 – Stage 5: The policy engine, the approval gate, the GitHub
 *                       adapter, the audit sink, the write coordinator and the
 *                       clock are constructor-injected, so every branch of the
 *                       pipeline is driven in tests by fakes rather than by a
 *                       live GitHub or a real clock.
 */
class RequestPipeline(
    private val policyEngine: PolicyEngine,
    private val approvalGate: ApprovalGate,
    private val githubAdapter: GitHubAdapter,
    private val auditSink: AuditSink,
    private val writeCoordinator: WriteCoordinator,
    private val clock: ClockPort,
    private val pathNormalizer: PathNormalizer = PathNormalizer(),
    private val sessionActiveProvider: () -> Boolean = { false },
    private val sessionExpiresAtMillisProvider: () -> Long? = { null },
) {

    enum class TransitionOutcome {
        APPLIED,
        CANCELLED,
        EXPIRED,
        REJECTED_INVALID_STATE,
    }

    sealed class PipelineResult {
        data class Continue(val state: RequestState) : PipelineResult()
        data class Reject(val reason: String, val errorCode: ErrorCode) : PipelineResult()
        data class Expire(val reason: String = "Request expired") : PipelineResult()
        data class Cancelled(val reason: String = "Request cancelled") : PipelineResult()
        data class Fail(
            val reason: String,
            val errorCode: ErrorCode,
            val error: BridgeError? = null,
        ) : PipelineResult()
        data class OutcomeUnknown(
            val reason: String,
            val error: BridgeError? = null,
        ) : PipelineResult()
        data class Success(val result: ToolResult) : PipelineResult()
    }

    suspend fun execute(
        request: RequestEnvelope,
        onStateChange: suspend (RequestState) -> Unit = {},
    ): PipelineResult = executeChecked(request) { nextState ->
        onStateChange(nextState)
        TransitionOutcome.APPLIED
    }

    /**
     * @param guard narrows an agent request. Null is for operator requests only (bootstrap);
     *              agent requests enter through [BridgeService], which requires one.
     */
    suspend fun executeChecked(
        request: RequestEnvelope,
        guard: RequestGuard? = null,
        transition: suspend (RequestState) -> TransitionOutcome,
    ): PipelineResult {
        currentCoroutineContext().ensureActive()

        val validation = validateEnvelope(request)
        if (validation != null) return validation

        val acceptedAtMillis = clock.nowMillis()
        if (request.isExpired(acceptedAtMillis)) {
            return PipelineResult.Expire("Request expired")
        }

        val rawPath = extractPath(request)
        val canonicalPath = if (rawPath != null) {
            when (val normalized = pathNormalizer.normalize(rawPath)) {
                is PathNormalizationResult.Normalized -> normalized.path
                is PathNormalizationResult.Rejected ->
                    return PipelineResult.Reject(normalized.reason, normalized.errorCode)
            }
        } else {
            null
        }

        // The guard runs first, so it can refuse before any other rule.
        val permit = when (val decision = guard?.check(request, canonicalPath)) {
            null -> GuardDecision.Permit()
            is GuardDecision.Permit -> decision
            is GuardDecision.Deny -> return PipelineResult.Reject(decision.reason, decision.errorCode)
        }

        val policyDecision = policyEngine.evaluate(
            request = request,
            canonicalPath = canonicalPath,
            sessionActive = guard != null || sessionActiveProvider(),
        )
        currentCoroutineContext().ensureActive()
        if (!policyDecision.allowed) {
            return PipelineResult.Reject(policyDecision.reason, policyDecision.errorCode)
        }
        val admission = guard?.admit(request)
        if (admission is GuardDecision.Deny) {
            return PipelineResult.Reject(admission.reason, admission.errorCode)
        }

        if (request.isExpired(clock.nowMillis())) {
            return PipelineResult.Expire("Request expired")
        }
        when (transition(RequestState.AUTHORIZED)) {
            TransitionOutcome.APPLIED -> Unit
            TransitionOutcome.CANCELLED -> return PipelineResult.Cancelled()
            TransitionOutcome.EXPIRED -> return PipelineResult.Expire("Request expired")
            TransitionOutcome.REJECTED_INVALID_STATE ->
                return PipelineResult.Reject("Request is no longer eligible for execution", ErrorCode.CONFLICT)
        }

        if (policyDecision.requiresApproval || permit.requiresApproval) {
            currentCoroutineContext().ensureActive()
            if (request.isExpired(clock.nowMillis())) {
                return PipelineResult.Expire("Request expired")
            }
            when (transition(RequestState.AWAITING_APPROVAL)) {
                TransitionOutcome.APPLIED -> Unit
                TransitionOutcome.CANCELLED -> return PipelineResult.Cancelled()
                TransitionOutcome.EXPIRED -> return PipelineResult.Expire("Request expired")
                TransitionOutcome.REJECTED_INVALID_STATE ->
                    return PipelineResult.Reject("Request is no longer eligible for approval", ErrorCode.CONFLICT)
            }
            val approvalResult = approvalGate.requestApproval(
                request = request,
                reason = policyDecision.reason.ifBlank { "Every agent change needs approval" },
                acceptedAtMillis = acceptedAtMillis,
                sessionExpiresAtMillis = listOfNotNull(
                    sessionExpiresAtMillisProvider(),
                    permit.sessionExpiresAtMillis,
                ).minOrNull(),
            )
            currentCoroutineContext().ensureActive()
            when (approvalResult) {
                ApprovalResult.APPROVED -> Unit
                ApprovalResult.DENIED ->
                    return PipelineResult.Reject("Approval denied", ErrorCode.APPROVAL_DECLINED)
                ApprovalResult.TIMED_OUT -> {
                    if (request.isExpired(clock.nowMillis())) {
                        return PipelineResult.Expire("Request expired while awaiting approval")
                    }
                    return PipelineResult.Reject("Approval timed out", ErrorCode.TIMEOUT)
                }
                ApprovalResult.EXPIRED ->
                    return PipelineResult.Expire("Request expired while awaiting approval")
                ApprovalResult.DUPLICATE_CONFLICT ->
                    return PipelineResult.Reject(
                        "Duplicate pending approval request '${request.requestId}'",
                        ErrorCode.CONFLICT,
                    )
            }
        }

        currentCoroutineContext().ensureActive()
        if (request.isExpired(clock.nowMillis())) {
            return PipelineResult.Expire("Request expired")
        }
        val recheck = guard?.check(request, canonicalPath)
        if (recheck is GuardDecision.Deny) {
            return PipelineResult.Reject(recheck.reason, recheck.errorCode)
        }
        when (transition(RequestState.EXECUTING)) {
            TransitionOutcome.APPLIED -> Unit
            TransitionOutcome.CANCELLED -> return PipelineResult.Cancelled()
            TransitionOutcome.EXPIRED -> return PipelineResult.Expire("Request expired")
            TransitionOutcome.REJECTED_INVALID_STATE ->
                return PipelineResult.Reject("Request is no longer eligible for dispatch", ErrorCode.CONFLICT)
        }

        val dispatchResult = try {
            dispatchWithWriteSerialization(request, canonicalPath, guard)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (refused: DispatchRefused) {
            // Nothing was sent, so this is a known failure and not an unknown outcome.
            return PipelineResult.Fail(
                refused.denial.reason,
                refused.denial.errorCode,
                BridgeError(
                    code = refused.denial.errorCode,
                    category = ErrorCategory.AUTHORIZATION,
                    httpStatus = 403,
                    retryable = false,
                    executionState = ExecutionState.NOT_STARTED,
                    message = refused.denial.reason,
                ),
            )
        } catch (failure: IllegalArgumentException) {
            return PipelineResult.Fail(
                failure.message ?: "Invalid write target",
                ErrorCode.VALIDATION_FAILED,
            )
        } catch (failure: BridgeException) {
            if (failure.error.code == ErrorCode.OUTCOME_UNKNOWN ||
                failure.error.executionState == ExecutionState.OUTCOME_UNKNOWN
            ) {
                return PipelineResult.OutcomeUnknown(failure.error.message, failure.error)
            }
            return PipelineResult.Fail(failure.error.message, failure.error.code, failure.error)
        } catch (failure: Exception) {
            val detail = failure.message ?: failure::class.simpleName ?: "unknown error"
            if (request.operation.mutating) {
                return PipelineResult.OutcomeUnknown(
                    "Upstream mutation outcome unknown after transport failure: $detail",
                )
            }
            return PipelineResult.Fail(
                "GitHub dispatch failed: $detail",
                ErrorCode.UPSTREAM_UNAVAILABLE,
            )
        }

        try {
            auditSink.record(request, dispatchResult)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (request.operation.mutating) {
                return PipelineResult.OutcomeUnknown("Audit recording failed after mutating dispatch")
            }
            return PipelineResult.Fail(
                "Audit recording failed",
                ErrorCode.INTERNAL,
            )
        }

        return PipelineResult.Success(guard?.filter(dispatchResult) ?: dispatchResult)
    }

    /**
     * Write operations acquire a per-repository/per-target lock around the
     * complete upstream mutation. Read-only and unrelated operations do not.
     */
    private suspend fun dispatchWithWriteSerialization(
        request: RequestEnvelope,
        canonicalPath: String?,
        guard: RequestGuard?,
    ): ToolResult = when (val args = request.arguments) {
        is WriteFileArgs -> writeCoordinator.serialize(
            repo = args.repo,
            path = requireNotNull(canonicalPath) { "Write path was not canonicalized" },
        ) {
            dispatchChecked(request, canonicalPath, guard)
        }

        is DeleteFileArgs -> writeCoordinator.serialize(
            repo = args.repo,
            path = requireNotNull(canonicalPath) { "Delete path was not canonicalized" },
        ) {
            dispatchChecked(request, canonicalPath, guard)
        }

        is CreateBranchArgs -> writeCoordinator.serialize(
            repo = args.repo,
            path = "@refs/heads/${args.newBranch}",
        ) {
            dispatchChecked(request, canonicalPath, guard)
        }

        else -> dispatchChecked(request, canonicalPath, guard)
    }

    /** The last check, made after any wait for the write lock. */
    private suspend fun dispatchChecked(
        request: RequestEnvelope,
        canonicalPath: String?,
        guard: RequestGuard?,
    ): ToolResult {
        if (guard != null) {
            val decision = try {
                guard.check(request, canonicalPath)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                GuardDecision.Deny(ErrorCode.INTERNAL, "The access check failed before dispatch")
            }
            if (decision is GuardDecision.Deny) throw DispatchRefused(decision)
        }
        return githubAdapter.dispatch(request, canonicalPath)
    }

    private fun validateEnvelope(request: RequestEnvelope): PipelineResult.Reject? {
        if (request.requestId.isBlank()) {
            return PipelineResult.Reject("Request ID is blank", ErrorCode.VALIDATION_FAILED)
        }
        if (request.arguments.repo.isBlank()) {
            return PipelineResult.Reject("Repository name is blank", ErrorCode.VALIDATION_FAILED)
        }
        return null
    }

    private fun extractPath(request: RequestEnvelope): String? = when (val args = request.arguments) {
        is ReadFileArgs -> if (request.operation == ToolOperation.READ_FILE) args.path else null
        is WriteFileArgs -> if (request.operation == ToolOperation.WRITE_FILE) args.path else null
        is DeleteFileArgs -> if (request.operation == ToolOperation.DELETE_FILE) args.path else null
        else -> null
    }

    private class DispatchRefused(val denial: GuardDecision.Deny) : RuntimeException(denial.reason)
}

/** Implemented by the GitHub adapter module. */
interface GitHubAdapter {
    suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult
}

/** Implemented by the storage/audit module. */
interface AuditSink {
    suspend fun record(request: RequestEnvelope, result: ToolResult)
}
