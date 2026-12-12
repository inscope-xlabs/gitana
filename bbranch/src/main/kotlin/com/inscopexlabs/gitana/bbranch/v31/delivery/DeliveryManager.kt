package com.inscopexlabs.gitana.bbranch.v31.delivery

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.patch.InMemoryPatchApplier
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.transfer.AcceptedWorkLedger
import com.inscopexlabs.gitana.bbranch.v31.transfer.DependencyGraph
import com.inscopexlabs.gitana.bbranch.v31.transfer.DependencySnapshot
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferPolicy
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferRecord

/**
 * The current head and tree of the repository target branch (for example `main`).
 */
data class TargetBranchHead(
    val branch: String,
    val sha: String,
    val tree: Map<String, ByteArray>,
    val modes: Map<String, String> = emptyMap(),
)

/**
 * Reads the current head of the target branch before materializing delivery.
 *
 * The reading is a suspending boundary: the provider is reached over the network, so the
 * reading happens on the dispatcher of the provider adapter and never on the thread of
 * the caller.
 */
interface TargetBranchReader {
    suspend fun head(repository: RepositoryRef, branch: String): TargetBranchHead
}

/**
 * Writes the materialized delivery commit onto `delivery/<task-id>` from an explicit commit SHA.
 */
interface DeliveryBranchCommitter {
    suspend fun commit(
        repository: RepositoryRef,
        taskId: String,
        branch: String,
        baseSha: String,
        baseTree: Map<String, ByteArray>,
        files: Map<String, ByteArray>,
        deletedPaths: List<String>,
        message: String,
        operationId: String,
    ): String
}

/**
 * Specification for opening the final pull request from `delivery/<task-id>`.
 */
data class PullRequestSpec(
    val taskId: String,
    val headBranch: String,
    val baseBranch: String,
    val baseSha: String,
    val headCommitSha: String,
    val title: String,
    val body: String,
)

/**
 * Result returned after opening the final pull request.
 */
data class OpenedPullRequest(
    val number: Int,
    val url: String,
    val headBranch: String,
    val baseBranch: String,
    val baseSha: String,
    val headCommitSha: String,
)

/**
 * Opens the final pull request after Gate P1–P8 succeeds.
 */
interface PullRequestClient {
    suspend fun createPullRequest(repository: RepositoryRef, spec: PullRequestSpec): OpenedPullRequest
}

/**
 * Runs build/test and invariant acceptance checks against the materialized delivery tree.
 */
fun interface AcceptanceCheckRunner {
    fun evaluate(deliveryTree: Map<String, ByteArray>, deliveryCommitSha: String): AcceptanceCheckReport
}

/**
 * Accepted response transfer and its validated patches queued for final delivery materialization.
 */
data class AcceptedTransferInput(
    val submission: ResponseSubmission,
    val validation: ValidationRecord,
    val signOff: SignOffRecord,
    val transfer: TransferRecord,
    val acceptedPatches: List<ParsedPatch>,
)

/**
 * Complete input to [DeliveryManager.deliver].
 */
data class DeliveryInput(
    val taskId: String,
    val contract: Btc12Contract,
    val baseline: TaskBaselineRecord,
    val targetBranch: String = "main",
    val acceptedTransfers: List<AcceptedTransferInput>,
    val unresolvedRequiredResponses: List<String> = emptyList(),
    val dependencyGraph: DependencyGraph = DependencyGraph(emptyMap()),
    val dependencies: DependencySnapshot = DependencySnapshot(emptyMap(), emptyMap()),
    val staleMainPolicy: StaleMainPolicy = StaleMainPolicy.STRICT_BASE,
    val rebuildAuthorization: RebuildAuthorization? = null,
    val acceptanceRunner: AcceptanceCheckRunner,
    val secretScanStatus: SecretScanStatus = SecretScanStatus.CLEAN,
    val prTitle: String = "Deliver ${contract.taskId ?: taskId}",
    val at: String,
)

/**
 * Terminal or paused outcome of delivery materialization.
 */
enum class DeliveryStatus {
    DELIVERED,
    PAUSED_STALE_MAIN,
    CONFLICT,
    REFUSED,
    FAILED,
}

/**
 * Outcome returned by [DeliveryManager.deliver].
 */
