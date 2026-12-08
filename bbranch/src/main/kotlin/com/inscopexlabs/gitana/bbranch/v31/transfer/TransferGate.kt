package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierIdentity
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission

/**
 * One failure of the transfer gate.
 *
 * @property gate the gate that refused, written as T1 to T7.
 * @property code the stable code of the failure.
 * @property message what is wrong.
 */
data class TransferFailure(val gate: String, val code: String, val message: String)

/**
 * What the transfer gate decides.
 *
 * @property failures the failures of the transfer; an empty list means that it is valid.
 * @property evidence the facts that the gate proved.
 */
data class TransferGateOutcome(
    val failures: List<TransferFailure>,
    val evidence: Map<String, String>,
) {

    /** Whether the transfer may happen. */
    val accepted: Boolean get() = failures.isEmpty()

    /** The gates that refused. */
    val failedGates: List<String> get() = failures.map { failure -> failure.gate }.distinct()
}

/**
 * What the transfer gate reads.
 *
 * @property taskId the task that the response belongs to.
 * @property responseId the identifier of the response.
 * @property submission the record of the submission of the response.
 * @property signOff the sign-off of the operator, when there is one.
 * @property validation the trusted record of the validation of the response.
 * @property baseline the trusted baseline record of the task.
 * @property contract the contract of the task.
 * @property dependencyGraph the graph of the dependencies of the tasks.
 * @property dependencies the state and the output of the dependencies.
 * @property currentTaskHeadSha the head of the task that the transfer read.
 * @property currentTaskTree the tree of the head that the transfer read.
 * @property resultingTree the tree that the transfer would produce.
 * @property transferredPaths the paths whose content the transfer moves.
 * @property deletedPaths the paths that the transfer removes.
 * @property transferredContent the content that the transfer moves.
 * @property reportPaths the paths of the reports that the response carried.
 * @property lockHeld whether the transfer holds the lock of the task.
 * @property headUnchanged whether the head of the task moved since it was read.
 * @property acceptedWork the accepted work record that the transfer would commit.
 * @property recordChainProblems the problems of the chain of the trusted records.
 */
data class TransferGateInput(
    val taskId: String,
    val responseId: String,
    val submission: ResponseSubmission,
    val signOff: SignOffRecord?,
    val validation: ValidationRecord?,
    val baseline: TaskBaselineRecord,
    val contract: Btc12Contract,
    val dependencyGraph: DependencyGraph,
    val dependencies: DependencySnapshot,
    val currentTaskHeadSha: String,
    val currentTaskTree: Map<String, ByteArray>,
    val resultingTree: Map<String, ByteArray>,
    val transferredPaths: List<String>,
    val deletedPaths: List<String>,
    val transferredContent: Map<String, ByteArray>,
    val reportPaths: List<String>,
    val lockHeld: Boolean,
    val headUnchanged: Boolean,
    val acceptedWork: AcceptedWorkRecord,
    val recordChainProblems: List<String>,
)

/**
 * The gate of a transfer.
 *
 * The gate is the trust boundary of phase 4. It decides whether the accepted work of a
 * response may be moved into the branch of the task. Every check fails closed: a
 * missing, unverifiable or ambiguous fact is a refusal.
 *
 * The checks are the ones of section 6.2 of the addendum:
 *
 * - T1 a valid authenticated operator sign-off exists for the exact submitted SHA.
 * - T2 the required dependencies are in an allowed terminal state and their outputs are
 *   available.
 * - T3 the transfer lock is held and the head of the task has not changed.
 * - T4 only accepted, validated deliverable content is transferred; the reports and the
 *   dossier are excluded.
 * - T5 the identity of the frozen dossier is unchanged before the transfer.
 * - T6 the transfer record links the response, the prior head, the resulting head, the
 *   sign-off and the validation.
 * - T7 the state of the task after the transfer passes the integrity and the acceptance
 *   checks.
 */
object TransferGate {

    /** The identifiers of the checks. */
    const val T1: String = "T1"
    const val T2: String = "T2"
    const val T3: String = "T3"
    const val T4: String = "T4"
    const val T5: String = "T5"
    const val T6: String = "T6"
    const val T7: String = "T7"

    /**
     * Decides whether a transfer is valid.
     *
     * @return the failures of the transfer and the facts that the gate proved.
     */
    fun evaluate(input: TransferGateInput): TransferGateOutcome {
        val failures = mutableListOf<TransferFailure>()
        val evidence = linkedMapOf<String, String>()
        failures += checkT1(input)
        failures += checkT2(input)
        failures += checkT3(input)
        failures += checkT4(input)
        failures += checkT5(input)
        failures += checkT6(input)
        failures += checkT7(input)
        evidence["prior_task_head_sha"] = input.currentTaskHeadSha
        evidence["transferred_paths"] = input.transferredPaths.joinToString(",")
        evidence["sign_off_record_id"] = input.signOff?.recordId ?: ""
        evidence["validation_record_id"] = input.validation?.recordId ?: ""
        return TransferGateOutcome(failures, evidence)
    }

