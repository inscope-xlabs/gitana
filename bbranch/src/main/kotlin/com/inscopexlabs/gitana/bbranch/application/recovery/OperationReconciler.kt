package com.inscopexlabs.gitana.bbranch.application.recovery

import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * Read-only, per-operation-type reconciler comparing durable intent against GitHub state
 * (P4.1, spec §8.3, OP-2, STA-2, RCV-1, RCV-2, RCV-4, DEL-2).
 *
 * This class never creates, updates, or deletes repository resources. Ambiguous or mismatched
 * state is always reported as [ReconciliationStatus.MISMATCH] so callers block dependent steps
 * and ask the operator instead of adopting, deleting, or overwriting by name.
 */
class OperationReconciler(
    private val gitHub: BBranchGitHubPort,
    private val maxAncestryWalk: Int = DEFAULT_MAX_ANCESTRY,
) {

    /**
     * Reconciles [target] against the provider without mutating remote or local state.
     */
    suspend fun reconcile(target: ReconciliationTarget): ReconciliationObservation = try {
        when (target) {
            is ReconciliationTarget.CreateBranch -> reconcileCreateBranch(target)
            is ReconciliationTarget.WriteCommit -> reconcileWriteCommit(target)
            is ReconciliationTarget.Transfer -> reconcileTransfer(target)
            is ReconciliationTarget.OpenPullRequest -> reconcileOpenPullRequest(target)
            is ReconciliationTarget.DeleteBranch -> reconcileDeleteBranch(target)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: IOException) {
        cannotDetermine(
            target = target,
            summary = "Provider unreachable during reconciliation",
            detail = error.message?.takeIf { it.isNotBlank() } ?: "I/O error contacting provider",
        )
    } catch (error: GitHubProviderException) {
        cannotDetermine(
            target = target,
            summary = "Provider error ${error.statusCode} during reconciliation",
            detail = error.message.takeIf { it.isNotBlank() } ?: "HTTP ${error.statusCode}",
        )
    } catch (error: Exception) {
        cannotDetermine(
            target = target,
            summary = "Unexpected reconciliation failure",
            detail = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName.orEmpty(),
        )
    }

    private suspend fun reconcileCreateBranch(target: ReconciliationTarget.CreateBranch): ReconciliationObservation {
        val head = gitHub.readBranchHead(target.repository, target.branch)
            ?: return observation(
                target = target,
                status = ReconciliationStatus.CONFIRMED_ABSENT,
                nextStep = ReconciliationNextStep.SAFE_TO_RETRY,
                disposition = OperationDisposition.OBSERVED,
                summary = "Branch ${target.branch} does not exist yet",
                detail = "Ref absent in ${target.repository.fullName}; safe to retry create_branch.",
            )

        if (head == target.baseSha) {
            return observation(
                target = target,
                status = ReconciliationStatus.ADOPTED,
                nextStep = ReconciliationNextStep.NONE,
                disposition = OperationDisposition.ADOPTED,
                summary = "Branch ${target.branch} matches base ${target.baseSha.take(12)}",
                detail = "Existing ref points directly at baseSha=${target.baseSha}.",
                observedHeadSha = head,
            )
        }

        // Walk first-parent chain back to baseSha; every commit above base must be recorded in the journal.
        var current = head
        var steps = 0
        val unrecorded = mutableListOf<String>()
        var reachedBase = false
        while (steps < maxAncestryWalk) {
            if (current == target.baseSha) {
                reachedBase = true
                break
            }
            if (current !in target.recordedCommits) {
                unrecorded += current
            }
            val commit = try {
                gitHub.readCommitInfo(target.repository, current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return cannotDetermine(
                    target = target,
                    summary = "Could not inspect ancestry of ${target.branch}",
                    detail = "Failed reading commit ${current.take(12)}: ${error.message ?: "unknown"}",
                    observedHeadSha = head,
                )
            }
            val parent = commit.parents.firstOrNull() ?: break
            current = parent
            steps++
        }

        return when {
            !reachedBase && steps >= maxAncestryWalk -> cannotDetermine(
                target = target,
                summary = "Ancestry of ${target.branch} exceeded limit",
                detail = "Walked $maxAncestryWalk commits from ${head.take(12)} without reaching base ${target.baseSha.take(12)}.",
                observedHeadSha = head,
            )
            !reachedBase -> observation(
                target = target,
                status = ReconciliationStatus.MISMATCH,
                nextStep = ReconciliationNextStep.OPERATOR_DECISION_REQUIRED,
                disposition = null,
                summary = "Branch ${target.branch} does not descend from ${target.baseSha.take(12)}",
                detail = "Existing head=${head.take(12)} has unrelated history; refusing automatic adoption (RCV-2).",
                observedHeadSha = head,
            )
            unrecorded.isNotEmpty() -> observation(
                target = target,
                status = ReconciliationStatus.MISMATCH,
                nextStep = ReconciliationNextStep.OPERATOR_DECISION_REQUIRED,
                disposition = null,
                summary = "Branch ${target.branch} has unrecorded commits above base",
                detail = "head=${head.take(12)} unrecorded=${unrecorded.joinToString(",") { it.take(12) }}; refusing adoption (RCV-2).",
                observedHeadSha = head,
            )
            else -> observation(
                target = target,
                status = ReconciliationStatus.ADOPTED,
                nextStep = ReconciliationNextStep.NONE,
                disposition = OperationDisposition.ADOPTED,
                summary = "Branch ${target.branch} verified against journalled commits",
                detail = "All commits from ${head.take(12)} down to base ${target.baseSha.take(12)} match recorded history.",
                observedHeadSha = head,
            )
        }
    }

    private suspend fun reconcileWriteCommit(target: ReconciliationTarget.WriteCommit): ReconciliationObservation {
        val head = gitHub.readBranchHead(target.repository, target.branch)
            ?: return observation(
                target = target,
                status = ReconciliationStatus.CONFIRMED_ABSENT,
                nextStep = ReconciliationNextStep.SAFE_TO_RETRY,
                disposition = OperationDisposition.OBSERVED,
                summary = "Branch ${target.branch} is absent",
                detail = "No commit was written onto ${target.branch}; safe to retry after ensuring branch exists.",
            )

        if (target.expectedCommitSha != null && head == target.expectedCommitSha) {
            val info = gitHub.readCommitInfo(target.repository, head)
            if (target.expectedParentSha !in info.parents) {
                return observation(
                    target = target,
                    status = ReconciliationStatus.MISMATCH,
                    nextStep = ReconciliationNextStep.OPERATOR_DECISION_REQUIRED,
                    disposition = null,
                    summary = "Commit ${head.take(12)} parent mismatch",
                    detail = "Expected parent ${target.expectedParentSha.take(12)}, observed ${info.parents.joinToString(",") { it.take(12) }}.",
                    observedHeadSha = head,
                )
            }
            val mismatch = verifyBlobs(target, head, target.expectedBlobShas)
            if (mismatch != null) return mismatch
            return observation(
                target = target,
                status = ReconciliationStatus.ADOPTED,
                nextStep = ReconciliationNextStep.NONE,
                disposition = OperationDisposition.ADOPTED,
                summary = "Commit ${head.take(12)} verified on ${target.branch}",
                detail = "Head SHA, parent SHA, and expected blobs match intent.",
                observedHeadSha = head,
            )
        }

        if (head == target.expectedParentSha) {
            return observation(
                target = target,
                status = ReconciliationStatus.CONFIRMED_ABSENT,
                nextStep = ReconciliationNextStep.SAFE_TO_RETRY,
                disposition = OperationDisposition.OBSERVED,
                summary = "Branch ${target.branch} still at parent ${head.take(12)}",
                detail = "Ref was not advanced; safe to retry commit conditionally on ${target.expectedParentSha.take(12)}.",
                observedHeadSha = head,
            )
        }

        // Head moved past expected parent without an exact expectedCommitSha match:
        // adopt ONLY if parent AND every expected blob match exactly (no partial write).
        if (target.expectedBlobShas.isNotEmpty()) {
            val info = gitHub.readCommitInfo(target.repository, head)
            if (target.expectedParentSha in info.parents) {
                val mismatch = verifyBlobs(target, head, target.expectedBlobShas)
                if (mismatch == null) {
                    return observation(
                        target = target,
                        status = ReconciliationStatus.ADOPTED,
                        nextStep = ReconciliationNextStep.NONE,
                        disposition = OperationDisposition.ADOPTED,
                        summary = "Commit ${head.take(12)} matches intended blobs and parent",
                        detail = "Verified parent=${target.expectedParentSha.take(12)} and ${target.expectedBlobShas.size} blob(s).",
                        observedHeadSha = head,
                    )
                }
            }
        }

        return observation(
            target = target,
            status = ReconciliationStatus.MISMATCH,
            nextStep = ReconciliationNextStep.OPERATOR_DECISION_REQUIRED,
            disposition = null,
            summary = "Branch ${target.branch} moved unexpectedly to ${head.take(12)}",
            detail = "Expected parent=${target.expectedParentSha.take(12)}" +
                (target.expectedCommitSha?.let { " or commit=${it.take(12)}" } ?: "") +
                "; refusing automatic overwrite (RCV-2).",
            observedHeadSha = head,
        )
    }

    private suspend fun reconcileTransfer(target: ReconciliationTarget.Transfer): ReconciliationObservation {
        val head = gitHub.readBranchHead(target.repository, target.branch)
            ?: return observation(
                target = target,
                status = ReconciliationStatus.LOST_WORK,
                nextStep = ReconciliationNextStep.INSPECT_LOSS,
                disposition = null,
                summary = "Task branch ${target.branch} is missing",
                detail = "Branch holding uncollected/transferred work is absent in ${target.repository.fullName}; reported as loss (RCV-4).",
            )

        val expectedSha = target.transferRecordCommitSha ?: target.expectedTaskHeadSha
        if (head != expectedSha) {
            return observation(
                target = target,
                status = ReconciliationStatus.MISMATCH,
                nextStep = ReconciliationNextStep.OPERATOR_DECISION_REQUIRED,
                disposition = null,
                summary = "Task branch head disagrees with transfer record",
                detail = "Expected ${expectedSha.take(12)} on ${target.branch}, observed ${head.take(12)} (no partial acceptance).",
                observedHeadSha = head,
            )
        }

        if (target.expectedTreeBlobShas.isNotEmpty()) {
            val mismatch = verifyBlobs(target, head, target.expectedTreeBlobShas)
            if (mismatch != null) return mismatch
        }

        return observation(
            target = target,
            status = ReconciliationStatus.ADOPTED,
            nextStep = ReconciliationNextStep.NONE,
            disposition = OperationDisposition.ADOPTED,
            summary = "Transfer verified on ${target.branch} at ${head.take(12)}",
            detail = "Task head, transfer record, and tree entries agree.",
            observedHeadSha = head,
        )
    }

    private suspend fun reconcileOpenPullRequest(
        target: ReconciliationTarget.OpenPullRequest,
    ): ReconciliationObservation {
        val prs = gitHub.listPullRequests(
            repository = target.repository,
            head = target.headBranch,
            base = target.baseBranch,
            state = "all",
        ).filter { pr ->
            (pr.headRef.isBlank() || pr.headRef == target.headBranch) &&
                (pr.baseRef.isBlank() || pr.baseRef == target.baseBranch)
        }

        if (prs.isEmpty()) {
            return observation(
                target = target,
                status = ReconciliationStatus.CONFIRMED_ABSENT,
                nextStep = ReconciliationNextStep.SAFE_TO_RETRY,
                disposition = OperationDisposition.OBSERVED,
                summary = "No pull request found for ${target.headBranch} -> ${target.baseBranch}",
                detail = "Searched open and closed PRs in ${target.repository.fullName}; safe to retry opening PR (DEL-2).",
            )
        }

        if (prs.size > 1) {
            return observation(
                target = target,
                status = ReconciliationStatus.MISMATCH,
                nextStep = ReconciliationNextStep.OPERATOR_DECISION_REQUIRED,
                disposition = null,
                summary = "Multiple pull requests match ${target.headBranch} -> ${target.baseBranch}",
                detail = "Found PR numbers ${prs.joinToString(",") { "#${it.number}" }}; refusing ambiguous adoption (RCV-2).",
            )
        }

        val pr = prs.single()
        val headMatches = pr.headSha == target.expectedHeadSha
        val baseMatches = target.expectedBaseSha == null || pr.baseSha == target.expectedBaseSha
        return if (headMatches && baseMatches) {
            observation(
                target = target,
                status = ReconciliationStatus.ADOPTED,
                nextStep = ReconciliationNextStep.NONE,
                disposition = OperationDisposition.ADOPTED,
                summary = "Adopted existing PR #${pr.number} (${pr.state})",
                detail = "PR #${pr.number} matches ${target.headBranch} (${pr.headSha.take(12)}) -> ${target.baseBranch}.",
                observedHeadSha = pr.headSha,
                observedPrNumber = pr.number,
                observedPrUrl = pr.url,
            )
        } else {
            observation(
                target = target,
                status = ReconciliationStatus.MISMATCH,
                nextStep = ReconciliationNextStep.OPERATOR_DECISION_REQUIRED,
                disposition = null,
                summary = "PR #${pr.number} SHA mismatch",
                detail = "Expected head=${target.expectedHeadSha.take(12)}" +
                    (target.expectedBaseSha?.let { " base=${it.take(12)}" } ?: "") +
                    "; observed head=${pr.headSha.take(12)} base=${pr.baseSha.take(12)}.",
                observedHeadSha = pr.headSha,
                observedPrNumber = pr.number,
                observedPrUrl = pr.url,
            )
        }
    }

    private suspend fun reconcileDeleteBranch(target: ReconciliationTarget.DeleteBranch): ReconciliationObservation {
        val head = gitHub.readBranchHead(target.repository, target.branch)
            ?: return observation(
                target = target,
                status = ReconciliationStatus.ADOPTED,
                nextStep = ReconciliationNextStep.NONE,
                disposition = OperationDisposition.ADOPTED,
                summary = "Branch ${target.branch} confirmed absent",
                detail = "Delete postcondition satisfied in ${target.repository.fullName}.",
            )

        return if (head == target.expectedHeadSha) {
            observation(
                target = target,
                status = ReconciliationStatus.CONFIRMED_ABSENT,
                nextStep = ReconciliationNextStep.SAFE_TO_RETRY,
                disposition = OperationDisposition.OBSERVED,
                summary = "Branch ${target.branch} still at recorded head ${head.take(12)}",
                detail = "Delete did not take effect yet; safe to retry deleting unchanged ref.",
                observedHeadSha = head,
            )
        } else {
            observation(
                target = target,
                status = ReconciliationStatus.MISMATCH,
                nextStep = ReconciliationNextStep.OPERATOR_DECISION_REQUIRED,
                disposition = null,
                summary = "Branch ${target.branch} moved since recorded head",
                detail = "Expected ${target.expectedHeadSha.take(12)}, observed ${head.take(12)}; refusing automatic delete (RCV-2).",
                observedHeadSha = head,
            )
        }
    }

    private suspend fun verifyBlobs(
        target: ReconciliationTarget,
        commitSha: String,
        expectedBlobShas: Map<String, String>,
    ): ReconciliationObservation? {
        if (expectedBlobShas.isEmpty()) return null
        val tree = gitHub.readTreeAtCommit(target.repository, commitSha)
            .filter { it.type == "blob" }
            .associate { it.path to it.sha }
        val mismatched = expectedBlobShas.entries.filter { (path, sha) -> tree[path] != sha }
        if (mismatched.isEmpty()) return null
        val detail = mismatched.joinToString("; ") { (path, expected) ->
            "$path expected=${expected.take(12)} observed=${tree[path]?.take(12) ?: "missing"}"
        }
        return observation(
            target = target,
            status = ReconciliationStatus.MISMATCH,
            nextStep = ReconciliationNextStep.OPERATOR_DECISION_REQUIRED,
            disposition = null,
            summary = "Tree content mismatch at ${commitSha.take(12)}",
            detail = detail,
            observedHeadSha = commitSha,
        )
    }

    private fun cannotDetermine(
        target: ReconciliationTarget,
        summary: String,
        detail: String,
        observedHeadSha: String? = null,
    ): ReconciliationObservation = observation(
        target = target,
        status = ReconciliationStatus.CANNOT_DETERMINE,
        nextStep = ReconciliationNextStep.RETRY_WHEN_ONLINE,
        disposition = null,
        summary = summary,
        detail = detail,
        observedHeadSha = observedHeadSha,
    )

    private fun observation(
        target: ReconciliationTarget,
        status: ReconciliationStatus,
        nextStep: ReconciliationNextStep,
        disposition: OperationDisposition?,
        summary: String,
        detail: String,
        observedHeadSha: String? = null,
        observedPrNumber: Int? = null,
        observedPrUrl: String? = null,
    ): ReconciliationObservation = ReconciliationObservation(
        operationId = target.operationId,
        taskId = target.taskId,
        operationType = target.operationType,
        status = status,
        nextStep = nextStep,
        disposition = disposition,
        summary = summary,
        detail = detail,
        observedHeadSha = observedHeadSha,
        observedPrNumber = observedPrNumber,
        observedPrUrl = observedPrUrl,
        branchRole = target.branchRole,
    )

    companion object {
        const val DEFAULT_MAX_ANCESTRY: Int = 200
    }
}
