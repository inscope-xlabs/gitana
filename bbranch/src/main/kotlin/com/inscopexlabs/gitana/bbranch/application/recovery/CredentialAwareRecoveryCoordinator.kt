package com.inscopexlabs.gitana.bbranch.application.recovery

import com.inscopexlabs.gitana.bbranch.application.RecordAttentionCommand
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleReader
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleSnapshot
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TransitionOperationCommand
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.OperationTransitionContext
import com.inscopexlabs.gitana.bbranch.domain.TransitionActor
import com.inscopexlabs.gitana.bbranch.domain.TransitionResult
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException

/**
 * Gates recovery and resumption of authenticated operations on credential availability and
 * per-repository access verification (P4.2, CRD-1..3, PIR-010, ADD-004).
 *
 * Architectural guarantees:
 * - Awaits asynchronous Keystore loading via [CredentialPersistence.awaitLoaded] before inspecting
 *   [GitHubTokenSource.currentToken] so callers never block on disk/Keystore I/O.
 * - Never writes token material into events, attention messages, audit rows, or reports.
 * - When no valid token exists, leaves `PLANNED` operations untouched, converts any `STARTED`
 *   operation to `OUTCOME_UNKNOWN` (`RESTART`), and records [ATTENTION_AWAITING_CREDENTIAL].
 * - Verifies target repository read/write access via [BBranchGitHubPort.checkAccess] per unique
 *   repository before resuming any pending task (CRD-3). A wrong-repository token parks only
 *   tasks targeting repositories without access; HTTP 401 marks the credential rejected and parks
 *   all pending tasks.
 * - Network/offline errors leave operations parked as [CredentialRecoveryState.OFFLINE] without
 *   marking the token rejected.
 *
 * Holds zero direct DAO references; every lifecycle mutation routes through [boundary].
 */
