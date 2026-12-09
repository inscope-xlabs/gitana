package com.inscopexlabs.gitana.bbranch.v31.delivery

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.freeze.SecretPreflight
import com.inscopexlabs.gitana.bbranch.v31.patch.ResponsePatchPolicy
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.transfer.AcceptedWorkLedger
import com.inscopexlabs.gitana.bbranch.v31.transfer.DependencyGate
import com.inscopexlabs.gitana.bbranch.v31.transfer.DependencyGraph
import com.inscopexlabs.gitana.bbranch.v31.transfer.DependencySnapshot
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffRecord
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferRecord

/**
 * One failure of Final PR Gate P (section 7.3 of the addendum).
 *
 * @property gate the gate that refused, written as P1 to P8.
 * @property code the stable failure code.
 * @property message human-readable description of the violation.
 */
data class DeliveryFailure(val gate: String, val code: String, val message: String)

/**
 * Provenance bundle for one accepted response included in delivery.
 */
data class AcceptedResponseBundle(
    val submission: ResponseSubmission,
    val validation: ValidationRecord,
    val signOff: SignOffRecord,
    val transfer: TransferRecord,
    val expectedContent: Map<String, ByteArray>,
)

/**
 * Inputs evaluated by Final PR Gate P1–P8.
 */
data class DeliveryGateInput(
    val taskId: String,
    val contract: Btc12Contract,
    val baseline: TaskBaselineRecord,
    val deliveryBranch: String,
    val targetBranch: String,
    val originalBaseSha: String,
    val deliveryBaseSha: String,
    val currentTargetSha: String,
    val deliveryCommitSha: String,
    val deliveryCommitMessage: String,
    val prBaseTree: Map<String, ByteArray>,
    val deliveryTree: Map<String, ByteArray>,
    val fileModes: Map<String, String> = emptyMap(),
    val renamedOrCopiedPaths: List<String> = emptyList(),
    val acceptedResponses: List<AcceptedResponseBundle>,
    val ledger: AcceptedWorkLedger,
    val unresolvedRequiredResponses: List<String> = emptyList(),
    val dependencyGraph: DependencyGraph = DependencyGraph(emptyMap()),
    val dependencies: DependencySnapshot = DependencySnapshot(emptyMap(), emptyMap()),
    val staleMainPolicy: StaleMainPolicy = StaleMainPolicy.STRICT_BASE,
    val rebuildAuthorization: RebuildAuthorization? = null,
    val acceptanceReport: AcceptanceCheckReport?,
    val secretScanStatus: SecretScanStatus = SecretScanStatus.CLEAN,
    val recordChainProblems: List<String> = emptyList(),
)

/**
 * Result of Final PR Gate P1–P8.
 */
data class DeliveryGateOutcome(
    val failures: List<DeliveryFailure>,
    val evidence: Map<String, String>,
) {

    /** Whether the delivery branch is authorized to open the final PR. */
    val accepted: Boolean get() = failures.isEmpty()

    /** Distinct failed gate identifiers (P1..P8). */
    val failedGates: List<String> get() = failures.map { it.gate }.distinct()
}

/**
 * Final PR Gate P1–P8 (sections 7.3–7.5 of the addendum).
 *
 * Every check fails closed: missing, ambiguous, forged, or unverifiable evidence prevents PR
 * creation.
 *
 * - P1: PR diff introduces no `.build-branch/` path or copied dossier content.
 * - P2: Every included change maps to an accepted response and trusted transfer record.
 * - P3: All required responses and deliverables are accepted; no unresolved required response remains.
 * - P4: Final diff contains only contract-authorized target paths and operations.
 * - P5: Final tree passes applicable acceptance invariants and build/test checks.
 * - P6: Delivery base SHA and original task base SHA are recorded and stale-base policy is satisfied.
 * - P7: Provenance links task, contract, responses, sign-offs, transfers, and delivery commit.
 * - P8: No prohibited secret, binary, symlink, submodule, or generated artifact is introduced.
 */
object DeliveryGate {

    const val P1: String = "P1"
    const val P2: String = "P2"
    const val P3: String = "P3"
    const val P4: String = "P4"
    const val P5: String = "P5"
    const val P6: String = "P6"
    const val P7: String = "P7"
    const val P8: String = "P8"

