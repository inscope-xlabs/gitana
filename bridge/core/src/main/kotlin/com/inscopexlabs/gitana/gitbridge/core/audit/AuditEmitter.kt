package com.inscopexlabs.gitana.gitbridge.core.audit

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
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
import com.inscopexlabs.gitana.gitbridge.core.ports.AuditSinkPort
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/**
 * Builds and stores one audit event per accepted request outcome (plan task F2, RTB-09, RTB-T29).
 *
 * Who writes which event: the pipeline writes the event of a successful dispatch, strictly, through
 * [recordOrThrow]; [BridgeService] and the bootstrapper write every other outcome with [record],
 * which counts a failure and never changes the outcome.
 *
 * Standard 1 – Stage 1: turns a request and its outcome into a metadata-only [AuditEvent]:
 *                       who, what, where, the decision, the outcome, the upstream status
 *                       category, the commit SHA and the pull request number. Refusals, expiry,
 *                       cancellation, failure and an unknown outcome are all recorded.
 * Standard 1 – Stage 2: the sink and clock are injected. Production passes a
 *                       [ValidatingAuditSink] over the Room sink.
 * Standard 1 – Stage 3: no file content, branch contents or response body is read. A repository,
 *                       branch, path or commit SHA that breaks the schema or looks like a
 *                       credential is left out of the event instead of losing the whole event, and
 *                       such a request id is replaced by a digest of it. These values come from the
 *                       agent or GitHub, so none of them may decide whether a request is audited. An event the sink refuses or cannot store never
 *                       changes the outcome of a request, which has already happened: it is
 *                       counted in [failureCount] and the caller carries on.
 * Standard 2 – Stage 4: all emission and probe calls suspend cleanly in the caller's scope and
 *                       always rethrow [CancellationException] without incrementing [failureCount].
 * Standard 2 – Stage 5: pure constructor-injected [AuditSinkPort] and [ClockPort] seams.
 */
