package com.inscopexlabs.gitana.bbranch.v31.response

import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchParseResult
import com.inscopexlabs.gitana.bbranch.delivery.patch.UnifiedDiffParser
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.delivery.SecretScanStatus
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.patch.InMemoryPatchApplier
import com.inscopexlabs.gitana.bbranch.v31.patch.ResponsePatchPolicy
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord

/**
 * One failure of the gate of a response.
 *
 * @property gate the gate that refused, written as R1 to R10.
 * @property code the stable code of the failure.
 * @property message what is wrong.
 */
data class ResponseGateFailure(val gate: String, val code: String, val message: String)

/**
 * What the gate of a response reads.
 *
 * @property issuance the record of the issuance of the response.
 * @property submission the record of the submission of the response.
 * @property contract the contract of the task.
 * @property baseline the trusted baseline record of the task.
 * @property inheritedDossier the dossier that the branch of the response carries.
 * @property deliverables the files that the response carries under the deliverables root.
 * @property reports the files that the response carries under the reports root.
 * @property baseTree the tree of the revision that the response is based on.
 * @property ancestry the ancestry of the commit of the response.
 * @property changedPaths the paths that the commit of the response changed.
 */
data class ResponseGateInput(
    val issuance: ResponseIssuance,
    val submission: ResponseSubmission,
    val contract: Btc12Contract,
    val baseline: TaskBaselineRecord,
    val inheritedDossier: DossierTree,
    val deliverables: Map<String, ByteArray>,
    val reports: Map<String, ByteArray>,
    val baseTree: Map<String, ByteArray>,
    val ancestry: List<String>,
    val changedPaths: List<String>,
    val secretScanStatus: SecretScanStatus = SecretScanStatus.CLEAN,
)

/**
 * What the gate of a response decides.
 *
 * @property failures the failures of the response; an empty list means that it is valid.
 * @property evidence the facts that the gate proved.
 */
data class ResponseGateOutcome(
    val failures: List<ResponseGateFailure>,
    val evidence: Map<String, String>,
) {

    /** Whether the response may be signed off. */
    val accepted: Boolean get() = failures.isEmpty()

    /** The gates that refused. */
    val failedGates: List<String> get() = failures.map { failure -> failure.gate }.distinct()
}

/**
 * The gate of a response.
 *
 * The gate is the trust boundary of phase 3. It reads the response that an agent
 * submitted and decides whether that response may be signed off. Every check fails
 * closed: a missing, invalid, unverifiable or ambiguous fact is a refusal.
 *
 * The checks are the ones of section 5.3 of the addendum:
 *
 * - R1 the response descends from the recorded issue base.
 * - R2 the changed paths lie in the roots that the response may write in.
 * - R3 the exit report exists and satisfies the normative schema.
 * - R4 the deliverables are complete and conform to the enabled delivery mode.
 * - R5 every patch parses and applies to the declared target base.
 * - R6 the result of the patch is authorised by the path and the operation policy.
 * - R7 no secret, binary, oversized file, traversal or symlink escape.
 * - R8 the issuance, the branch, the ancestry and the metadata of the response agree.
 * - R9 the inherited dossier is the dossier that was frozen.
 * - R10 the budgets of the response are respected.
 */
object ResponseGate {

    /** The identifiers of the checks. */
    const val R1: String = "R1"
    const val R2: String = "R2"
    const val R3: String = "R3"
    const val R4: String = "R4"
    const val R5: String = "R5"
    const val R6: String = "R6"
    const val R7: String = "R7"
    const val R8: String = "R8"
    const val R9: String = "R9"
    const val R10: String = "R10"

    /** The file that carries the exit report. */
    const val EXIT_REPORT_PATH: String = ".build-branch/response/reports/exit.yaml"

    /**
     * Decides whether a response is valid.
     *
     * @return the failures of the response and the facts that the gate proved.
     */
    fun evaluate(input: ResponseGateInput): ResponseGateOutcome {
        val failures = mutableListOf<ResponseGateFailure>()
        val evidence = linkedMapOf<String, String>()
        failures += checkR1(input, evidence)
        failures += checkR2(input)
        val report = checkR3(input, failures)
        checkR4(input, report, failures)
        val patches = checkR5(input, failures, evidence)
        checkR6(input, patches, failures)
        checkR7(input, patches, failures)
        checkR8(input, report, failures)
        failures += checkR9(input)
        checkR10(input, failures)
        return ResponseGateOutcome(failures, evidence)
    }

    /** R1: the response descends from the recorded issue base. */
    private fun checkR1(input: ResponseGateInput, evidence: MutableMap<String, String>): List<ResponseGateFailure> {
        val failures = mutableListOf<ResponseGateFailure>()
        if (input.issuance.taskIssueHeadSha != input.issuance.issueBaseSha) {
            failures += ResponseGateFailure(
                R1,
                "ISSUE_BASE_UNAUTHORISED",
                "The recorded issue base is not the head of the task that was authorised at the issuance.",
            )
        }
        if (!input.ancestry.contains(input.issuance.issueBaseSha)) {
            failures += ResponseGateFailure(
                R1,
                "ANCESTRY_MISSING",
                "The response does not descend from the recorded issue base.",
            )
        }
        evidence["issue_base_sha"] = input.issuance.issueBaseSha
        evidence["response_commit_sha"] = input.submission.commitSha
        return failures
    }