    /** Evaluates all eight Final PR gate checks. */
    fun evaluate(input: DeliveryGateInput): DeliveryGateOutcome {
        val diff = computeDiff(input.prBaseTree, input.deliveryTree)
        val failures = mutableListOf<DeliveryFailure>()
        val evidence = linkedMapOf<String, String>()

        failures += checkP1(input, diff)
        failures += checkP2(input, diff)
        failures += checkP3(input)
        failures += checkP4(input, diff)
        failures += checkP5(input)
        failures += checkP6(input)
        failures += checkP7(input)
        failures += checkP8(input, diff)

        evidence["delivery_branch"] = input.deliveryBranch
        evidence["original_base_sha"] = input.originalBaseSha
        evidence["delivery_base_sha"] = input.deliveryBaseSha
        evidence["delivery_commit_sha"] = input.deliveryCommitSha
        evidence["changed_paths"] = diff.allChangedPaths.sorted().joinToString(",")
        evidence["response_ids"] = input.acceptedResponses.joinToString(",") { it.transfer.responseId }
        return DeliveryGateOutcome(failures, evidence)
    }

    private data class TreeDiff(
        val addedOrModified: Map<String, ByteArray>,
        val deleted: Set<String>,
    ) {
        val allChangedPaths: List<String> get() = (addedOrModified.keys + deleted).distinct()
    }

    private fun computeDiff(
        baseTree: Map<String, ByteArray>,
        headTree: Map<String, ByteArray>,
    ): TreeDiff {
        val addedOrModified = linkedMapOf<String, ByteArray>()
        for ((path, bytes) in headTree) {
            val baseBytes = baseTree[path]
            if (baseBytes == null || !baseBytes.contentEquals(bytes)) {
                addedOrModified[path] = bytes
            }
        }
        val deleted = baseTree.keys.filter { path -> !headTree.containsKey(path) }.toSet()
        return TreeDiff(addedOrModified, deleted)
    }

    /** P1: PR diff introduces no `.build-branch/` path or dossier content. */
    private fun checkP1(input: DeliveryGateInput, diff: TreeDiff): List<DeliveryFailure> {
        val failures = mutableListOf<DeliveryFailure>()
        val inspectedPaths = (diff.allChangedPaths + input.renamedOrCopiedPaths).distinct()
        for (path in inspectedPaths) {
            if (DeliveryExclusionPolicy.isReservedNamespacePath(path)) {
                failures += DeliveryFailure(
                    P1,
                    "DOSSIER_NAMESPACE_IN_PR",
                    "The PR diff introduces reserved namespace path $path.",
                )
            }
        }
        for (path in DeliveryExclusionPolicy.copiedDossierPaths(diff.addedOrModified, input.baseline)) {
            failures += DeliveryFailure(
                P1,
                "COPIED_DOSSIER_CONTENT",
                "The PR diff copies frozen dossier content into $path.",
            )
        }
        return failures
    }

    /** P2: Every included change maps to an accepted response and trusted transfer record. */
    private fun checkP2(input: DeliveryGateInput, diff: TreeDiff): List<DeliveryFailure> {
        val failures = mutableListOf<DeliveryFailure>()
        if (input.acceptedResponses.isEmpty()) {
            failures += DeliveryFailure(
                P2,
                "NO_ACCEPTED_RESPONSES",
                "Delivery includes no accepted and transferred responses.",
            )
            return failures
        }

        val acceptedModified = mutableSetOf<String>()
        val acceptedDeleted = mutableSetOf<String>()
        val finalExpectedBytes = linkedMapOf<String, ByteArray>()

        for (bundle in input.acceptedResponses) {
            acceptedModified += bundle.transfer.transferredPaths
            acceptedDeleted += bundle.transfer.deletedPaths
            bundle.transfer.transferredPaths.forEach { path ->
                bundle.expectedContent[path]?.let { bytes -> finalExpectedBytes[path] = bytes }
            }
            bundle.transfer.deletedPaths.forEach { path -> finalExpectedBytes.remove(path) }
        }

        for ((path, deliveredBytes) in diff.addedOrModified) {
            if (path !in acceptedModified) {
                failures += DeliveryFailure(
                    P2,
                    "UNACCEPTED_PATH_IN_PR",
                    "Changed path $path has no matching accepted transfer record.",
                )
                continue
            }
            val expected = finalExpectedBytes[path]
            if (expected != null && !expected.contentEquals(deliveredBytes)) {
                failures += DeliveryFailure(
                    P2,
                    "DELIVERED_CONTENT_MISMATCH",
                    "Delivered content at $path does not match accepted transfer content.",
                )
            }
        }

        for (path in diff.deleted) {
            if (path !in acceptedDeleted) {
                failures += DeliveryFailure(
                    P2,
                    "UNACCEPTED_DELETION_IN_PR",
                    "Deleted path $path has no matching accepted deletion in a transfer record.",
                )
            }
        }
        return failures
    }

