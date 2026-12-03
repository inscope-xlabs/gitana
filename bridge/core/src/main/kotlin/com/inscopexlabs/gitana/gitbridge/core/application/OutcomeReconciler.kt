// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/application/OutcomeReconciler.kt
package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.GitHubReadBackPort
import com.inscopexlabs.gitana.gitbridge.core.ports.ReadBackObservation
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.LinkedHashMap

/** Computes Git object hashes without storing raw file contents (`RTB-07`). */
object GitObjectHash {
    fun blobSha1(content: String): String {
        val bytes = content.toByteArray(StandardCharsets.UTF_8)
        val header = "blob ${bytes.size}\u0000".toByteArray(StandardCharsets.US_ASCII)
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(header)
        digest.update(bytes)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Contract-approved target metadata and expected hash/identifier needed for strictly read-only
 * reconciliation (`RTB-07`, `RTB-44`, spec 8.1 & 8.4).
 *
 * Explicitly excludes file contents and pull request body text.
 */
sealed interface ReconciliationTarget {
    val repository: String

    data class CreateBranch(
        override val repository: String,
        val baseRef: String,
        val newBranch: String,
        val expectedCommitSha: String? = null,
    ) : ReconciliationTarget

    data class WriteFile(
        override val repository: String,
        val path: String,
        val branch: String,
        val expectedBlobSha: String,
        val priorBlobSha: String? = null,
    ) : ReconciliationTarget

    data class DeleteFile(
        override val repository: String,
        val path: String,
        val branch: String,
        val priorBlobSha: String? = null,
    ) : ReconciliationTarget

    data class CreatePullRequest(
        override val repository: String,
        val head: String,
        val base: String,
        val expectedTitle: String? = null,
        val pullRequestNumber: Int? = null,
    ) : ReconciliationTarget

    companion object {
        /** Builds a bounded, content-free reconciliation target from [request]. */
        fun fromRequest(
            request: RequestEnvelope,
            canonicalPath: String? = null,
            resolvedBaseSha: String? = null,
            priorFileBlobSha: String? = null,
        ): ReconciliationTarget? = when (val args = request.arguments) {
            is CreateBranchArgs -> CreateBranch(
                repository = args.repo,
                baseRef = args.base.removePrefix("refs/heads/"),
                newBranch = args.newBranch.removePrefix("refs/heads/"),
                expectedCommitSha = resolvedBaseSha,
            )
            is WriteFileArgs -> WriteFile(
                repository = args.repo,
                path = canonicalPath ?: args.path,
                branch = args.branch.removePrefix("refs/heads/"),
                expectedBlobSha = GitObjectHash.blobSha1(args.content),
                priorBlobSha = priorFileBlobSha,
            )
            is DeleteFileArgs -> DeleteFile(
                repository = args.repo,
                path = canonicalPath ?: args.path,
                branch = args.branch.removePrefix("refs/heads/"),
                priorBlobSha = priorFileBlobSha,
            )
            is CreatePullRequestArgs -> CreatePullRequest(
                repository = args.repo,
                head = args.head.removePrefix("refs/heads/"),
                base = args.base.removePrefix("refs/heads/"),
                expectedTitle = args.title,
            )
            else -> null
        }
    }
}

/**
 * Outcome of reconciling a request in [RequestState.OUTCOME_UNKNOWN] or [RequestState.MANUAL_REVIEW]
 * strictly via C1 read-back (`RTB-43`, `RTB-44`, A3 lifecycle).
 */
sealed interface ReconciliationResult {
    data class ResolvedSucceeded(val result: ToolResult) : ReconciliationResult
    data class ResolvedFailed(val error: BridgeError) : ReconciliationResult
    data class NeedsManualReview(
        val error: BridgeError,
        val observedMismatch: Boolean = false,
    ) : ReconciliationResult
    data class AlreadyTerminal(
        val state: RequestState,
        val error: BridgeError? = null,
    ) : ReconciliationResult
    data class InProgress(val state: RequestState) : ReconciliationResult
    data object NotFound : ReconciliationResult
}

/**
 * Resolves `OUTCOME_UNKNOWN` and `MANUAL_REVIEW` mutations by strictly read-only upstream
 * read-back through [GitHubReadBackPort], never by blind replay (`RTB-43`, `RTB-44`, spec 8.4).
 *
 * State transitions adhere strictly to A3 (`RequestState` / `lifecycle.v1.json`):
 * - `OUTCOME_UNKNOWN -> RECONCILING -> SUCCEEDED | FAILED | MANUAL_REVIEW`
 * - `MANUAL_REVIEW -> SUCCEEDED | FAILED` (or stays `MANUAL_REVIEW` when inconclusive)
 * - Terminal states return idempotently without contacting upstream.
 *
 * Standard 2 – Stage 4: Runs cleanly in the caller's coroutine scope without spawning scopes;
 * cancellation during `RECONCILING` marks `MANUAL_REVIEW` under `NonCancellable` and rethrows.
 * Standard 2 – Stage 5: [requestStore], [readBackPort], and [clock] are constructor-injected.
 */
class OutcomeReconciler(
    private val requestStore: RequestStorePort,
    private val readBackPort: GitHubReadBackPort,
    private val clock: ClockPort,
    private val maxCachedTargets: Int = DEFAULT_MAX_CACHED_TARGETS,
) {
    private val pendingTargets = LinkedHashMap<String, ReconciliationTarget>()

    init {
        require(maxCachedTargets > 0) { "maxCachedTargets must be positive" }
    }

    /**
     * Stores a content-free [ReconciliationTarget] (hashes and target identifiers only) in
     * process memory for immediate or deferred reconciliation.
     */
    @Synchronized
    fun rememberTarget(requestId: String, target: ReconciliationTarget) {
        if (requestId.isBlank()) return
        if (pendingTargets.containsKey(requestId)) {
            pendingTargets.remove(requestId)
        } else if (pendingTargets.size >= maxCachedTargets) {
            val oldestKey = pendingTargets.entries.firstOrNull()?.key
            if (oldestKey != null) pendingTargets.remove(oldestKey)
        }
        pendingTargets[requestId] = target
    }

    @Synchronized
    fun forgetTarget(requestId: String) {
        pendingTargets.remove(requestId)
    }

    @Synchronized
    private fun cachedTarget(requestId: String): ReconciliationTarget? = pendingTargets[requestId]

    /**
     * Reconciles [requestId] using [target] (or a cached/metadata-derived target if omitted).
     * Safe and idempotent across repeated invocations.
     */
    suspend fun reconcile(
        requestId: String,
        target: ReconciliationTarget? = null,
    ): ReconciliationResult {
        if (requestId.isBlank()) return ReconciliationResult.NotFound

        val initial = try {
            requestStore.find(requestId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return ReconciliationResult.NeedsManualReview(
                manualReviewError(
                    code = ErrorCode.INTERNAL,
                    message = "Request storage failed before reconciliation: ${e.message ?: "unknown"}",
                    retryable = false,
                ),
            )
        } ?: return ReconciliationResult.NotFound

        if (initial.state.terminal) {
            forgetTarget(requestId)
            return ReconciliationResult.AlreadyTerminal(initial.state, initial.terminalError)
        }

        val workingState = when (initial.state) {
            RequestState.OUTCOME_UNKNOWN -> {
                val moved = try {
                    requestStore.compareAndSetState(
                        requestId = requestId,
                        expectedState = RequestState.OUTCOME_UNKNOWN,
                        nextState = RequestState.RECONCILING,
                        atMillis = clock.nowMillis(),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    return ReconciliationResult.NeedsManualReview(
                        manualReviewError(
                            code = ErrorCode.INTERNAL,
                            message = "Failed to enter RECONCILING state: ${e.message ?: "unknown"}",
                            retryable = false,
                        ),
                    )
                }
                if (!moved) {
                    val refreshed = runCatching { requestStore.find(requestId) }.getOrNull()
                        ?: return ReconciliationResult.NotFound
                    return if (refreshed.state.terminal) {
                        forgetTarget(requestId)
                        ReconciliationResult.AlreadyTerminal(refreshed.state, refreshed.terminalError)
                    } else {
                        ReconciliationResult.InProgress(refreshed.state)
                    }
                }
                RequestState.RECONCILING
            }
            RequestState.MANUAL_REVIEW -> RequestState.MANUAL_REVIEW
            RequestState.RECONCILING,
            RequestState.RECEIVED,
            RequestState.AUTHORIZED,
            RequestState.AWAITING_APPROVAL,
            RequestState.EXECUTING,
            -> return ReconciliationResult.InProgress(initial.state)
            else -> return ReconciliationResult.AlreadyTerminal(initial.state, initial.terminalError)
        }

        val resolvedTarget = target ?: cachedTarget(requestId)
        val verdict = try {
            if (resolvedTarget != null) {
                evaluateTarget(resolvedTarget)
            } else {
                evaluatePersistedRecordWithoutExpectedTarget(initial)
            }
        } catch (cancelled: CancellationException) {
            if (workingState == RequestState.RECONCILING) {
                withContext(NonCancellable) {
                    runCatching {
                        requestStore.compareAndSetState(
                            requestId = requestId,
                            expectedState = RequestState.RECONCILING,
                            nextState = RequestState.MANUAL_REVIEW,
                            atMillis = clock.nowMillis(),
                            completedAtMillis = null,
                            terminalError = manualReviewError(
                                code = ErrorCode.OUTCOME_UNKNOWN,
                                message = "Reconciliation was cancelled before upstream verification finished",
                                retryable = false,
                            ),
                        )
                    }
                }
            }
            throw cancelled
        } catch (e: Exception) {
            Verdict.ManualReview(
                error = manualReviewError(
                    code = ErrorCode.UPSTREAM_UNAVAILABLE,
                    message = "Reconciliation read-back failed unexpectedly: ${e::class.simpleName ?: "Exception"}",
                    retryable = false,
                ),
            )
        }

        // The verdict is in hand: persist it even if the caller has gone, so the record is not
        // left in RECONCILING.
        return withContext(NonCancellable) { finalizeVerdict(requestId, workingState, verdict) }
    }

    private sealed interface Verdict {
        data class Succeeded(val result: ToolResult) : Verdict
        data class Failed(val error: BridgeError) : Verdict
        data class ManualReview(
            val error: BridgeError,
            val observedMismatch: Boolean = false,
        ) : Verdict
    }

    private suspend fun evaluateTarget(target: ReconciliationTarget): Verdict = when (target) {
        is ReconciliationTarget.CreateBranch -> evaluateCreateBranch(target)
        is ReconciliationTarget.WriteFile -> evaluateWriteFile(target)
        is ReconciliationTarget.DeleteFile -> evaluateDeleteFile(target)
        is ReconciliationTarget.CreatePullRequest -> evaluateCreatePullRequest(target)
    }

    private suspend fun evaluateCreateBranch(target: ReconciliationTarget.CreateBranch): Verdict {
        return when (val branchObs = readBackPort.readBranchTip(target.repository, target.newBranch)) {
            is ReadBackObservation.Missing -> Verdict.Failed(
                failedError(
                    code = ErrorCode.NOT_FOUND,
                    message = "Branch '${target.newBranch}' does not exist; create_branch did not apply",
                ),
            )
            is ReadBackObservation.Ambiguous -> Verdict.ManualReview(
                manualReviewError(
                    code = ErrorCode.OUTCOME_UNKNOWN,
                    message = branchObs.reason,
                    retryable = false,
                ),
            )
            is ReadBackObservation.Unavailable -> Verdict.ManualReview(
                manualReviewError(
                    code = branchObs.errorCode,
                    message = "Branch reconciliation unavailable: ${branchObs.reason}",
                    retryable = branchObs.retryable,
                ),
            )
            is ReadBackObservation.Found -> {
                val expectedSha = target.expectedCommitSha ?: when (
                    val baseObs = readBackPort.readCommitSha(target.repository, target.baseRef)
                ) {
                    is ReadBackObservation.Found -> baseObs.value
                    is ReadBackObservation.Missing -> return Verdict.ManualReview(
                        manualReviewError(
                            code = ErrorCode.NOT_FOUND,
                            message = "Base branch '${target.baseRef}' could not be resolved during reconciliation",
                            retryable = false,
                        ),
                    )
                    is ReadBackObservation.Ambiguous -> return Verdict.ManualReview(
                        manualReviewError(
                            code = ErrorCode.OUTCOME_UNKNOWN,
                            message = baseObs.reason,
                            retryable = false,
                        ),
                    )
                    is ReadBackObservation.Unavailable -> return Verdict.ManualReview(
                        manualReviewError(
                            code = baseObs.errorCode,
                            message = "Base commit resolution unavailable: ${baseObs.reason}",
                            retryable = baseObs.retryable,
                        ),
                    )
                }

                if (branchObs.value.commitSha == expectedSha) {
                    Verdict.Succeeded(
                        ToolResult.BranchCreated(
                            ref = branchObs.value.ref,
                            sha = branchObs.value.commitSha,
                        ),
                    )
                } else {
                    Verdict.ManualReview(
                        error = manualReviewError(
                            code = ErrorCode.CONFLICT,
                            message = "Branch '${target.newBranch}' exists with commit '${branchObs.value.commitSha}' instead of expected '$expectedSha'",
                            retryable = false,
                        ),
                        observedMismatch = true,
                    )
                }
            }
        }
    }

    private suspend fun evaluateWriteFile(target: ReconciliationTarget.WriteFile): Verdict {
        return when (val fileObs = readBackPort.readFileState(target.repository, target.path, target.branch)) {
            is ReadBackObservation.Missing -> Verdict.Failed(
                failedError(
                    code = ErrorCode.NOT_FOUND,
                    message = "File '${target.path}' on branch '${target.branch}' was not found; write_file did not apply",
                ),
            )
            is ReadBackObservation.Ambiguous -> Verdict.ManualReview(
                manualReviewError(
                    code = ErrorCode.OUTCOME_UNKNOWN,
                    message = fileObs.reason,
                    retryable = false,
                ),
            )
            is ReadBackObservation.Unavailable -> Verdict.ManualReview(
                manualReviewError(
                    code = fileObs.errorCode,
                    message = "File reconciliation unavailable: ${fileObs.reason}",
                    retryable = fileObs.retryable,
                ),
            )
            is ReadBackObservation.Found -> {
                val observedSha = fileObs.value.blobSha
                when {
                    observedSha == target.expectedBlobSha -> {
                        val commitSha = when (
                            val branchTip = readBackPort.readBranchTip(target.repository, target.branch)
                        ) {
                            is ReadBackObservation.Found -> branchTip.value.commitSha
                            else -> observedSha
                        }
                        Verdict.Succeeded(ToolResult.FileWritten(path = target.path, commitSha = commitSha))
                    }
                    target.priorBlobSha != null && observedSha == target.priorBlobSha -> Verdict.Failed(
                        failedError(
                            code = ErrorCode.CONFLICT,
                            message = "File '${target.path}' still matches prior pre-write blob hash; write_file did not apply",
                        ),
                    )
                    else -> Verdict.ManualReview(
                        error = manualReviewError(
                            code = ErrorCode.CONFLICT,
                            message = "File '${target.path}' exists with differing blob hash '$observedSha' (expected '${target.expectedBlobSha}')",
                            retryable = false,
                        ),
                        observedMismatch = true,
                    )
                }
            }
        }
    }

    private suspend fun evaluateDeleteFile(target: ReconciliationTarget.DeleteFile): Verdict {
        return when (val fileObs = readBackPort.readFileState(target.repository, target.path, target.branch)) {
            is ReadBackObservation.Missing -> {
                when (val branchObs = readBackPort.readBranchTip(target.repository, target.branch)) {
                    is ReadBackObservation.Found -> Verdict.Succeeded(
                        ToolResult.FileDeleted(
                            path = target.path,
                            commitSha = branchObs.value.commitSha,
                        ),
                    )
                    is ReadBackObservation.Missing -> Verdict.ManualReview(
                        manualReviewError(
                            code = ErrorCode.NOT_FOUND,
                            message = "Branch '${target.branch}' was not found while verifying delete_file",
                            retryable = false,
                        ),
                    )
                    is ReadBackObservation.Ambiguous -> Verdict.ManualReview(
                        manualReviewError(
                            code = ErrorCode.OUTCOME_UNKNOWN,
                            message = branchObs.reason,
                            retryable = false,
                        ),
                    )
                    is ReadBackObservation.Unavailable -> Verdict.ManualReview(
                        manualReviewError(
                            code = branchObs.errorCode,
                            message = "Branch verification unavailable during delete_file reconciliation: ${branchObs.reason}",
                            retryable = branchObs.retryable,
                        ),
                    )
                }
            }
            is ReadBackObservation.Found -> {
                val observedSha = fileObs.value.blobSha
                if (target.priorBlobSha != null && observedSha != target.priorBlobSha) {
                    Verdict.ManualReview(
                        error = manualReviewError(
                            code = ErrorCode.CONFLICT,
                            message = "File '${target.path}' still exists with modified blob hash '$observedSha'",
                            retryable = false,
                        ),
                        observedMismatch = true,
                    )
                } else {
                    Verdict.Failed(
                        failedError(
                            code = ErrorCode.CONFLICT,
                            message = "File '${target.path}' still exists on '${target.branch}'; delete_file did not apply",
                        ),
                    )
                }
            }
            is ReadBackObservation.Ambiguous -> Verdict.ManualReview(
                manualReviewError(
                    code = ErrorCode.OUTCOME_UNKNOWN,
                    message = fileObs.reason,
                    retryable = false,
                ),
            )
            is ReadBackObservation.Unavailable -> Verdict.ManualReview(
                manualReviewError(
                    code = fileObs.errorCode,
                    message = "File reconciliation unavailable: ${fileObs.reason}",
                    retryable = fileObs.retryable,
                ),
            )
        }
    }

    private suspend fun evaluateCreatePullRequest(target: ReconciliationTarget.CreatePullRequest): Verdict {
        if (target.pullRequestNumber != null) {
            return when (val prObs = readBackPort.readPullRequest(target.repository, target.pullRequestNumber)) {
                is ReadBackObservation.Missing -> Verdict.Failed(
                    failedError(
                        code = ErrorCode.NOT_FOUND,
                        message = "Pull request #${target.pullRequestNumber} does not exist",
                    ),
                )
                is ReadBackObservation.Ambiguous -> Verdict.ManualReview(
                    manualReviewError(
                        code = ErrorCode.OUTCOME_UNKNOWN,
                        message = prObs.reason,
                        retryable = false,
                    ),
                )
                is ReadBackObservation.Unavailable -> Verdict.ManualReview(
                    manualReviewError(
                        code = prObs.errorCode,
                        message = "Pull request reconciliation unavailable: ${prObs.reason}",
                        retryable = prObs.retryable,
                    ),
                )
                is ReadBackObservation.Found -> evaluateMatchedPullRequest(prObs.value, target)
            }
        }

        return when (val prsObs = readBackPort.findOpenPullRequests(target.repository, target.head, target.base)) {
            is ReadBackObservation.Missing -> Verdict.Failed(
                failedError(
                    code = ErrorCode.NOT_FOUND,
                    message = "Repository or pull request target was not found",
                ),
            )
            is ReadBackObservation.Ambiguous -> Verdict.ManualReview(
                manualReviewError(
                    code = ErrorCode.OUTCOME_UNKNOWN,
                    message = prsObs.reason,
                    retryable = false,
                ),
            )
            is ReadBackObservation.Unavailable -> Verdict.ManualReview(
                manualReviewError(
                    code = prsObs.errorCode,
                    message = "Pull request reconciliation unavailable: ${prsObs.reason}",
                    retryable = prsObs.retryable,
                ),
            )
            is ReadBackObservation.Found -> when {
                prsObs.value.isEmpty() -> Verdict.Failed(
                    failedError(
                        code = ErrorCode.NOT_FOUND,
                        message = "No open pull request exists for '${target.head}' -> '${target.base}'",
                    ),
                )
                prsObs.value.size > 1 -> Verdict.ManualReview(
                    error = manualReviewError(
                        code = ErrorCode.CONFLICT,
                        message = "Multiple matching open pull requests found for '${target.head}' -> '${target.base}'",
                        retryable = false,
                    ),
                    observedMismatch = true,
                )
                else -> evaluateMatchedPullRequest(prsObs.value.first(), target)
            }
        }
    }

    private fun evaluateMatchedPullRequest(
        pr: com.inscopexlabs.gitana.gitbridge.core.ports.PullRequestState,
        target: ReconciliationTarget.CreatePullRequest,
    ): Verdict {
        if (!pr.state.equals("open", ignoreCase = true)) {
            return Verdict.ManualReview(
                error = manualReviewError(
                    code = ErrorCode.CONFLICT,
                    message = "Pull request #${pr.number} is in state '${pr.state}' instead of 'open'",
                    retryable = false,
                ),
                observedMismatch = true,
            )
        }
        if (pr.baseRef != null && pr.baseRef != target.base) {
            return Verdict.ManualReview(
                error = manualReviewError(
                    code = ErrorCode.CONFLICT,
                    message = "Pull request #${pr.number} targets base '${pr.baseRef}' instead of '${target.base}'",
                    retryable = false,
                ),
                observedMismatch = true,
            )
        }
        val expectedTitle = target.expectedTitle
        if (expectedTitle != null && pr.title != null && pr.title != expectedTitle) {
            return Verdict.ManualReview(
                error = manualReviewError(
                    code = ErrorCode.CONFLICT,
                    message = "Pull request #${pr.number} exists with title different from expected request metadata",
                    retryable = false,
                ),
                observedMismatch = true,
            )
        }
        return Verdict.Succeeded(
            ToolResult.PullRequestCreated(
                number = pr.number,
                url = pr.url,
                alreadyExisted = false,
                note = null,
            ),
        )
    }

    /**
     * After process restart (`Q33` / `RTB-07`), only bounded metadata (`operation`, `repo`,
     * `targetPath`, `branch`) exists on disk — no file contents or expected blob/base hashes.
     * Absence can still prove failure for create/write, and `delete_file` absence proves deletion;
     * otherwise fail closed to `MANUAL_REVIEW` without blindly replaying.
     */
    private suspend fun evaluatePersistedRecordWithoutExpectedTarget(record: RequestRecord): Verdict {
        val repo = record.repo?.trim()
        val branch = record.branch?.trim()?.removePrefix("refs/heads/")
        val path = record.targetPath
        if (repo.isNullOrBlank()) {
            return Verdict.ManualReview(
                manualReviewError(
                    code = ErrorCode.OUTCOME_UNKNOWN,
                    message = "Persisted metadata lacks repository identifier; manual review required",
                    retryable = false,
                ),
            )
        }
        return when (record.operation) {
            ToolOperation.DELETE_FILE.wireName -> {
                if (path.isNullOrBlank() || branch.isNullOrBlank()) {
                    Verdict.ManualReview(
                        manualReviewError(
                            code = ErrorCode.OUTCOME_UNKNOWN,
                            message = "Persisted delete_file metadata is incomplete; manual review required",
                            retryable = false,
                        ),
                    )
                } else {
                    evaluateDeleteFile(ReconciliationTarget.DeleteFile(repo, path, branch))
                }
            }
            ToolOperation.CREATE_BRANCH.wireName -> {
                if (branch.isNullOrBlank()) {
                    Verdict.ManualReview(
                        manualReviewError(
                            code = ErrorCode.OUTCOME_UNKNOWN,
                            message = "Persisted create_branch metadata lacks branch name; manual review required",
                            retryable = false,
                        ),
                    )
                } else {
                    when (val obs = readBackPort.readBranchTip(repo, branch)) {
                        is ReadBackObservation.Missing -> Verdict.Failed(
                            failedError(
                                code = ErrorCode.NOT_FOUND,
                                message = "Branch '$branch' does not exist; create_branch did not apply",
                            ),
                        )
                        is ReadBackObservation.Found -> Verdict.ManualReview(
                            manualReviewError(
                                code = ErrorCode.OUTCOME_UNKNOWN,
                                message = "Branch '$branch' exists after restart without expected base commit hash; manual review required",
                                retryable = false,
                            ),
                        )
                        is ReadBackObservation.Ambiguous -> Verdict.ManualReview(
                            manualReviewError(ErrorCode.OUTCOME_UNKNOWN, obs.reason, retryable = false),
                        )
                        is ReadBackObservation.Unavailable -> Verdict.ManualReview(
                            manualReviewError(obs.errorCode, "Branch reconciliation unavailable: ${obs.reason}", obs.retryable),
                        )
                    }
                }
            }
            ToolOperation.WRITE_FILE.wireName -> {
                if (path.isNullOrBlank() || branch.isNullOrBlank()) {
                    Verdict.ManualReview(
                        manualReviewError(
                            code = ErrorCode.OUTCOME_UNKNOWN,
                            message = "Persisted write_file metadata is incomplete; manual review required",
                            retryable = false,
                        ),
                    )
                } else {
                    when (val obs = readBackPort.readFileState(repo, path, branch)) {
                        is ReadBackObservation.Missing -> Verdict.Failed(
                            failedError(
                                code = ErrorCode.NOT_FOUND,
                                message = "File '$path' on '$branch' does not exist; write_file did not apply",
                            ),
                        )
                        is ReadBackObservation.Found -> Verdict.ManualReview(
                            manualReviewError(
                                code = ErrorCode.OUTCOME_UNKNOWN,
                                message = "File '$path' exists after restart without stored expected content hash; manual review required",
                                retryable = false,
                            ),
                        )
                        is ReadBackObservation.Ambiguous -> Verdict.ManualReview(
                            manualReviewError(ErrorCode.OUTCOME_UNKNOWN, obs.reason, retryable = false),
                        )
                        is ReadBackObservation.Unavailable -> Verdict.ManualReview(
                            manualReviewError(obs.errorCode, "File reconciliation unavailable: ${obs.reason}", obs.retryable),
                        )
                    }
                }
            }
            else -> Verdict.ManualReview(
                manualReviewError(
                    code = ErrorCode.OUTCOME_UNKNOWN,
                    message = "Insufficient reconciliation metadata for operation '${record.operation ?: "unknown"}'; manual review required",
                    retryable = false,
                ),
            )
        }
    }

    private suspend fun finalizeVerdict(
        requestId: String,
        workingState: RequestState,
        verdict: Verdict,
    ): ReconciliationResult {
        val now = clock.nowMillis()
        return when (verdict) {
            is Verdict.Succeeded -> {
                val applied = try {
                    requestStore.compareAndSetState(
                        requestId = requestId,
                        expectedState = workingState,
                        nextState = RequestState.SUCCEEDED,
                        atMillis = now,
                        completedAtMillis = now,
                        terminalError = null,
                    )
                } catch (_: Exception) {
                    false
                }
                if (applied) {
                    forgetTarget(requestId)
                    ReconciliationResult.ResolvedSucceeded(verdict.result)
                } else {
                    readTerminalOrManualReview(requestId, "Failed to persist reconciled SUCCEEDED state")
                }
            }
            is Verdict.Failed -> {
                val applied = try {
                    requestStore.compareAndSetState(
                        requestId = requestId,
                        expectedState = workingState,
                        nextState = RequestState.FAILED,
                        atMillis = now,
                        completedAtMillis = now,
                        terminalError = verdict.error,
                    )
                } catch (_: Exception) {
                    false
                }
                if (applied) {
                    forgetTarget(requestId)
                    ReconciliationResult.ResolvedFailed(verdict.error)
                } else {
                    readTerminalOrManualReview(requestId, "Failed to persist reconciled FAILED state")
                }
            }
            is Verdict.ManualReview -> {
                if (workingState == RequestState.RECONCILING) {
                    val applied = try {
                        requestStore.compareAndSetState(
                            requestId = requestId,
                            expectedState = RequestState.RECONCILING,
                            nextState = RequestState.MANUAL_REVIEW,
                            atMillis = now,
                            completedAtMillis = null,
                            terminalError = verdict.error,
                        )
                    } catch (_: Exception) {
                        false
                    }
                    if (!applied) {
                        return readTerminalOrManualReview(requestId, verdict.error.message)
                    }
                }
                ReconciliationResult.NeedsManualReview(
                    error = verdict.error,
                    observedMismatch = verdict.observedMismatch,
                )
            }
        }
    }

    private suspend fun readTerminalOrManualReview(
        requestId: String,
        fallbackMessage: String,
    ): ReconciliationResult {
        val refreshed = runCatching { requestStore.find(requestId) }.getOrNull()
        if (refreshed != null && refreshed.state.terminal) {
            forgetTarget(requestId)
            return ReconciliationResult.AlreadyTerminal(refreshed.state, refreshed.terminalError)
        }
        return ReconciliationResult.NeedsManualReview(
            manualReviewError(
                code = ErrorCode.INTERNAL,
                message = fallbackMessage,
                retryable = false,
            ),
        )
    }

    private fun failedError(code: ErrorCode, message: String): BridgeError = BridgeError(
        code = code,
        category = if (code == ErrorCode.NOT_FOUND || code == ErrorCode.CONFLICT) {
            ErrorCategory.PROVIDER
        } else {
            ErrorCategory.INTERNAL
        },
        httpStatus = when (code) {
            ErrorCode.NOT_FOUND -> 404
            ErrorCode.CONFLICT -> 409
            else -> 500
        },
        retryable = false,
        executionState = ExecutionState.FAILED,
        message = message,
    )

    private fun manualReviewError(
        code: ErrorCode,
        message: String,
        retryable: Boolean,
    ): BridgeError = BridgeError(
        code = code,
        category = when (code) {
            ErrorCode.AUTH_FAILED -> ErrorCategory.AUTHENTICATION
            ErrorCode.FORBIDDEN -> ErrorCategory.AUTHORIZATION
            ErrorCode.RATE_LIMITED -> ErrorCategory.RESOURCE_LIMIT
            ErrorCode.NOT_FOUND, ErrorCode.CONFLICT, ErrorCode.UPSTREAM_UNAVAILABLE -> ErrorCategory.PROVIDER
            ErrorCode.INTERNAL, ErrorCode.NOT_IMPLEMENTED -> ErrorCategory.INTERNAL
            else -> ErrorCategory.TRANSPORT
        },
        httpStatus = when (code) {
            ErrorCode.AUTH_FAILED -> 401
            ErrorCode.FORBIDDEN -> 403
            ErrorCode.NOT_FOUND -> 404
            ErrorCode.CONFLICT -> 409
            ErrorCode.RATE_LIMITED -> 429
            ErrorCode.UPSTREAM_UNAVAILABLE -> 503
            ErrorCode.INTERNAL, ErrorCode.NOT_IMPLEMENTED -> 500
            else -> 504
        },
        retryable = retryable,
        executionState = ExecutionState.OUTCOME_UNKNOWN,
        message = message,
    )

    private companion object {
        const val DEFAULT_MAX_CACHED_TARGETS: Int = 1_024
    }
}