class CredentialAwareRecoveryCoordinator(
    private val boundary: TaskTransitionBoundary,
    private val gitHub: BBranchGitHubPort,
    private val tokenSource: GitHubTokenSource,
    private val credentialPersistence: CredentialPersistence,
    private val recoveryCoordinator: TaskRecoveryCoordinator,
) {

    private val _resumeState = MutableStateFlow<CredentialResumeReport?>(null)

    /** Most recent credential-aware recovery outcome observed in this session (STA-3, PIR-010). */
    val resumeState: StateFlow<CredentialResumeReport?> = _resumeState.asStateFlow()

    private val lastParkedSignature = mutableMapOf<String, Pair<CredentialRecoveryState, String>>()

    /**
     * Convenience entry point using [resolveTargetFromSnapshot] (fail-closed when exact
     * coordinates are absent from Room snapshots).
     */
    suspend fun resumePendingWork(
        branchRole: String = TaskLifecycleReader.DEFAULT_BRANCH_ROLE,
    ): CredentialResumeReport = resumePendingWork(
        targetResolver = ::resolveTargetFromSnapshot,
        branchRole = branchRole,
    )

    /**
     * Checks credential readiness, verifies repository access for each eligible task (CRD-3),
     * parks tasks that cannot safely run, and resumes reconciliation for tasks whose repository
     * access succeeded.
     */
    suspend fun resumePendingWork(
        targetResolver: suspend (TaskLifecycleSnapshot, String) -> ReconciliationTarget?,
        branchRole: String = TaskLifecycleReader.DEFAULT_BRANCH_ROLE,
    ): CredentialResumeReport {
        credentialPersistence.awaitLoaded()

        val eligible = boundary.listTasksForRecovery(branchRole)
        if (eligible.isEmpty()) {
            val baseState = stateWithoutTokenOrReady()
            return publish(
                CredentialResumeReport(
                    credentialState = baseState,
                    parkedTasks = emptyList(),
                    resumedRun = null,
                    resumedTaskIds = emptyList(),
                ),
            )
        }

        val activeToken = tokenSource.currentToken()?.takeIf { it.isNotBlank() }
        if (activeToken == null) {
            val state = when (credentialPersistence.status.value) {
                CredentialStatus.UNREADABLE -> CredentialRecoveryState.TOKEN_UNREADABLE
                CredentialStatus.REJECTED_BY_GITHUB -> CredentialRecoveryState.TOKEN_REJECTED
                else -> CredentialRecoveryState.NO_TOKEN
            }
            val reason = when (state) {
                CredentialRecoveryState.TOKEN_UNREADABLE ->
                    "Saved GitHub token could not be decrypted; replace or remove it to resume pending operations (CRD-2)."
                CredentialRecoveryState.TOKEN_REJECTED ->
                    "GitHub rejected the token; replace it with a valid token to resume pending operations (CRD-2)."
                else ->
                    "No GitHub token is available; pending operations remain parked awaiting credential (CRD-2)."
            }
            val parked = eligible.mapNotNull { snap ->
                parkTask(
                    snapshot = snap,
                    repository = parseRepoOrNull(snap.repositorySlug),
                    state = state,
                    attentionCode = ATTENTION_AWAITING_CREDENTIAL,
                    detail = reason,
                    branchRole = branchRole,
                )
            }
            return publish(
                CredentialResumeReport(
                    credentialState = state,
                    parkedTasks = parked,
                    resumedRun = null,
                    resumedTaskIds = emptyList(),
                ),
            )
        }

        // Verify access per unique repository before resuming any operation (CRD-3).
        val repoChecks = LinkedHashMap<String, RepoCheckOutcome>()
        var globalAuthRejected: String? = null
        var anyRepoReady = false

        for (snap in eligible) {
            if (!hasPendingOperations(snap)) continue
            val slug = snap.repositorySlug
            if (repoChecks.containsKey(slug)) continue
            val repo = parseRepoOrNull(slug)
            if (repo == null) {
                repoChecks[slug] = RepoCheckOutcome.Failed(
                    state = CredentialRecoveryState.MISSING_REPOSITORY_ACCESS,
                    attentionCode = ATTENTION_AWAITING_CREDENTIAL,
                    detail = "Repository slug '$slug' is invalid; refusing to resume pending operations (CRD-3).",
                )
                continue
            }
            val check = checkRepositoryAccess(repo)
            when (check) {
                is RepoCheckOutcome.Ready -> {
                    anyRepoReady = true
                    repoChecks[slug] = check
                }
                is RepoCheckOutcome.AuthRejected -> {
                    globalAuthRejected = check.detail
                    credentialPersistence.markRejectedByGitHub(check.detail)
                    break
                }
                is RepoCheckOutcome.Failed -> {
                    repoChecks[slug] = check
                }
            }
        }

        if (globalAuthRejected != null) {
            val parked = eligible.mapNotNull { snap ->
                parkTask(
                    snapshot = snap,
                    repository = parseRepoOrNull(snap.repositorySlug),
                    state = CredentialRecoveryState.TOKEN_REJECTED,
                    attentionCode = ATTENTION_AWAITING_CREDENTIAL,
                    detail = globalAuthRejected,
                    branchRole = branchRole,
                )
            }
            return publish(
                CredentialResumeReport(
                    credentialState = CredentialRecoveryState.TOKEN_REJECTED,
                    parkedTasks = parked,
                    resumedRun = null,
                    resumedTaskIds = emptyList(),
                ),
            )
        }

        if (anyRepoReady) {
            credentialPersistence.clearRejectedState()
        }

        val parked = mutableListOf<ParkedTaskReport>()
        val resumableTaskIds = linkedSetOf<String>()

        for (snap in eligible) {
            if (!hasPendingOperations(snap)) continue
            val outcome = repoChecks[snap.repositorySlug] ?: continue
            when (outcome) {
                is RepoCheckOutcome.Ready -> resumableTaskIds += snap.taskId
                is RepoCheckOutcome.Failed -> {
                    parkTask(
                        snapshot = snap,
                        repository = parseRepoOrNull(snap.repositorySlug),
                        state = outcome.state,
                        attentionCode = outcome.attentionCode,
                        detail = outcome.detail,
                        branchRole = branchRole,
                    )?.let { parked += it }
                }
                is RepoCheckOutcome.AuthRejected -> {
                    // Handled above globally.
                }
            }
        }

        val resumedRun = if (resumableTaskIds.isNotEmpty()) {
            resumableTaskIds.forEach { lastParkedSignature.remove(it) }
            recoveryCoordinator.reconcileOnStart(
                targetResolver = targetResolver,
                branchRole = branchRole,
                taskIdFilter = resumableTaskIds,
            )
        } else {
            null
        }

        val overallState = when {
            resumableTaskIds.isNotEmpty() -> CredentialRecoveryState.READY
            parked.any { it.state == CredentialRecoveryState.MISSING_REPOSITORY_ACCESS } ->
                CredentialRecoveryState.MISSING_REPOSITORY_ACCESS
            parked.any { it.state == CredentialRecoveryState.OFFLINE } ->
                CredentialRecoveryState.OFFLINE
            else -> CredentialRecoveryState.READY
        }

        return publish(
            CredentialResumeReport(
                credentialState = overallState,
                parkedTasks = parked,
                resumedRun = resumedRun,
                resumedTaskIds = resumableTaskIds.toList(),
            ),
        )
    }

    private suspend fun checkRepositoryAccess(repository: RepositoryRef): RepoCheckOutcome = try {
        val access = gitHub.checkAccess(repository)
        if (access.ready) {
            RepoCheckOutcome.Ready
        } else {
            val missing = access.missingPermission?.let { " Missing permission: $it." } ?: ""
            RepoCheckOutcome.Failed(
                state = CredentialRecoveryState.MISSING_REPOSITORY_ACCESS,
                attentionCode = ATTENTION_AWAITING_CREDENTIAL,
                detail = "Token lacks required access to ${repository.fullName}.$missing ${access.message}".trim(),
            )
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (provider: GitHubProviderException) {
        when (provider.statusCode) {
            401 -> RepoCheckOutcome.AuthRejected(
                "GitHub rejected the token (HTTP 401); pending operations remain parked awaiting a valid credential (CRD-2).",
            )
            403, 404 -> RepoCheckOutcome.Failed(
                state = CredentialRecoveryState.MISSING_REPOSITORY_ACCESS,
                attentionCode = ATTENTION_AWAITING_CREDENTIAL,
                detail = "Token cannot access ${repository.fullName} (HTTP ${provider.statusCode}); pending operations remain parked (CRD-3).",
            )
            else -> RepoCheckOutcome.Failed(
                state = CredentialRecoveryState.OFFLINE,
                attentionCode = TaskRecoveryCoordinator.ATTENTION_UNRESOLVED,
                detail = "Provider returned HTTP ${provider.statusCode} while checking ${repository.fullName}; retry when online.",
            )
        }
    } catch (io: IOException) {
        RepoCheckOutcome.Failed(
            state = CredentialRecoveryState.OFFLINE,
            attentionCode = TaskRecoveryCoordinator.ATTENTION_UNRESOLVED,
            detail = "Offline while checking access to ${repository.fullName}; pending operations remain parked until online.",
        )
    } catch (error: Exception) {
        RepoCheckOutcome.Failed(
            state = CredentialRecoveryState.OFFLINE,
            attentionCode = TaskRecoveryCoordinator.ATTENTION_UNRESOLVED,
            detail = "Unable to check access to ${repository.fullName}: ${error.message ?: error::class.simpleName.orEmpty()}",
        )
    }

    private suspend fun parkTask(
        snapshot: TaskLifecycleSnapshot,
        repository: RepositoryRef?,
        state: CredentialRecoveryState,
        attentionCode: String,
        detail: String,
        branchRole: String,
    ): ParkedTaskReport? {
        val pendingOps = snapshot.operations.filter {
            it.state == OperationState.PLANNED ||
                it.state == OperationState.STARTED ||
                it.state == OperationState.OUTCOME_UNKNOWN
        }
        if (pendingOps.isEmpty()) return null

        var current = snapshot
        // Restart protocol (PR-7): STARTED becomes OUTCOME_UNKNOWN; PLANNED stays PLANNED (CRD-2).
        for (op in pendingOps.filter { it.state == OperationState.STARTED }) {
            val res = boundary.transitionOperation(
                TransitionOperationCommand(
                    taskId = current.taskId,
                    expectedRecordVersion = current.recordVersion,
                    operationId = op.operationId,
                    expectedState = OperationState.STARTED,
                    targetState = OperationState.OUTCOME_UNKNOWN,
                    actor = TransitionActor.SYSTEM,
                    evidence = OperationTransitionContext(
                        restartOrUnconfirmable = true,
                        reason = "Process restarted while awaiting credential (PR-7, CRD-2)",
                    ),
                    disposition = OperationDisposition.RESTART,
                    detail = detail,
                ),
            )
            if (res is TransitionResult.Applied) {
                current = boundary.getSnapshot(current.taskId, branchRole) ?: break
            }
        }

        val signature = state to attentionCode
        if (lastParkedSignature[current.taskId] != signature) {
            boundary.recordAttention(
                RecordAttentionCommand(
                    taskId = current.taskId,
                    expectedRecordVersion = current.recordVersion,
                    code = attentionCode,
                    message = "$detail [state=${state.name}]",
                    actor = TransitionActor.SYSTEM,
                ),
            )
            lastParkedSignature[current.taskId] = signature
        }

        return ParkedTaskReport(
            taskId = current.taskId,
            repository = repository,
            state = state,
            parkedOperationIds = pendingOps.map { it.operationId },
            attentionCode = attentionCode,
            detail = detail,
        )
    }

    private fun publish(report: CredentialResumeReport): CredentialResumeReport {
        _resumeState.value = report
        return report
    }

    /**
     * Builds a [ReconciliationTarget] purely from stored lifecycle snapshot coordinates,
     * failing closed (`null`) whenever exact branch/base/head evidence is unavailable.
     */
    private fun resolveTargetFromSnapshot(
        snapshot: TaskLifecycleSnapshot,
        operationId: String,
    ): ReconciliationTarget? {
        val op = snapshot.operations.firstOrNull { it.operationId == operationId } ?: return null
        val repo = parseRepoOrNull(snapshot.repositorySlug) ?: return null
        val branch = snapshot.branch
        // The original flow records the upper-case enum name.
        return when (op.operationType.lowercase()) {
            "create_branch" -> {
                val branchName = branch?.fullName ?: return null
                val baseSha = branch.baseSha.ifBlank { snapshot.baseSha }.takeIf { it.isNotBlank() } ?: return null
                ReconciliationTarget.CreateBranch(
                    operationId = operationId,
                    taskId = snapshot.taskId,
                    repository = repo,
                    branch = branchName,
                    baseSha = baseSha,
                    branchRole = branch.role,
                )
            }
            "delete_branch" -> {
                val branchName = branch?.fullName ?: return null
                val expectedHead = branch.observedHead?.takeIf { it.isNotBlank() } ?: return null
                ReconciliationTarget.DeleteBranch(
                    operationId = operationId,
                    taskId = snapshot.taskId,
                    repository = repo,
                    branch = branchName,
                    expectedHeadSha = expectedHead,
                    branchRole = branch.role,
                )
            }
            "open_pull_request" -> {
                val delivery = snapshot.latestDelivery ?: return null
                val baseBranch = delivery.target?.takeIf { it.isNotBlank() } ?: return null
                val headBranch = branch?.fullName ?: return null
                val expectedHead = delivery.commitSha ?: branch.observedHead ?: return null
                ReconciliationTarget.OpenPullRequest(
                    operationId = operationId,
                    taskId = snapshot.taskId,
                    repository = repo,
                    deliveryId = delivery.deliveryId,
                    headBranch = headBranch,
                    baseBranch = baseBranch,
                    expectedHeadSha = expectedHead,
                    expectedBaseSha = delivery.deliveryBaseSha?.takeIf { it.isNotBlank() },
                )
            }
            else -> null
        }
    }

    private fun hasPendingOperations(snapshot: TaskLifecycleSnapshot): Boolean =
        snapshot.operations.any {
            it.state == OperationState.PLANNED ||
                it.state == OperationState.STARTED ||
                it.state == OperationState.OUTCOME_UNKNOWN
        }

    private fun stateWithoutTokenOrReady(): CredentialRecoveryState = when {
        !tokenSource.currentToken().isNullOrBlank() -> CredentialRecoveryState.READY
        credentialPersistence.status.value == CredentialStatus.UNREADABLE -> CredentialRecoveryState.TOKEN_UNREADABLE
        credentialPersistence.status.value == CredentialStatus.REJECTED_BY_GITHUB -> CredentialRecoveryState.TOKEN_REJECTED
        else -> CredentialRecoveryState.NO_TOKEN
    }

    private fun parseRepoOrNull(slug: String): RepositoryRef? = try {
        RepositoryRef.parse(slug)
    } catch (_: IllegalArgumentException) {
        null
    }

    private sealed interface RepoCheckOutcome {
        data object Ready : RepoCheckOutcome
        data class AuthRejected(val detail: String) : RepoCheckOutcome
        data class Failed(
            val state: CredentialRecoveryState,
            val attentionCode: String,
            val detail: String,
        ) : RepoCheckOutcome
    }

    companion object {
        const val ATTENTION_AWAITING_CREDENTIAL: String = "AWAITING_CREDENTIAL"
    }
}