    /** P3: All required responses and deliverables are accepted; no unresolved required response remains. */
    private fun checkP3(input: DeliveryGateInput): List<DeliveryFailure> {
        val failures = mutableListOf<DeliveryFailure>()
        if (input.unresolvedRequiredResponses.isNotEmpty()) {
            failures += DeliveryFailure(
                P3,
                "UNRESOLVED_REQUIRED_RESPONSES",
                "Required responses remain unresolved: ${input.unresolvedRequiredResponses.joinToString(", ")}.",
            )
        }
        for (refusal in DependencyGate.refusals(input.dependencyGraph, input.taskId, input.dependencies)) {
            failures += DeliveryFailure(P3, "DEPENDENCY_NOT_READY", refusal)
        }
        for (artifact in input.contract.requiredArtifacts) {
            val path = artifact.string("path") ?: continue
            val required = (artifact.fields["required"] as? com.inscopexlabs.gitana.bbranch.contract.JsonValue.Bool)?.value ?: true
            if (required && !input.deliveryTree.containsKey(path)) {
                failures += DeliveryFailure(
                    P3,
                    "REQUIRED_ARTIFACT_MISSING",
                    "Required deliverable artifact $path is missing from the delivery tree.",
                )
            }
        }
        return failures
    }

    /** P4: Final diff contains only contract-authorized target paths and operations. */
    private fun checkP4(input: DeliveryGateInput, diff: TreeDiff): List<DeliveryFailure> {
        val failures = mutableListOf<DeliveryFailure>()
        val targetRoots = input.contract.targetPaths
        val denied = (input.contract.deniedPaths + V31.DENIED_PATHS).distinct()

        for (path in (diff.allChangedPaths + input.renamedOrCopiedPaths).distinct()) {
            val rejection = PathPolicy.rejectionReason(path)
            if (rejection != null) {
                failures += DeliveryFailure(P4, "PATH_UNSAFE", "Path $path is invalid: $rejection")
                continue
            }
            if (PathPolicy.isDenied(path, denied)) {
                failures += DeliveryFailure(P4, "PATH_DENIED", "Path $path falls inside a denied path.")
                continue
            }
            if (!PathPolicy.isWithinApproved(path, input.contract.approvedWritePaths)) {
                failures += DeliveryFailure(P4, "PATH_NOT_APPROVED", "Path $path is outside contract approved_write_paths.")
            }
            if (targetRoots.isNotEmpty() && !PathPolicy.isWithinApproved(path, targetRoots)) {
                failures += DeliveryFailure(P4, "PATH_OUTSIDE_TARGET", "Path $path is outside contract acceptance.target_paths.")
            }
            val mode = input.fileModes[path]
            if (mode != null && mode != "100644" && mode != "100755") {
                failures += DeliveryFailure(
                    P4,
                    "OPERATION_MODE_NOT_ALLOWED",
                    "Path $path uses unsupported Git mode $mode.",
                )
            }
        }
        return failures
    }