    /** T1: a valid authenticated operator sign-off exists for the exact submitted SHA. */
    private fun checkT1(input: TransferGateInput): List<TransferFailure> {
        val failures = mutableListOf<TransferFailure>()
        val signOff = input.signOff
        if (signOff == null) {
            return listOf(TransferFailure(T1, "SIGNOFF_MISSING", "No operator signed the response off."))
        }
        if (signOff.decision != SignOffDecision.ACCEPT) {
            failures += TransferFailure(T1, "SIGNOFF_REJECTS", "The operator rejected the response.")
        }
        if (signOff.taskId != input.taskId || signOff.responseId != input.responseId) {
            failures += TransferFailure(
                T1,
                "SIGNOFF_TARGET_MISMATCH",
                "The sign-off belongs to another task or to another response.",
            )
        }
        if (signOff.responseCommitSha != input.submission.commitSha) {
            failures += TransferFailure(
                T1,
                "SIGNOFF_NOT_BOUND",
                "The sign-off does not bind to the exact submitted response.",
            )
        }
        if (signOff.operatorSubject.isBlank() || signOff.operatorIdentityRecordId.isBlank()) {
            failures += TransferFailure(
                T1,
                "OPERATOR_NOT_PROVEN",
                "The sign-off does not name an authenticated operator.",
            )
        }
        val validation = input.validation
        if (validation == null) {
            failures += TransferFailure(T1, "VALIDATION_MISSING", "The response has no trusted validation record.")
            return failures
        }
        if (signOff.validationRecordId != validation.recordId) {
            failures += TransferFailure(T1, "VALIDATION_MISMATCH", "The sign-off names another validation record.")
        }
        if (validation.responseCommitSha != input.submission.commitSha) {
            failures += TransferFailure(
                T1,
                "VALIDATION_NOT_BOUND",
                "The validation record does not bind to the exact submitted response.",
            )
        }
        if (!validation.accepted) {
            failures += TransferFailure(T1, "VALIDATION_REFUSED", "The gate refused the response.")
        }
        return failures
    }

    /** T2: the dependencies are in an allowed terminal state and their outputs are there. */
    private fun checkT2(input: TransferGateInput): List<TransferFailure> =
        DependencyGate.refusals(input.dependencyGraph, input.taskId, input.dependencies).map { refusal ->
            TransferFailure(T2, "DEPENDENCY_NOT_READY", refusal)
        }

    /** T3: the lock is held and the head of the task has not changed. */
    private fun checkT3(input: TransferGateInput): List<TransferFailure> {
        val failures = mutableListOf<TransferFailure>()
        if (!input.lockHeld) {
            failures += TransferFailure(
                T3,
                "LOCK_NOT_HELD",
                "The transfer does not hold the lock of the task.",
            )
        }
        if (!input.headUnchanged) {
            failures += TransferFailure(
                T3,
                "HEAD_MOVED",
                "The head of the task changed while the transfer was prepared.",
            )
        }
        return failures
    }

    /** T4: only accepted, validated deliverable content is transferred. */
    private fun checkT4(input: TransferGateInput): List<TransferFailure> {
        val failures = mutableListOf<TransferFailure>()
        val approved = input.validation?.approvedPaths ?: emptyList()
        for (path in input.transferredPaths) {
            if (!approved.contains(path)) {
                failures += TransferFailure(
                    T4,
                    "PATH_NOT_APPROVED",
                    "The path " + path + " was not approved by the gate of the response.",
                )
            }
            if (!PathPolicy.isWithinApproved(path, input.contract.approvedWritePaths)) {
                failures += TransferFailure(
                    T4,
                    "PATH_OUTSIDE_APPROVED",
                    "The path " + path + " lies outside the approved write paths of the task.",
                )
            }
            for (reason in TransferPolicy.exclusionReasons(path)) {
                failures += TransferFailure(T4, "PATH_EXCLUDED", reason)
            }
            if (input.reportPaths.contains(path)) {
                failures += TransferFailure(
                    T4,
                    "REPORT_TRANSFERRED",
                    "The path " + path + " is a report of the response and is not transferred.",
                )
            }
        }
        for (path in input.deletedPaths) {
            if (!approved.contains(path)) {
                failures += TransferFailure(
                    T4,
                    "PATH_NOT_APPROVED",
                    "The path " + path + " was not approved by the gate of the response.",
                )
            }
            for (reason in TransferPolicy.exclusionReasons(path)) {
                failures += TransferFailure(T4, "PATH_EXCLUDED", reason)
            }
        }
        return failures
    }

    /** T5: the identity of the frozen dossier is unchanged before the transfer. */
    private fun checkT5(input: TransferGateInput): List<TransferFailure> =
        DossierIdentity.verify(input.baseline, dossierOf(input.currentTaskTree)).map { problem ->
            TransferFailure(T5, "DOSSIER_CHANGED", problem)
        }