    /** R2: the changed paths lie in the roots that the response may write in. */
    private fun checkR2(input: ResponseGateInput): List<ResponseGateFailure> {
        val failures = mutableListOf<ResponseGateFailure>()
        for (refusal in ResponseWritePolicy.refusals(input.changedPaths)) {
            failures += ResponseGateFailure(R2, "PATH_OUTSIDE_ROOTS", refusal)
        }
        for (path in input.changedPaths) {
            if (path.startsWith(V31.DOSSIER_NAMESPACE)) {
                failures += ResponseGateFailure(
                    R2,
                    "DOSSIER_TOUCHED",
                    "The response changed " + path + ", which lies in the dossier.",
                )
            }
        }
        return failures
    }

    /** R3: the exit report exists and satisfies the normative schema. */
    private fun checkR3(
        input: ResponseGateInput,
        failures: MutableList<ResponseGateFailure>,
    ): ExitReport? {
        val bytes = input.reports[EXIT_REPORT_PATH]
        if (bytes == null) {
            failures += ResponseGateFailure(R3, "EXIT_REPORT_MISSING", "The response carries no exit report.")
            return null
        }
        val report = try {
            ExitReport.parse(String(bytes, Charsets.UTF_8))
        } catch (expected: IllegalArgumentException) {
            failures += ResponseGateFailure(R3, "EXIT_REPORT_MALFORMED", "The exit report cannot be read.")
            return null
        }
        for (violation in ExitReport.violations(report)) {
            failures += ResponseGateFailure(R3, "EXIT_REPORT_INVALID", violation)
        }
        if (report.transport != input.issuance.expectedDeliveryMode) {
            failures += ResponseGateFailure(
                R3,
                "TRANSPORT_MISMATCH",
                "The response used the transport " + (report.transport ?: "") +
                    " and not the transport that it was issued for.",
            )
        }
        return report
    }

    /** R4: the deliverables are complete and conform to the delivery mode. */
    private fun checkR4(
        input: ResponseGateInput,
        report: ExitReport?,
        failures: MutableList<ResponseGateFailure>,
    ) {
        if (report == null) {
            return
        }
        val named = report.deliverables
        for (path in named) {
            if (!path.startsWith(V31.DELIVERABLES_ROOT)) {
                failures += ResponseGateFailure(
                    R4,
                    "DELIVERABLE_OUTSIDE_ROOT",
                    "The deliverable " + path + " lies outside the deliverables root.",
                )
                continue
            }
            if (!path.endsWith(".patch")) {
                failures += ResponseGateFailure(
                    R4,
                    "DELIVERABLE_NOT_A_PATCH",
                    "The deliverable " + path + " is not a patch file.",
                )
                continue
            }
            if (!input.deliverables.containsKey(path)) {
                failures += ResponseGateFailure(
                    R4,
                    "DELIVERABLE_MISSING",
                    "The deliverable " + path + " is named by the report but is not in the response.",
                )
            }
        }
        for (path in input.deliverables.keys) {
            if (!named.contains(path)) {
                failures += ResponseGateFailure(
                    R4,
                    "DELIVERABLE_UNDECLARED",
                    "The response carries " + path + ", which the exit report does not name.",
                )
            }
        }
    }

    /** R5: every patch parses and applies to the declared target base. */
    private fun checkR5(
        input: ResponseGateInput,
        failures: MutableList<ResponseGateFailure>,
        evidence: MutableMap<String, String>,
    ): Map<String, com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch> {
        val patches = linkedMapOf<String, com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch>()
        for ((path, bytes) in input.deliverables) {
            when (val parsed = UnifiedDiffParser.parse(String(bytes, Charsets.UTF_8), path)) {
                is PatchParseResult.Failure -> {
                    for (rejection in parsed.rejections) {
                        failures += ResponseGateFailure(
                            R5,
                            "PATCH_REJECTED",
                            "The patch " + path + " was refused: " + rejection.message,
                        )
                    }
                }

                is PatchParseResult.Success -> {
                    patches[path] = parsed.patch
                    val applied = InMemoryPatchApplier.apply(input.baseTree, parsed.patch)
                    applied.onSuccess { result ->
                        evidence["applied_" + path] = result.changedPaths.joinToString(",")
                    }
                    applied.onFailure { reason ->
                        failures += ResponseGateFailure(
                            R5,
                            "PATCH_DOES_NOT_APPLY",
                            "The patch " + path + " does not apply to the target base: " + reason.message,
                        )
                    }
                }
            }
        }
        return patches
    }