    /** P5: Final tree passes applicable acceptance invariants and build/test checks. */
    private fun checkP5(input: DeliveryGateInput): List<DeliveryFailure> {
        val failures = mutableListOf<DeliveryFailure>()
        val frozenByPath = input.baseline.dossierFiles.associateBy { it.path }
        for (invariant in input.contract.checkableInvariants) {
            val frozen = frozenByPath[invariant.path]
            if (frozen == null) {
                failures += DeliveryFailure(
                    P5,
                    "INVARIANT_MISSING_FROM_DOSSIER",
                    "Checkable invariant ${invariant.path} is absent from the frozen baseline.",
                )
            } else if (invariant.sha256 != null && frozen.sha256 != invariant.sha256) {
                failures += DeliveryFailure(
                    P5,
                    "INVARIANT_HASH_MISMATCH",
                    "Checkable invariant ${invariant.path} does not match the frozen baseline hash.",
                )
            }
        }

        val report = input.acceptanceReport
        if (report == null) {
            failures += DeliveryFailure(
                P5,
                "ACCEPTANCE_CHECKS_MISSING",
                "No build/test or acceptance check report was provided for the delivery tree.",
            )
            return failures
        }
        val expectedDigest = AcceptanceCheckReport.treeDigestOf(input.deliveryTree)
        if (report.targetTreeDigest != expectedDigest) {
            failures += DeliveryFailure(
                P5,
                "ACCEPTANCE_CHECKS_STALE",
                "Acceptance check report covers a different tree than the materialized delivery tree.",
            )
        }
        if (!report.passed) {
            failures += DeliveryFailure(
                P5,
                "ACCEPTANCE_CHECKS_FAILED",
                "Acceptance and build/test checks failed: ${report.summary}",
            )
        }
        for (invariant in input.contract.checkableInvariants) {
            if (!report.verifiedInvariantIds.contains(invariant.path)) {
                failures += DeliveryFailure(
                    P5,
                    "INVARIANT_NOT_VERIFIED",
                    "Checkable invariant ${invariant.path} was not verified against the delivery tree.",
                )
            }
        }
        return failures
    }

    /** P6: Delivery base SHA and original task base SHA are recorded and stale-base policy is satisfied. */
    private fun checkP6(input: DeliveryGateInput): List<DeliveryFailure> {
        val failures = mutableListOf<DeliveryFailure>()
        if (!GitRefValidator.isExplicitCommitSha(input.originalBaseSha)) {
            failures += DeliveryFailure(
                P6,
                "INVALID_ORIGINAL_BASE_SHA",
                "Original task base_sha must be an explicit full Git commit SHA, not a pseudo-ref.",
            )
        }
        if (!GitRefValidator.isExplicitCommitSha(input.deliveryBaseSha)) {
            failures += DeliveryFailure(
                P6,
                "INVALID_DELIVERY_BASE_SHA",
                "Delivery base SHA must be an explicit full Git commit SHA, not a pseudo-ref.",
            )
        }
        if (input.originalBaseSha != input.baseline.baseSha) {
            failures += DeliveryFailure(
                P6,
                "ORIGINAL_BASE_SHA_MISMATCH",
                "Original base SHA differs from the frozen task baseline base_sha.",
            )
        }

        val mainAdvanced = input.currentTargetSha != input.baseline.baseSha
        if (!mainAdvanced) {
            if (input.deliveryBaseSha != input.baseline.baseSha) {
                failures += DeliveryFailure(
                    P6,
                    "DELIVERY_BASE_MISMATCH",
                    "Delivery base SHA must equal the task base_sha when main has not advanced.",
                )
            }
            return failures
        }

        when (input.staleMainPolicy) {
            StaleMainPolicy.STRICT_BASE -> {
                val auth = input.rebuildAuthorization
                if (auth == null) {
                    failures += DeliveryFailure(
                        P6,
                        "STALE_MAIN_PAUSED",
                        "Target branch ${input.targetBranch} moved from ${input.baseline.baseSha} to ${input.currentTargetSha}; strict-base policy pauses delivery until operator authorizes rebuild or recreates task.",
                    )
                    return failures
                }
                if (auth.taskId != input.taskId ||
                    auth.originalBaseSha != input.baseline.baseSha ||
                    auth.newBaseSha != input.currentTargetSha ||
                    auth.operatorSubject.isBlank() ||
                    auth.operatorIdentityRecordId.isBlank()
                ) {
                    failures += DeliveryFailure(
                        P6,
                        "REBUILD_AUTHORIZATION_INVALID",
                        "Operator rebuild authorization does not bind to the current target head ${input.currentTargetSha}.",
                    )
                }
                if (input.deliveryBaseSha != input.currentTargetSha) {
                    failures += DeliveryFailure(
                        P6,
                        "DELIVERY_BASE_NOT_REBUILT",
                        "Delivery base SHA ${input.deliveryBaseSha} does not match authorized new target SHA ${input.currentTargetSha}.",
                    )
                }
            }

            StaleMainPolicy.CONTROLLED_INTEGRATION -> {
                if (input.deliveryBaseSha != input.currentTargetSha) {
                    failures += DeliveryFailure(
                        P6,
                        "DELIVERY_BASE_NOT_CURRENT",
                        "Delivery base SHA ${input.deliveryBaseSha} must equal current target SHA ${input.currentTargetSha}.",
                    )
                }
            }
        }
        return failures
    }