data class DeliveryOutcome(
    val status: DeliveryStatus,
    val failures: List<DeliveryFailure>,
    val conflicts: List<String>,
    val record: DeliveryRecord?,
    val staleMainRecord: StaleMainRecord?,
    val pullRequest: OpenedPullRequest?,
    val deliveryTree: Map<String, ByteArray>,
    val evidence: Map<String, String>,
) {
    val delivered: Boolean get() = status == DeliveryStatus.DELIVERED
}

/**
 * Materializes accepted task work onto a fresh `delivery/<task-id>` branch, enforces Gate P1–P8
 * and the `V31-OI-12` stale-`main` policy, and opens the final PR (section 7 of the addendum).
 *
 * The Delivery Manager NEVER merges `task/<task-id>` wholesale into `main` or `delivery/<task-id>`,
 * and never introduces `.build-branch/` artifacts into the final PR.
 */
class DeliveryManager(
    private val targetHeads: TargetBranchReader,
    private val taskHeads: TaskHeadReader,
    private val deliveryCommitter: DeliveryBranchCommitter,
    private val pullRequests: PullRequestClient,
    private val store: TrustedRecordStore,
) {

    /**
     * Executes Phase 5 delivery materialization and Gate P1–P8 verification.
     */
    suspend fun deliver(input: DeliveryInput): DeliveryOutcome {
        val repository = runCatching { RepositoryRef.parse(input.baseline.repository) }.getOrElse { error ->
            return refusedOutcome(
                failures = listOf(
                    DeliveryFailure(
                        DeliveryGate.P1,
                        "REPOSITORY_INVALID",
                        error.message ?: "The baseline repository is missing or malformed.",
                    ),
                ),
                tree = emptyMap(),
            )
        }
        val targetHead = targetHeads.head(repository, input.targetBranch)
        val deliveryBranch = V31.deliveryBranch(input.taskId)

        if (!GitRefValidator.isExplicitCommitSha(targetHead.sha)) {
            return refusedOutcome(
                failures = listOf(
                    DeliveryFailure(
                        DeliveryGate.P6,
                        "INVALID_TARGET_SHA",
                        "Target branch ${input.targetBranch} head '${targetHead.sha}' is not an explicit Git commit SHA.",
                    ),
                ),
                tree = targetHead.tree,
            )
        }

        // Enforce V31-OI-12 strict-base pause before materializing any delivery branch or PR.
        val mainAdvanced = targetHead.sha != input.baseline.baseSha
        if (mainAdvanced && input.staleMainPolicy == StaleMainPolicy.STRICT_BASE && input.rebuildAuthorization == null) {
            val staleEvent = StaleMainRecord(
                taskId = input.taskId,
                originalBaseSha = input.baseline.baseSha,
                observedTargetSha = targetHead.sha,
                targetBranch = input.targetBranch,
                policy = input.staleMainPolicy.wire,
                detectedAt = input.at,
            )
            val stored = store.append(StaleMainRecord.KIND, staleEvent.toJson(), input.at)
            val pausedRecord = staleEvent.copy(recordId = stored.id)
            return DeliveryOutcome(
                status = DeliveryStatus.PAUSED_STALE_MAIN,
                failures = listOf(
                    DeliveryFailure(
                        DeliveryGate.P6,
                        "STALE_MAIN_PAUSED",
                        "Target branch ${input.targetBranch} advanced from ${input.baseline.baseSha} to ${targetHead.sha}; strict-base policy pauses delivery.",
                    ),
                ),
                conflicts = emptyList(),
                record = null,
                staleMainRecord = pausedRecord,
                pullRequest = null,
                deliveryTree = targetHead.tree,
                evidence = mapOf(
                    "original_base_sha" to input.baseline.baseSha,
                    "observed_target_sha" to targetHead.sha,
                    "stale_main_record_id" to stored.id,
                ),
            )
        }

        if (input.acceptedTransfers.isEmpty()) {
            return refusedOutcome(
                failures = listOf(
                    DeliveryFailure(
                        DeliveryGate.P2,
                        "NO_ACCEPTED_RESPONSES",
                        "Delivery requires at least one accepted response transfer.",
                    ),
                ),
                tree = targetHead.tree,
            )
        }

        val taskHead = taskHeads.head(repository, input.taskId)
        val ledger = AcceptedWorkLedger.parse(taskHead.tree[TransferPolicy.ledgerPath(input.taskId)])

        // Materialize ONLY accepted deliverables onto targetHead.tree — never merge task/<task-id>.
        var workingTree = targetHead.tree.toMutableMap()
        val workingModes = targetHead.modes.toMutableMap()
        val changedPaths = linkedSetOf<String>()
        val deletedPaths = linkedSetOf<String>()
        val bundles = mutableListOf<AcceptedResponseBundle>()

        for (item in input.acceptedTransfers) {
            var appliedForResponseTree = workingTree.toMap()
            val touchedForResponse = linkedSetOf<String>()
            for (patch in item.acceptedPatches) {
                val applied = InMemoryPatchApplier.apply(appliedForResponseTree, patch)
                if (applied.isFailure) {
                    val reason = applied.exceptionOrNull()?.message ?: "Patch does not apply cleanly onto delivery base."
                    val conflictPaths = patch.files.map { it.effectivePath }.ifEmpty { listOf("") }
                    store.append(
                        DeliveryRecord.CONFLICT_KIND,
                        jsonObject(
                            "task_id" to JsonValue.Text(input.taskId),
                            "response_id" to JsonValue.Text(item.transfer.responseId),
                            "delivery_base_sha" to JsonValue.Text(targetHead.sha),
                            "reason" to JsonValue.Text(reason),
                            "recorded_at" to JsonValue.Text(input.at),
                        ),
                        input.at,
                    )
                    return DeliveryOutcome(
                        status = DeliveryStatus.CONFLICT,
                        failures = emptyList(),
                        conflicts = conflictPaths,
                        record = null,
                        staleMainRecord = null,
                        pullRequest = null,
                        deliveryTree = targetHead.tree,
                        evidence = mapOf("delivery_base_sha" to targetHead.sha),
                    )
                }
                val result = applied.getOrThrow()
                appliedForResponseTree = result.tree
                touchedForResponse += result.changedPaths
            }

            // Restrict materialized writes strictly to paths approved & transferred in TransferRecord.
            val allowedTransferred = item.transfer.transferredPaths.toSet()
            val allowedDeleted = item.transfer.deletedPaths.toSet()
            val expectedContent = linkedMapOf<String, ByteArray>()

            for (path in touchedForResponse) {
                if (DeliveryExclusionPolicy.isReservedNamespacePath(path)) {
                    continue
                }
                if (appliedForResponseTree.containsKey(path)) {
                    if (path in allowedTransferred) {
                        val bytes = appliedForResponseTree.getValue(path)
                        workingTree[path] = bytes
                        workingModes.putIfAbsent(path, "100644")
                        expectedContent[path] = bytes
                        changedPaths += path
                        deletedPaths.remove(path)
                    } else {
                        return refusedOutcome(
                            failures = listOf(
                                DeliveryFailure(
                                    DeliveryGate.P2,
                                    "UNACCEPTED_PATH_IN_PATCH",
                                    "Materialized change at $path is not covered by transfer record ${item.transfer.responseId}.",
                                ),
                            ),
                            tree = workingTree,
                        )
                    }
                } else {
                    if (path in allowedDeleted) {
                        workingTree.remove(path)
                        workingModes.remove(path)
                        deletedPaths += path
                        changedPaths.remove(path)
                    } else {
                        return refusedOutcome(
                            failures = listOf(
                                DeliveryFailure(
                                    DeliveryGate.P2,
                                    "UNACCEPTED_DELETION_IN_PATCH",
                                    "Materialized deletion at $path is not covered by transfer record ${item.transfer.responseId}.",
                                ),
                            ),
                            tree = workingTree,
                        )
                    }
                }
            }

            bundles += AcceptedResponseBundle(
                submission = item.submission,
                validation = item.validation,
                signOff = item.signOff,
                transfer = item.transfer,
                expectedContent = expectedContent,
            )
        }

        val responseIds = bundles.map { it.transfer.responseId }
        val commitMessage = DeliveryTrailers.formatCommitMessage(
            taskId = input.taskId,
            contractSha = input.contract.contractSha,
            originalBaseSha = input.baseline.baseSha,
            deliveryBaseSha = targetHead.sha,
            responseIds = responseIds,
        )

        val materializedFiles = changedPaths.associateWith { path -> workingTree.getValue(path) }
        val operationId = "delivery-${input.taskId}-${targetHead.sha}-${responseIds.joinToString("-")}"
        val deliveryCommitSha = deliveryCommitter.commit(
            repository = repository,
            taskId = input.taskId,
            branch = deliveryBranch,
            baseSha = targetHead.sha,
            baseTree = targetHead.tree,
            files = materializedFiles,
            deletedPaths = deletedPaths.toList(),
            message = commitMessage,
            operationId = operationId,
        )

        val acceptanceReport = input.acceptanceRunner.evaluate(workingTree, deliveryCommitSha)
        val latestTarget = targetHeads.head(repository, input.targetBranch)
        val gate = DeliveryGate.evaluate(
            DeliveryGateInput(
                taskId = input.taskId,
                contract = input.contract,
                baseline = input.baseline,
                deliveryBranch = deliveryBranch,
                targetBranch = input.targetBranch,
                originalBaseSha = input.baseline.baseSha,
                deliveryBaseSha = targetHead.sha,
                currentTargetSha = latestTarget.sha,
                deliveryCommitSha = deliveryCommitSha,
                deliveryCommitMessage = commitMessage,
                prBaseTree = targetHead.tree,
                deliveryTree = workingTree,
                fileModes = workingModes,
                acceptedResponses = bundles,
                ledger = ledger,
                unresolvedRequiredResponses = input.unresolvedRequiredResponses,
                dependencyGraph = input.dependencyGraph,
                dependencies = input.dependencies,
                staleMainPolicy = input.staleMainPolicy,
                rebuildAuthorization = input.rebuildAuthorization,
                acceptanceReport = acceptanceReport,
                secretScanStatus = input.secretScanStatus,
                recordChainProblems = store.verifyChain(),
            ),
        )
        if (!gate.accepted) {
            return refusedOutcome(failures = gate.failures, tree = workingTree, evidence = gate.evidence)
        }

        val pr = pullRequests.createPullRequest(
            repository = repository,
            spec = PullRequestSpec(
                taskId = input.taskId,
                headBranch = deliveryBranch,
                baseBranch = input.targetBranch,
                baseSha = targetHead.sha,
                headCommitSha = deliveryCommitSha,
                title = input.prTitle,
                body = buildPrBody(input, targetHead.sha, deliveryCommitSha, responseIds, acceptanceReport),
            ),
        )

        val record = DeliveryRecord(
            taskId = input.taskId,
            deliveryBranch = deliveryBranch,
            targetBranch = input.targetBranch,
            originalBaseSha = input.baseline.baseSha,
            deliveryBaseSha = targetHead.sha,
            deliveryCommitSha = deliveryCommitSha,
            contractSha = input.contract.contractSha,
            dossierManifestSha = input.baseline.dossierManifestSha,
            responseIds = responseIds,
            signOffRecordIds = bundles.map { it.signOff.recordId },
            transferRecordIds = bundles.map { it.transfer.recordId },
            deliveredPaths = changedPaths.toList(),
            deletedPaths = deletedPaths.toList(),
            rebuildAuthorizationRecordId = input.rebuildAuthorization?.recordId,
            prNumber = pr.number,
            prUrl = pr.url,
            deliveredAt = input.at,
        )
        val stored = store.append(DeliveryRecord.KIND, record.toJson(), input.at)
        return DeliveryOutcome(
            status = DeliveryStatus.DELIVERED,
            failures = emptyList(),
            conflicts = emptyList(),
            record = record.copy(recordId = stored.id),
            staleMainRecord = null,
            pullRequest = pr,
            deliveryTree = workingTree,
            evidence = gate.evidence + mapOf(
                "delivery_record_id" to stored.id,
                "pr_number" to pr.number.toString(),
            ),
        )
    }

    private fun refusedOutcome(
        failures: List<DeliveryFailure>,
        tree: Map<String, ByteArray>,
        evidence: Map<String, String> = emptyMap(),
    ): DeliveryOutcome = DeliveryOutcome(
        status = DeliveryStatus.REFUSED,
        failures = failures,
        conflicts = emptyList(),
        record = null,
        staleMainRecord = null,
        pullRequest = null,
        deliveryTree = tree,
        evidence = evidence,
    )

    private fun buildPrBody(
        input: DeliveryInput,
        deliveryBaseSha: String,
        deliveryCommitSha: String,
        responseIds: List<String>,
        acceptanceReport: AcceptanceCheckReport,
    ): String = buildString {
        appendLine("Task: ${input.taskId}")
        appendLine("Contract SHA: ${input.contract.contractSha}")
        appendLine("Original Base SHA: ${input.baseline.baseSha}")
        appendLine("Delivery Base SHA: $deliveryBaseSha")
        appendLine("Delivery Commit SHA: $deliveryCommitSha")
        appendLine("Accepted Responses: ${responseIds.joinToString(", ")}")
        appendLine("Checks: ${acceptanceReport.summary} (${acceptanceReport.toolVersion})")
    }
}