    /** R6: the result of the patch is authorised by the path and the operation policy. */
    private fun checkR6(
        input: ResponseGateInput,
        patches: Map<String, com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch>,
        failures: MutableList<ResponseGateFailure>,
    ) {
        val changed = mutableListOf<String>()
        for (patch in patches.values) {
            changed += ResponsePatchPolicy.touchedPaths(patch)
        }
        val refusals = ResponsePatchPolicy.pathRefusals(
            changed.distinct(),
            input.contract.approvedWritePaths,
            input.contract.deniedPaths,
        )
        for (refusal in refusals) {
            failures += ResponseGateFailure(R6, "PATH_NOT_AUTHORISED", refusal)
        }
    }

    /** R7: no secret, binary, oversized file, traversal or symlink escape. */
    private fun checkR7(
        input: ResponseGateInput,
        patches: Map<String, com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch>,
        failures: MutableList<ResponseGateFailure>,
    ) {
        if (input.secretScanStatus != SecretScanStatus.CLEAN) {
            failures += ResponseGateFailure(
                R7,
                "SECRET_SCANNER_NOT_CLEAN",
                "Authoritative secret scanner status is ${input.secretScanStatus.name}; failing closed.",
            )
        }
        for ((path, bytes) in input.deliverables) {
            val patch = patches[path]
            if (patch != null) {
                for (refusal in ResponsePatchPolicy.limitRefusals(bytes.size, patch)) {
                    failures += ResponseGateFailure(R7, "LIMIT_EXCEEDED", refusal)
                }
            }
            for (refusal in ResponsePatchPolicy.secretRefusals(bytes)) {
                failures += ResponseGateFailure(R7, "SECRET_FOUND", refusal)
            }
        }
    }

    /** R8: the issuance, the branch, the ancestry and the metadata agree. */
    private fun checkR8(
        input: ResponseGateInput,
        report: ExitReport?,
        failures: MutableList<ResponseGateFailure>,
    ) {
        val issuance = input.issuance
        val submission = input.submission
        if (submission.taskId != issuance.taskId) {
            failures += ResponseGateFailure(R8, "TASK_MISMATCH", "The submission names another task.")
        }
        if (submission.responseId != issuance.responseId) {
            failures += ResponseGateFailure(R8, "RESPONSE_MISMATCH", "The submission names another response.")
        }
        if (submission.issueBaseSha != issuance.issueBaseSha) {
            failures += ResponseGateFailure(R8, "ISSUE_BASE_MISMATCH", "The submission names another issue base.")
        }
        if (submission.contractSha != issuance.contractSha) {
            failures += ResponseGateFailure(R8, "CONTRACT_MISMATCH", "The submission names another contract.")
        }
        if (submission.transport != issuance.expectedDeliveryMode) {
            failures += ResponseGateFailure(R8, "TRANSPORT_MISMATCH", "The submission used another transport.")
        }
        if (report == null) {
            return
        }
        if (report.taskId != issuance.taskId) {
            failures += ResponseGateFailure(R8, "TASK_MISMATCH", "The exit report names another task.")
        }
        if (report.responseId != issuance.responseId) {
            failures += ResponseGateFailure(R8, "RESPONSE_MISMATCH", "The exit report names another response.")
        }
        if (report.assignmentId != issuance.assignmentId) {
            failures += ResponseGateFailure(R8, "ASSIGNMENT_MISMATCH", "The exit report names another assignment.")
        }
        if (report.contractSha != issuance.contractSha) {
            failures += ResponseGateFailure(R8, "CONTRACT_MISMATCH", "The exit report names another contract.")
        }
        if (report.issueBaseSha != issuance.issueBaseSha) {
            failures += ResponseGateFailure(R8, "ISSUE_BASE_MISMATCH", "The exit report names another issue base.")
        }
    }

    /** R9: the inherited dossier is the dossier that was frozen. */
    private fun checkR9(input: ResponseGateInput): List<ResponseGateFailure> {
        val problems = ResponseWritePolicy.dossierRefusals(input.inheritedDossier, input.baseline)
        return problems.map { problem ->
            ResponseGateFailure(R9, "DOSSIER_CHANGED", problem)
        }
    }

    /** R10: the budgets of the response are respected. */
    private fun checkR10(input: ResponseGateInput, failures: MutableList<ResponseGateFailure>) {
        val budgets = input.contract.budgets ?: return
        val reportBytes = input.reports.values.sumOf { bytes -> bytes.size }
        if (reportBytes > budgets.reportBytesMax) {
            failures += ResponseGateFailure(
                R10,
                "BUDGET_EXCEEDED",
                "The reports of the response hold " + reportBytes + " bytes but the budget allows " +
                    budgets.reportBytesMax + ".",
            )
        }
        val deliverableBytes = input.deliverables.values.sumOf { bytes -> bytes.size }
        if (deliverableBytes > budgets.deliverablesBytes) {
            failures += ResponseGateFailure(
                R10,
                "BUDGET_EXCEEDED",
                "The deliverables of the response hold " + deliverableBytes + " bytes but the budget allows " +
                    budgets.deliverablesBytes + ".",
            )
        }
    }
}