    /** P7: Provenance links task, contract, responses, sign-offs, transfers, and delivery commit. */
    private fun checkP7(input: DeliveryGateInput): List<DeliveryFailure> {
        val failures = mutableListOf<DeliveryFailure>()
        for (problem in input.recordChainProblems) {
            failures += DeliveryFailure(P7, "RECORD_CHAIN_BROKEN", problem)
        }
        if (input.deliveryBranch != V31.deliveryBranch(input.taskId)) {
            failures += DeliveryFailure(
                P7,
                "DELIVERY_BRANCH_MISMATCH",
                "Delivery branch ${input.deliveryBranch} does not match ${V31.deliveryBranch(input.taskId)}.",
            )
        }
        if (input.baseline.taskId != input.taskId || input.contract.taskId != input.taskId) {
            failures += DeliveryFailure(P7, "TASK_ID_MISMATCH", "Task ID disagrees between contract, baseline, and delivery.")
        }
        if (input.baseline.contractSha != input.contract.contractSha || input.baseline.dossierManifestSha.isBlank()) {
            failures += DeliveryFailure(P7, "CONTRACT_SHA_MISMATCH", "Baseline contract_sha or dossier_manifest_sha is invalid or disagrees with contract.")
        }
        if (!GitRefValidator.isExplicitCommitSha(input.deliveryCommitSha)) {
            failures += DeliveryFailure(
                P7,
                "INVALID_DELIVERY_COMMIT_SHA",
                "Delivery commit SHA is missing or not a valid commit SHA.",
            )
        }

        val ledgerByResponse = input.ledger.entries.associateBy { it.responseId }
        for (bundle in input.acceptedResponses) {
            val rid = bundle.transfer.responseId
            if (bundle.submission.taskId != input.taskId || bundle.submission.responseId != rid ||
                bundle.submission.contractSha != input.contract.contractSha ||
                bundle.submission.dossierManifestSha != input.baseline.dossierManifestSha
            ) {
                failures += DeliveryFailure(P7, "SUBMISSION_PROVENANCE_MISMATCH", "Submission for $rid breaks provenance linkage.")
            }
            if (!bundle.validation.accepted || bundle.validation.taskId != input.taskId ||
                bundle.validation.responseId != rid ||
                bundle.validation.responseCommitSha != bundle.submission.commitSha ||
                bundle.validation.contractSha != input.contract.contractSha ||
                bundle.validation.dossierManifestSha != input.baseline.dossierManifestSha
            ) {
                failures += DeliveryFailure(P7, "VALIDATION_PROVENANCE_MISMATCH", "Validation record for $rid breaks provenance linkage.")
            }
            if (bundle.signOff.decision != SignOffDecision.ACCEPT ||
                bundle.signOff.taskId != input.taskId ||
                bundle.signOff.responseId != rid ||
                bundle.signOff.responseCommitSha != bundle.submission.commitSha ||
                bundle.signOff.contractSha != input.contract.contractSha ||
                bundle.signOff.dossierManifestSha != input.baseline.dossierManifestSha ||
                bundle.signOff.validationRecordId != bundle.validation.recordId ||
                bundle.signOff.operatorIdentityRecordId.isBlank()
            ) {
                failures += DeliveryFailure(P7, "SIGNOFF_PROVENANCE_MISMATCH", "Sign-off record for $rid breaks provenance linkage.")
            }
            if (bundle.transfer.taskId != input.taskId ||
                bundle.transfer.responseCommitSha != bundle.submission.commitSha ||
                bundle.transfer.signOffRecordId != bundle.signOff.recordId ||
                bundle.transfer.validationRecordId != bundle.validation.recordId
            ) {
                failures += DeliveryFailure(P7, "TRANSFER_PROVENANCE_MISMATCH", "Transfer record for $rid breaks provenance linkage.")
            }
            val ledgerEntry = ledgerByResponse[rid]
            if (ledgerEntry == null ||
                ledgerEntry.responseCommitSha != bundle.transfer.responseCommitSha ||
                ledgerEntry.signOffRecordId != bundle.transfer.signOffRecordId ||
                ledgerEntry.validationRecordId != bundle.transfer.validationRecordId
            ) {
                failures += DeliveryFailure(P7, "LEDGER_LINK_MISSING", "Accepted-work ledger entry for $rid is missing or inconsistent.")
            }
        }

        val trailers = DeliveryTrailers.parse(input.deliveryCommitMessage)
        val expectedResponses = input.acceptedResponses.joinToString(",") { it.transfer.responseId }
        if (trailers[DeliveryTrailers.TASK] != input.taskId ||
            trailers[DeliveryTrailers.CONTRACT_SHA] != input.contract.contractSha ||
            trailers[DeliveryTrailers.BASE_SHA] != input.originalBaseSha ||
            trailers[DeliveryTrailers.DELIVERY_BASE_SHA] != input.deliveryBaseSha ||
            trailers[DeliveryTrailers.RESPONSES] != expectedResponses
        ) {
            failures += DeliveryFailure(
                P7,
                "TRAILER_PROVENANCE_MISMATCH",
                "Delivery commit trailers do not match trusted provenance records.",
            )
        }
        return failures
    }