class AuditEmitter(
    private val sink: AuditSinkPort,
    private val clock: ClockPort,
) {
    private val failures = AtomicInteger()

    /** How many events were refused or could not be stored. Never decreases. */
    val failureCount: Int get() = failures.get()

    /** Throws if the sink cannot store an event now, and counts it as a failure. */
    suspend fun probe() {
        try {
            sink.probe()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failures.incrementAndGet()
            throw e
        }
    }

    /**
     * Records an outcome and lets a failure reach the caller. Used by the pipeline for the event of a
     * successful dispatch, where a failed write changes the outcome it reports. Still counted.
     */
    suspend fun recordOrThrow(
        request: RequestEnvelope,
        state: RequestState,
        result: ToolResult?,
        error: BridgeError?,
        canonicalPath: String?,
    ) {
        val event = eventFor(request, state, result, error, canonicalPath)
        try {
            sink.record(event)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failures.incrementAndGet()
            throw e
        }
    }

    /** Counts an event that could not be built, for example a cancellation with no known sender. */
    fun noteFailure() {
        failures.incrementAndGet()
    }

    /** Records the outcome of [request]; [canonicalPath] is the normalized path, if one exists. */
    suspend fun record(
        request: RequestEnvelope,
        state: RequestState,
        result: ToolResult?,
        error: BridgeError?,
        canonicalPath: String?,
    ) {
        emit(eventFor(request, state, result, error, canonicalPath))
    }

    private fun eventFor(
        request: RequestEnvelope,
        state: RequestState,
        result: ToolResult?,
        error: BridgeError?,
        canonicalPath: String?,
    ): AuditEvent {
        val args = request.arguments
        val branch = when (args) {
            is ReadFileArgs -> args.ref
            is WriteFileArgs -> args.branch
            is DeleteFileArgs -> args.branch
            is CreateBranchArgs -> args.newBranch
            is CreatePullRequestArgs -> args.head
            else -> null
        }
        val path = canonicalPath ?: when (args) {
            is ReadFileArgs -> args.path
            is WriteFileArgs -> args.path
            is DeleteFileArgs -> args.path
            else -> null
        }
        return build(
            requestId = request.requestId,
            principal = request.principal,
            operation = request.operation.wireName,
            repo = args.repo,
            branch = branch,
            path = path,
            state = state,
            result = result,
            error = error,
        )
    }

    /** Records the outcome of a request that ran through [RequestPipeline] without a service. */
    suspend fun record(request: RequestEnvelope, outcome: PipelineResult, canonicalPath: String?) {
        when (outcome) {
            is PipelineResult.Success ->
                record(request, RequestState.SUCCEEDED, outcome.result, null, canonicalPath)
            is PipelineResult.Reject -> record(request, RequestState.REJECTED, null, rejection(outcome), canonicalPath)
            is PipelineResult.Expire -> record(request, RequestState.EXPIRED, null, null, canonicalPath)
            is PipelineResult.Cancelled -> record(request, RequestState.CANCELLED, null, null, canonicalPath)
            is PipelineResult.Fail -> record(request, RequestState.FAILED, null, outcome.error, canonicalPath)
            is PipelineResult.OutcomeUnknown ->
                record(request, RequestState.OUTCOME_UNKNOWN, null, outcome.error, canonicalPath)
            is PipelineResult.Continue -> Unit
        }
    }

    /** Carries only the code of a refusal, so the event can tell a declined approval from a policy denial. */
    private fun rejection(outcome: PipelineResult.Reject): BridgeError = BridgeError(
        code = outcome.errorCode,
        category = ErrorCategory.POLICY,
        httpStatus = null,
        retryable = false,
        executionState = ExecutionState.NOT_STARTED,
        message = "rejected",
    )

    /** Records a change made to a request already in the store, for which [record] has no envelope. */
    suspend fun recordStored(
        record: RequestRecord,
        principal: Principal,
        state: RequestState,
        error: BridgeError?,
        result: ToolResult? = null,
    ) {
        emit(
            build(
                requestId = record.requestId,
                principal = principal,
                operation = record.operation,
                repo = record.repo,
                branch = record.branch,
                path = record.targetPath,
                state = state,
                result = result,
                error = error,
            ),
        )
    }

    private fun build(
        requestId: String,
        principal: Principal,
        operation: String?,
        repo: String?,
        branch: String?,
        path: String?,
        state: RequestState,
        result: ToolResult?,
        error: BridgeError?,
    ): AuditEvent {
        val dispatched = state == RequestState.SUCCEEDED ||
            state == RequestState.FAILED ||
            state == RequestState.OUTCOME_UNKNOWN
        // A status category describes GitHub's answer, so only a GitHub answer carries one. A refusal
        // made before dispatch has an HTTP status for the agent, which is not the upstream's.
        val httpStatus = error?.httpStatus
        val category = when {
            !dispatched -> null
            error != null && error.category == ErrorCategory.PROVIDER && httpStatus != null -> "${httpStatus / 100}xx"
            result != null -> "2xx"
            else -> null
        }
        val (commit, pullRequest) = when (result) {
            is ToolResult.FileWritten -> result.commitSha to null
            is ToolResult.FileDeleted -> result.commitSha to null
            is ToolResult.BranchCreated -> result.sha to null
            is ToolResult.PullRequestCreated -> null to result.number
            else -> null to null
        }
        return AuditEvent(
            timestampMillis = clock.nowMillis(),
            requestId = auditableRequestId(requestId),
            principalId = principal.id,
            transport = principal.transport,
            repo = repo?.lowercase()?.auditableIf(AuditEventValidator::isValidRepository),
            operation = operation,
            branch = branch?.auditableIf(AuditEventValidator::isValidBranch),
            path = path?.auditableIf(AuditEventValidator::isValidPath),
            decision = when {
                state == RequestState.REJECTED && error?.code == ErrorCode.APPROVAL_DECLINED -> "declined"
                state == RequestState.REJECTED && error?.code == ErrorCode.TIMEOUT -> "timed_out"
                state == RequestState.REJECTED -> "denied"
                state == RequestState.EXPIRED -> "expired"
                state == RequestState.CANCELLED -> "cancelled"
                else -> "allowed"
            },
            outcome = state.name.lowercase(),
            upstreamStatusCategory = category,
            commitSha = commit?.takeIf(AuditEventValidator::isValidCommitSha),
            pullRequestNumber = pullRequest,
        )
    }

    private fun String.auditableIf(valid: (String) -> Boolean): String? =
        takeIf { valid(it) && !AuditEventValidator.looksLikeCredential(it) }

    /** [requestId] if it can be stored as it is, otherwise a stable stand-in that carries none of it. */
    private fun auditableRequestId(requestId: String): String =
        requestId.auditableIf(AuditEventValidator::isValidRequestId)
            ?: "redacted:" + MessageDigest.getInstance("SHA-256")
                .digest(requestId.toByteArray(Charsets.UTF_8))
                .take(16)
                .joinToString("") { "%02x".format(it) }

    private suspend fun emit(event: AuditEvent) {
        try {
            sink.record(event)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failures.incrementAndGet()
        }
    }
}
