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
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.effectiveEndToEndDeadlineMillis
import com.inscopexlabs.gitana.gitbridge.core.limits.effectiveExecutionDeadlineMillis
import com.inscopexlabs.gitana.gitbridge.core.limits.exceedsRequestSizeLimit
import com.inscopexlabs.gitana.gitbridge.core.limits.exceedsResponseSizeLimit
import com.inscopexlabs.gitana.gitbridge.core.policy.PathNormalizationResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PathNormalizer
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.policy.RepoCanonicalizationResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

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
 *                       checks read no hidden wall clock. A request guard is asked
 *                       again after every wait: after approval, after the write
 *                       lock and, for a read, before its result is released.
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
    private val resourceLimits: ResourceLimits = ResourceLimits.DEFAULT,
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

    internal fun validateRequestEnvelope(request: RequestEnvelope): PipelineResult.Reject? =
        validateEnvelope(request)

    internal fun normalizeTargetPathOrNull(request: RequestEnvelope): String? {
        val rawPath = extractPath(request) ?: return null
        return when (val normalized = pathNormalizer.normalize(rawPath)) {
            is PathNormalizationResult.Normalized -> normalized.path
            is PathNormalizationResult.Rejected -> null
        }
    }

    /**
     * Authorizes a cached duplicate replay against [guard] and [policyEngine] (`RTB-45`) without
     * consuming mutation quota, prompting approval, or dispatching to GitHub.
     */
    internal suspend fun authorizeReplay(
        request: RequestEnvelope,
        canonicalPath: String?,
        guard: RequestGuard,
    ): PipelineResult.Reject? {
        currentCoroutineContext().ensureActive()
        validateEnvelope(request)?.let { return it }

        val effectivePath = if (extractPath(request) != null) {
            when (val normalized = pathNormalizer.normalize(extractPath(request)!!)) {
                is PathNormalizationResult.Normalized -> normalized.path
                is PathNormalizationResult.Rejected ->
                    return PipelineResult.Reject(normalized.reason, normalized.errorCode)
            }
        } else {
            canonicalPath
        }

        val guardDecision = try {
            guard.check(request, effectivePath)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            GuardDecision.Deny(ErrorCode.INTERNAL, "The access check failed during replay")
        }
        if (guardDecision is GuardDecision.Deny) {
            return PipelineResult.Reject(guardDecision.reason, guardDecision.errorCode)
        }

        val policyDecision = try {
            policyEngine.evaluate(
                request = request,
                canonicalPath = effectivePath,
                sessionActive = true,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return PipelineResult.Reject("Policy evaluation failed during replay", ErrorCode.INTERNAL)
        }
        currentCoroutineContext().ensureActive()
        if (!policyDecision.allowed) {
            return PipelineResult.Reject(policyDecision.reason, policyDecision.errorCode)
        }
        return null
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

        if (exceedsRequestSizeLimit(request, resourceLimits.maxRequestBytes)) {
            return PipelineResult.Reject(
                "Request payload exceeds the ${resourceLimits.maxRequestBytes} byte ceiling",
                ErrorCode.PAYLOAD_TOO_LARGE,
            )
        }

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

        val effectiveSessionExpiry = listOfNotNull(
            sessionExpiresAtMillisProvider(),
            permit.sessionExpiresAtMillis,
        ).minOrNull()
        val e2eDeadlineMillis = resourceLimits.effectiveEndToEndDeadlineMillis(
            request = request,
            acceptedAtMillis = acceptedAtMillis,
            sessionExpiresAtMillis = effectiveSessionExpiry,
        )

        val preAuthNow = clock.nowMillis()
        if (request.isExpired(preAuthNow)) {
            return PipelineResult.Expire("Request expired")
        }
        if (preAuthNow >= e2eDeadlineMillis) {
            return timeoutFail("Request exceeded end-to-end deadline before authorization", ExecutionState.NOT_STARTED)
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
            val preApprovalNow = clock.nowMillis()
            if (request.isExpired(preApprovalNow)) {
                return PipelineResult.Expire("Request expired")
            }
            if (preApprovalNow >= e2eDeadlineMillis) {
                return timeoutFail("Request exceeded end-to-end deadline before approval", ExecutionState.NOT_STARTED)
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
                sessionExpiresAtMillis = effectiveSessionExpiry,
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
        val execStartMillis = clock.nowMillis()
        if (request.isExpired(execStartMillis)) {
            return PipelineResult.Expire("Request expired")
        }
        val dispatchDeadlineMillis = resourceLimits.effectiveExecutionDeadlineMillis(
            executionStartedAtMillis = execStartMillis,
            endToEndDeadlineMillis = e2eDeadlineMillis,
            requestExpiresAtMillis = request.expiresAtMillis,
        )
        if (execStartMillis >= dispatchDeadlineMillis) {
            return timeoutFail(
                "Request exceeded end-to-end deadline before execution",
                ExecutionState.NOT_STARTED,
            )
        }
        val recheck = guard?.check(request, canonicalPath)
        if (recheck is GuardDecision.Deny) {
            return PipelineResult.Reject(recheck.reason, recheck.errorCode)
        }
        if (request.operation.mutating) {
            // Nothing has been sent, so a refusal here is a known failure that is safe to retry.
            try {
                auditSink.ensureAvailable()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return PipelineResult.Fail(
                    "Audit storage is unavailable, so the change was not sent",
                    ErrorCode.INTERNAL,
                    BridgeError(
                        code = ErrorCode.INTERNAL,
                        category = ErrorCategory.INTERNAL,
                        httpStatus = 503,
                        retryable = true,
                        executionState = ExecutionState.NOT_STARTED,
                        message = "Audit storage is unavailable, so the change was not sent",
                    ),
                )
            }
        }
        when (transition(RequestState.EXECUTING)) {
            TransitionOutcome.APPLIED -> Unit
            TransitionOutcome.CANCELLED -> return PipelineResult.Cancelled()
            TransitionOutcome.EXPIRED -> return PipelineResult.Expire("Request expired")
            TransitionOutcome.REJECTED_INVALID_STATE ->
                return PipelineResult.Reject("Request is no longer eligible for dispatch", ErrorCode.CONFLICT)
        }

        val dispatchedToAdapter = AtomicBoolean(false)
        val remainingExecMillis = dispatchDeadlineMillis - execStartMillis
        val dispatchResult = try {
            val completed = withTimeoutOrNull(remainingExecMillis) {
                dispatchWithWriteSerialization(
                    request = request,
                    canonicalPath = canonicalPath,
                    guard = guard,
                    deadlineMillis = dispatchDeadlineMillis,
                    dispatchedToAdapter = dispatchedToAdapter,
                )
            }
            currentCoroutineContext().ensureActive()
            completed ?: run {
                if (dispatchedToAdapter.get() && request.operation.mutating) {
                    return PipelineResult.OutcomeUnknown(
                        "Execution timed out after mutating dispatch may have occurred",
                        BridgeError(
                            code = ErrorCode.OUTCOME_UNKNOWN,
                            category = ErrorCategory.TRANSPORT,
                            httpStatus = 504,
                            retryable = false,
                            executionState = ExecutionState.OUTCOME_UNKNOWN,
                            message = "Execution timed out after mutating dispatch may have occurred",
                        ),
                    )
                }
                return timeoutFail(
                    "Request exceeded execution deadline",
                    if (dispatchedToAdapter.get()) ExecutionState.FAILED else ExecutionState.NOT_STARTED,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (timeoutBeforeSend: DispatchTimeoutBeforeSend) {
            return timeoutFail(
                timeoutBeforeSend.message ?: "Request exceeded execution deadline before dispatch",
                ExecutionState.NOT_STARTED,
            )
        } catch (refused: DispatchRefused) {
            // Nothing was sent, so this is a known failure and not an unknown outcome.
            return refusedByGuard(refused.denial, ExecutionState.NOT_STARTED)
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

        // A read changes nothing, so one whose session ended or paused while it was in flight is
        // withheld. A change that was sent is never recalled: its outcome is reported (S5, S6).
        if (guard != null && !request.operation.mutating) {
            currentCoroutineContext().ensureActive()
            val release = checkSafely(guard, request, canonicalPath, "The access check failed before release")
            if (release is GuardDecision.Deny) return refusedByGuard(release, ExecutionState.FAILED)
        }

        if (exceedsResponseSizeLimit(dispatchResult, resourceLimits.maxResponseBytes)) {
            return PipelineResult.Fail(
                "Response payload exceeds the ${resourceLimits.maxResponseBytes} byte ceiling",
                ErrorCode.PAYLOAD_TOO_LARGE,
                BridgeError(
                    code = ErrorCode.PAYLOAD_TOO_LARGE,
                    category = ErrorCategory.RESOURCE_LIMIT,
                    httpStatus = 413,
                    retryable = false,
                    executionState = ExecutionState.FAILED,
                    message = "Response payload exceeds the ${resourceLimits.maxResponseBytes} byte ceiling",
                ),
            )
        }

        try {
            auditSink.record(request, dispatchResult, canonicalPath)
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
        deadlineMillis: Long,
        dispatchedToAdapter: AtomicBoolean,
    ): ToolResult = when (val args = request.arguments) {
        is WriteFileArgs -> writeCoordinator.serialize(
            repo = canonicalRepo(args.repo),
            path = requireNotNull(canonicalPath) { "Write path was not canonicalized" },
        ) {
            dispatchChecked(request, canonicalPath, guard, deadlineMillis, dispatchedToAdapter)
        }

        is DeleteFileArgs -> writeCoordinator.serialize(
            repo = canonicalRepo(args.repo),
            path = requireNotNull(canonicalPath) { "Delete path was not canonicalized" },
        ) {
            dispatchChecked(request, canonicalPath, guard, deadlineMillis, dispatchedToAdapter)
        }

        is CreateBranchArgs -> writeCoordinator.serialize(
            repo = canonicalRepo(args.repo),
            path = "@refs/heads/${args.newBranch.removePrefix("refs/heads/")}",
        ) {
            dispatchChecked(request, canonicalPath, guard, deadlineMillis, dispatchedToAdapter)
        }

        else -> dispatchChecked(request, canonicalPath, guard, deadlineMillis, dispatchedToAdapter)
    }

    private fun canonicalRepo(rawRepo: String): String =
        when (val result = RepositoryAllowList.canonicalize(rawRepo)) {
            is RepoCanonicalizationResult.Canonical -> result.canonicalName
            is RepoCanonicalizationResult.Rejected -> rawRepo
        }

    /** The last check, made after any wait for the write lock. */
    private suspend fun dispatchChecked(
        request: RequestEnvelope,
        canonicalPath: String?,
        guard: RequestGuard?,
        deadlineMillis: Long,
        dispatchedToAdapter: AtomicBoolean,
    ): ToolResult {
        currentCoroutineContext().ensureActive()
        val nowMillis = clock.nowMillis()
        if (request.isExpired(nowMillis)) {
            throw DispatchRefused(GuardDecision.Deny(ErrorCode.EXPIRED, "Request expired while waiting to dispatch"))
        }
        if (nowMillis >= deadlineMillis) {
            throw DispatchTimeoutBeforeSend("Request exceeded deadline while waiting to dispatch")
        }
        if (guard != null) {
            val decision = checkSafely(guard, request, canonicalPath, "The access check failed before dispatch")
            if (decision is GuardDecision.Deny) throw DispatchRefused(decision)
        }
        dispatchedToAdapter.set(true)
        return githubAdapter.dispatch(request, canonicalPath, deadlineMillis)
    }

    /** [RequestGuard.check], with a guard that throws counted as a refusal. */
    private fun checkSafely(
        guard: RequestGuard,
        request: RequestEnvelope,
        canonicalPath: String?,
        failureReason: String,
    ): GuardDecision = try {
        guard.check(request, canonicalPath)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        GuardDecision.Deny(ErrorCode.INTERNAL, failureReason)
    }

    private fun refusedByGuard(denial: GuardDecision.Deny, executionState: ExecutionState): PipelineResult.Fail {
        val category = when (denial.errorCode) {
            ErrorCode.EXPIRED, ErrorCode.VALIDATION_FAILED -> ErrorCategory.VALIDATION
            ErrorCode.POLICY_DENIED, ErrorCode.SCOPE_VIOLATION, ErrorCode.REPO_NOT_PRIVATE -> ErrorCategory.POLICY
            ErrorCode.AUTH_FAILED -> ErrorCategory.AUTHENTICATION
            else -> ErrorCategory.AUTHORIZATION
        }
        val httpStatus = when (denial.errorCode) {
            ErrorCode.EXPIRED, ErrorCode.VALIDATION_FAILED -> 400
            ErrorCode.AUTH_FAILED -> 401
            else -> 403
        }
        return PipelineResult.Fail(
            denial.reason,
            denial.errorCode,
            BridgeError(
                code = denial.errorCode,
                category = category,
                httpStatus = httpStatus,
                retryable = false,
                executionState = executionState,
                message = denial.reason,
            ),
        )
    }

    private fun timeoutFail(
        message: String,
        executionState: ExecutionState,
    ): PipelineResult.Fail = PipelineResult.Fail(
        reason = message,
        errorCode = ErrorCode.TIMEOUT,
        error = BridgeError(
            code = ErrorCode.TIMEOUT,
            category = ErrorCategory.TRANSPORT,
            httpStatus = 504,
            retryable = false,
            executionState = executionState,
            message = message,
        ),
    )

    private fun validateEnvelope(request: RequestEnvelope): PipelineResult.Reject? {
        if (!request.contractVersion.isCompatibleWith(ContractVersion.CURRENT)) {
            return PipelineResult.Reject(
                "Unsupported contract version '${request.contractVersion}'",
                ErrorCode.UNSUPPORTED_VERSION,
            )
        }
        if (request.requestId.isBlank()) {
            return PipelineResult.Reject("Request ID is blank", ErrorCode.VALIDATION_FAILED)
        }
        if (request.principal.id.isBlank()) {
            return PipelineResult.Reject("Principal ID is blank", ErrorCode.VALIDATION_FAILED)
        }
        if (request.arguments.repo.isBlank()) {
            return PipelineResult.Reject("Repository name is blank", ErrorCode.VALIDATION_FAILED)
        }
        val argsMatchOperation = when (request.operation) {
            ToolOperation.LIST_BRANCHES -> request.arguments is ListBranchesArgs
            ToolOperation.CREATE_BRANCH -> request.arguments is CreateBranchArgs
            ToolOperation.READ_FILE -> request.arguments is ReadFileArgs
            ToolOperation.WRITE_FILE -> request.arguments is WriteFileArgs
            ToolOperation.DELETE_FILE -> request.arguments is DeleteFileArgs
            ToolOperation.CREATE_PULL_REQUEST -> request.arguments is CreatePullRequestArgs
        }
        if (!argsMatchOperation) {
            return PipelineResult.Reject(
                "Arguments are incompatible with operation '${request.operation.wireName}'",
                ErrorCode.VALIDATION_FAILED,
            )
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
    private class DispatchTimeoutBeforeSend(message: String) : RuntimeException(message)
}

/** Implemented by the GitHub adapter module. */
interface GitHubAdapter {
    suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult

    suspend fun dispatch(
        request: RequestEnvelope,
        canonicalPath: String?,
        deadlineMillis: Long,
    ): ToolResult = dispatch(request, canonicalPath)
}

/**
 * The pipeline's audit boundary (F2). Implemented by `PipelineAuditSink` over the storage module.
 *
 * The pipeline owns the event for a successful dispatch, because a failure to write it changes the
 * outcome it reports. Every other outcome is written by the caller that finalizes the request.
 */
interface AuditSink {
    suspend fun record(request: RequestEnvelope, result: ToolResult)

    /** As [record], with the canonical path the policy checked. The default drops the path. */
    suspend fun record(request: RequestEnvelope, result: ToolResult, canonicalPath: String?) =
        record(request, result)

    /**
     * Throws if an event could not be stored now. The pipeline asks before it sends a mutating
     * request, so a change is not made while its audit record is known to be impossible.
     */
    suspend fun ensureAvailable() = Unit
}
