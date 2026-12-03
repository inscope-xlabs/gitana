package com.inscopexlabs.gitana.gitbridge.reconciliation

import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorePort

/**
 * Port for reading back GitHub state needed to reconcile operations.
 *
 * Implementations live in the GitHub adapter (C1) and are **strictly
 * read-only** — there is no write method on this interface by design.
 *
 * RTB-07: implementations must return hashes only — never request
 * bodies or file content.
 */
interface GitHubReadBackPort {
    /** Current tip commit hash of [branchName], or `null` if the branch does not exist. */
    fun readBranchTipHash(branchName: String): String?

    /** Blob hash of [filePath] at [ref], or `null` if the file does not exist. */
    fun readFileBlobHash(filePath: String, ref: String): String?

    /** Current state hash of pull request [pullRequestNumber], or `null` if it does not exist. */
    fun readPullRequestState(pullRequestNumber: Int): String?
}

/**
 * Describes **what** to read back from GitHub during reconciliation.
 *
 * The target is passed explicitly (rather than inferred from the persisted
 * [RequestRecord]) because some read-backs need context the record does not carry —
 * e.g. a `File` target needs a `ref` in addition to the path.
 */
sealed class ReconciliationTarget {

    data class Branch(val name: String) : ReconciliationTarget() {
        init { require(name.isNotBlank()) { "branch name must not be blank" } }
    }

    data class File(val path: String, val ref: String) : ReconciliationTarget() {
        init {
            require(path.isNotBlank()) { "file path must not be blank" }
            require(ref.isNotBlank()) { "ref must not be blank" }
        }
    }

    data class PullRequest(val number: Int) : ReconciliationTarget() {
        init { require(number > 0) { "pull request number must be > 0" } }
    }
}

/**
 * Result of reconciling a single request.
 *
 * Only three outcomes exist, per B9: [Succeeded], [Failed], [ManualReview].
 * Extra detail (hashes, reason) is carried on each case for auditing.
 */
sealed class ReconciliationOutcome {

    data class Succeeded(
        val expectedHash: String,
        val actualHash: String
    ) : ReconciliationOutcome()

    data class Failed(
        val reason: String,
        val expectedHash: String,
        val actualHash: String? = null
    ) : ReconciliationOutcome()

    data class ManualReview(
        val reason: String
    ) : ReconciliationOutcome()
}

/**
 * Verifies whether a previously-issued request produced the expected
 * result by reading the target back from GitHub and comparing hashes.
 *
 * **No blind replays.** This class never invokes any write operation on
 * GitHub. The only dependencies are [RequestStorePort] (read via
 * [RequestStorePort.find]) and [GitHubReadBackPort] (strictly read-only) — no write port
 * exists in scope, so replay is impossible by construction.
 *
 * **Read-only.** Reconciliation has no side effects: it does not update
 * the stored record’s status. Callers decide what to do with the outcome.
 *
 * **RTB-07.** Only hashes are read and compared — never request bodies
 * or file content.
 *
 * Both dependencies are constructor-injected, so tests substitute fakes and
 * production wires the real adapter + store.
 */
class OutcomeReconciler(
    private val requestStore: RequestStorePort,
    private val reader: GitHubReadBackPort
) {

    /**
     * Reconcile the request identified by [requestId] against what
     * GitHub currently reports for [target].
     *
     * @param requestId    identifier of the previously-recorded request
     * @param target       what to read back and compare
     * @param expectedHash hash the operation should have produced
     * @return one of [ReconciliationOutcome.Succeeded],
     *         [ReconciliationOutcome.Failed], [ReconciliationOutcome.ManualReview]
     * @throws IllegalArgumentException if [requestId] or [expectedHash] is blank
     */
    suspend fun reconcile(
        requestId: String,
        target: ReconciliationTarget,
        expectedHash: String
    ): ReconciliationOutcome {
        require(requestId.isNotBlank()) { "requestId must not be blank" }
        require(expectedHash.isNotBlank()) { "expectedHash must not be blank" }

        val record = try {
            requestStore.find(requestId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return ReconciliationOutcome.ManualReview(
                "Request storage unavailable for requestId=$requestId: ${e::class.simpleName ?: "Exception"}",
            )
        }
            ?: return ReconciliationOutcome.ManualReview(
                "No request record found for requestId=$requestId; " +
                    "cannot determine outcome."
            )

        val actualHash: String? = try {
            when (target) {
                is ReconciliationTarget.Branch ->
                    reader.readBranchTipHash(target.name)
                is ReconciliationTarget.File ->
                    reader.readFileBlobHash(target.path, target.ref)
                is ReconciliationTarget.PullRequest ->
                    reader.readPullRequestState(target.number)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return ReconciliationOutcome.ManualReview(
                "Read-back unavailable for ${describeTarget(target)}: ${e::class.simpleName ?: "Exception"}",
            )
        }

        return when {
            actualHash == null -> ReconciliationOutcome.Failed(
                reason = describeMissingTarget(record.operation, target),
                expectedHash = expectedHash,
                actualHash = null,
            )
            actualHash.isBlank() -> ReconciliationOutcome.ManualReview(
                "Incomplete or blank read-back hash for ${describeTarget(target)}",
            )
            actualHash == expectedHash -> ReconciliationOutcome.Succeeded(
                expectedHash = expectedHash,
                actualHash = actualHash,
            )
            // The target exists with another hash. That may mean the mutation never applied, or
            // that it applied and the target changed afterwards, so it is not decided here: the
            // request stays in manual review and is never replayed blindly (B9, `RTB-44`).
            else -> ReconciliationOutcome.ManualReview(
                "Hash mismatch for ${describeTarget(target)}: expected '$expectedHash' but found " +
                    "'$actualHash'; manual review required",
            )
        }
    }

    private fun describeTarget(target: ReconciliationTarget): String = when (target) {
        is ReconciliationTarget.Branch -> "branch '${target.name}'"
        is ReconciliationTarget.File -> "file '${target.path}' at ref '${target.ref}'"
        is ReconciliationTarget.PullRequest -> "pull request #${target.number}"
    }

    private fun describeMissingTarget(
        operation: String?,
        target: ReconciliationTarget
    ): String = "${describeTarget(target)} not found " +
        "(operation='${operation ?: UNKNOWN_OPERATION}'); the operation did not produce the target."

    private companion object {
        const val UNKNOWN_OPERATION = "unknown"
    }
}