    /** T6: the transfer record links the five facts of the transfer. */
    private fun checkT6(input: TransferGateInput): List<TransferFailure> {
        val failures = mutableListOf<TransferFailure>()
        val record = input.acceptedWork
        if (record.responseCommitSha != input.submission.commitSha) {
            failures += TransferFailure(
                T6,
                "RECORD_NOT_BOUND",
                "The accepted work record does not bind to the exact submitted response.",
            )
        }
        if (record.priorTaskHeadSha != input.currentTaskHeadSha) {
            failures += TransferFailure(
                T6,
                "RECORD_HEAD_MISMATCH",
                "The accepted work record names another head of the task.",
            )
        }
        if (record.signOffRecordId.isBlank() || record.signOffRecordId != input.signOff?.recordId) {
            failures += TransferFailure(
                T6,
                "RECORD_SIGNOFF_MISSING",
                "The accepted work record does not name the sign-off.",
            )
        }
        if (record.validationRecordId.isBlank() || record.validationRecordId != input.validation?.recordId) {
            failures += TransferFailure(
                T6,
                "RECORD_VALIDATION_MISSING",
                "The accepted work record does not name the validation.",
            )
        }
        if (record.transferredPaths.isEmpty() && record.deletedPaths.isEmpty()) {
            failures += TransferFailure(
                T6,
                "RECORD_EMPTY",
                "The accepted work record names no path at all.",
            )
        }
        return failures
    }

    /** T7: the state of the task after the transfer passes the integrity checks. */
    private fun checkT7(input: TransferGateInput): List<TransferFailure> {
        val failures = mutableListOf<TransferFailure>()
        for (problem in DossierIdentity.verify(input.baseline, dossierOf(input.resultingTree))) {
            failures += TransferFailure(T7, "DOSSIER_CHANGED", problem)
        }
        for ((path, bytes) in input.transferredContent) {
            val held = input.resultingTree[path]
            if (held == null || !held.contentEquals(bytes)) {
                failures += TransferFailure(
                    T7,
                    "CONTENT_MISMATCH",
                    "The path " + path + " does not carry the content that was accepted.",
                )
            }
        }
        for (path in input.deletedPaths) {
            if (input.resultingTree.containsKey(path)) {
                failures += TransferFailure(
                    T7,
                    "DELETION_NOT_APPLIED",
                    "The path " + path + " was not removed by the transfer.",
                )
            }
        }
        for (problem in input.recordChainProblems) {
            failures += TransferFailure(T7, "RECORD_CHAIN_BROKEN", problem)
        }
        return failures
    }

    /**
     * The files of the dossier that a tree holds.
     *
     * @param tree the tree of a revision of the task.
     */
    fun dossierOf(tree: Map<String, ByteArray>): DossierTree =
        DossierTree.of(tree.filterKeys { path -> path.startsWith(V31.DOSSIER_NAMESPACE) })

    /**
     * Checks the links of the trusted record of a transfer.
     *
     * The check runs after the commit, because only then is the resulting head of the
     * task known. It is the second half of T6: the record that the store holds has to
     * link every fact of the transfer, or the transfer is not complete.
     *
     * @param record the record of the transfer.
     * @param acceptedWork the accepted work record that the commit carries.
     * @param commit the commit that the transfer made.
     * @return the failures; an empty list means that the record is complete.
     */
    fun verifyRecordLinks(
        record: TransferRecord,
        acceptedWork: AcceptedWorkRecord,
        commit: String,
    ): List<TransferFailure> {
        val failures = mutableListOf<TransferFailure>()
        if (record.responseCommitSha != acceptedWork.responseCommitSha) {
            failures += TransferFailure(T6, "RECORD_NOT_BOUND", "The transfer record names another response commit.")
        }
        if (record.priorTaskHeadSha != acceptedWork.priorTaskHeadSha) {
            failures += TransferFailure(T6, "RECORD_HEAD_MISMATCH", "The transfer record names another prior head.")
        }
        if (record.resultingTaskHeadSha.isBlank() || record.resultingTaskHeadSha != commit) {
            failures += TransferFailure(
                T6,
                "RECORD_RESULT_MISMATCH",
                "The transfer record does not name the resulting head of the task.",
            )
        }
        if (record.signOffRecordId.isBlank() || record.signOffRecordId != acceptedWork.signOffRecordId) {
            failures += TransferFailure(T6, "RECORD_SIGNOFF_MISSING", "The transfer record does not name the sign-off.")
        }
        if (record.validationRecordId.isBlank() || record.validationRecordId != acceptedWork.validationRecordId) {
            failures += TransferFailure(
                T6,
                "RECORD_VALIDATION_MISSING",
                "The transfer record does not name the validation.",
            )
        }
        return failures
    }
}