    /** P8: No prohibited secret, binary, symlink, submodule, or generated artifact is introduced. */
    private fun checkP8(input: DeliveryGateInput, diff: TreeDiff): List<DeliveryFailure> {
        val failures = mutableListOf<DeliveryFailure>()
        if (input.secretScanStatus != SecretScanStatus.CLEAN) {
            failures += DeliveryFailure(
                P8,
                "SECRET_SCANNER_NOT_CLEAN",
                "Authoritative secret scanner status is ${input.secretScanStatus.name}; failing closed.",
            )
        }
        for ((path, bytes) in diff.addedOrModified) {
            val mode = input.fileModes[path]
            if (mode != null && PathPolicy.isSymlink(mode)) {
                failures += DeliveryFailure(P8, "SYMLINK_PROHIBITED", "Symlink at $path is prohibited.")
            }
            if (mode != null && PathPolicy.isSubmodule(mode)) {
                failures += DeliveryFailure(P8, "SUBMODULE_PROHIBITED", "Submodule at $path is prohibited.")
            }
            if (DeliveryExclusionPolicy.isBinaryContent(bytes)) {
                failures += DeliveryFailure(P8, "BINARY_PROHIBITED", "Binary content at $path is prohibited.")
            } else {
                for (finding in SecretPreflight.scan(bytes)) {
                    failures += DeliveryFailure(P8, "SECRET_FOUND", "Path $path contains $finding.")
                }
            }
            if (bytes.size > ResponsePatchPolicy.MAX_PATCH_BYTES) {
                failures += DeliveryFailure(
                    P8,
                    "FILE_SIZE_EXCEEDED",
                    "Delivered file $path (${bytes.size} bytes) exceeds ${ResponsePatchPolicy.MAX_PATCH_BYTES} bytes.",
                )
            }
            if (DeliveryExclusionPolicy.isGeneratedArtifactPath(path)) {
                failures += DeliveryFailure(
                    P8,
                    "GENERATED_ARTIFACT_PROHIBITED",
                    "Path $path appears to be a generated build artifact.",
                )
            }
        }
        return failures
    }
}
