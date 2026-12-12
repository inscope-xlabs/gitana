package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchChangeKind
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.patch.InMemoryPatchApplier
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseLifecycle
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission

/**
 * The head of a task branch, as the trusted system reads it.
 *
 * @property sha the commit that the branch points at.
 * @property tree the files of the tree of that commit.
 */
data class TaskHead(val sha: String, val tree: Map<String, ByteArray>)

/**
 * The reader of the head of a task branch.
 *
 * The reader is how the trusted system sees the branch. It is read twice during a
 * transfer: once for the precondition of the transfer, and once before the commit, so
 * that a head that moved in between is detected.
 *
 * The reading is a suspending boundary: the provider is reached over the network, so the
 * reading happens on the dispatcher of the provider adapter and never on the thread of
 * the caller.
 */
interface TaskHeadReader {

    /** The head of the branch of the task in [repository]. */
    suspend fun head(repository: RepositoryRef, taskId: String): TaskHead
}

/**
 * The committer of a transfer.
 *
 * The committer writes the content of the transfer in one commit and moves the branch of
 * the task to it. It never merges the branch of the response into the branch of the task:
 * it writes the accepted content and the trusted ledger, and nothing else.
 */
interface TransferCommitter {

    /**
     * Commits the content of a transfer.
     *
     * @param repository the repository that owns the task.
     * @param taskId the task that the transfer belongs to.
     * @param files the content that the transfer writes.
     * @param deletedPaths the paths that the transfer removes.
     * @param message the message of the commit, with the trailers of the transfer.
     * @param parentSha the commit that the branch of the task points at.
     * @param operationId the identity of the commit.
     * @return the identifier of the commit.
     */
    suspend fun commit(
        repository: RepositoryRef,
        taskId: String,
        files: Map<String, ByteArray>,
        deletedPaths: List<String>,
        message: String,
        parentSha: String,
        operationId: String,
    ): String
}

/**
 * What the transfer reads.
 *
 * @property taskId the task that the response belongs to.
 * @property responseId the identifier of the response.
 * @property submission the record of the submission of the response.
 * @property signOff the sign-off of the operator.
 * @property validation the trusted record of the validation of the response.
 * @property baseline the trusted baseline record of the task.
 * @property contract the contract of the task.
 * @property dependencyGraph the graph of the dependencies of the tasks.
 * @property dependencies the state and the output of the dependencies.
 * @property acceptedPatches the patches that the gate of the response accepted.
 * @property reportPaths the paths of the reports that the response carried.
 * @property fromState the state that the response is in before the transfer.
 * @property holder who takes the lock of the task.
 * @property at when the transfer happens.
 */
data class TransferInput(
    val taskId: String,
    val responseId: String,
    val submission: ResponseSubmission,
    val signOff: SignOffRecord,
    val validation: ValidationRecord,
    val baseline: TaskBaselineRecord,
    val contract: Btc12Contract,
    val dependencyGraph: DependencyGraph,
    val dependencies: DependencySnapshot,
    val acceptedPatches: List<ParsedPatch>,
    val reportPaths: List<String>,
    val fromState: ResponseState,
    val holder: String,
    val at: String,
)

/**
 * The state that a transfer ended in.
 */
enum class TransferStatus {

    /** The accepted work of the response is in the accepted work of the task. */
    TRANSFERRED,

    /** The transfer met a conflict and waits for an explicit resolution. */
    CONFLICT,

    /** The transfer was refused by the gate. */
    REFUSED,

    /** The transfer started but did not finish. */
    FAILED,
}

/**
 * One conflict that a transfer met.
 *
 * @property path the path on which the accepted work and the accepted work of the task
 * disagree.
 * @property reason what the conflict is.
 */
data class TransferConflict(val path: String, val reason: String)

/**
 * What a transfer decided.
 *
 * @property status how the transfer ended.
 * @property failures the failures of the gate.
 * @property conflicts the conflicts that the transfer met.
 * @property record the trusted record of the transfer, when it happened.
 * @property tree the tree that the transfer produced.
 * @property evidence the facts that the gate proved.
 */
data class TransferOutcome(
    val status: TransferStatus,
    val failures: List<TransferFailure>,
    val conflicts: List<TransferConflict>,
    val record: TransferRecord?,
    val tree: Map<String, ByteArray>,
    val evidence: Map<String, String>,
) {

    /** Whether the accepted work of the response is in the task. */
    val accepted: Boolean get() = status == TransferStatus.TRANSFERRED
}

/**
 * The transfer of the accepted work of a response into the branch of its task.
 *
 * The transfer follows the procedure of section 6.3 of the addendum: it takes the lock of
 * the task, reads the head, revalidates the response against the accepted work that is
 * there now, attempts the transfer in an isolated tree, and only then commits. A conflict
 * is recorded and routed for an explicit resolution; it is never resolved by the machine.
 *
 * The whole response branch is never merged into the branch of the task. Only the
 * accepted content of the response and the trusted ledger of the task are written.
 *
 * @property lock the lock of the task.
 * @property committer the committer that writes the transfer.
 * @property store the trusted store that keeps the records.
 * @property heads the reader of the head of the branch of the task.
 */
class TransferExecutor(
    private val lock: TransferLock,
    private val committer: TransferCommitter,
    private val store: TrustedRecordStore,
    private val heads: TaskHeadReader,
) {

    /**
     * Transfers the accepted work of a response into the branch of its task.
     *
     * @param input what the transfer reads.
     * @return how the transfer ended.
     */
    suspend fun transfer(input: TransferInput): TransferOutcome {
        val repository = runCatching { RepositoryRef.parse(input.baseline.repository) }.getOrElse { error ->
            return TransferOutcome(
                status = TransferStatus.REFUSED,
                failures = listOf(
                    TransferFailure(
                        TransferGate.T1,
                        "REPOSITORY_INVALID",
                        error.message ?: "The baseline repository is missing or malformed.",
                    ),
                ),
                conflicts = emptyList(),
                record = null,
                tree = emptyMap(),
                evidence = emptyMap(),
            )
        }
        if (!lock.tryAcquire(input.taskId, input.holder, input.at)) {
            return TransferOutcome(
                status = TransferStatus.REFUSED,
                failures = listOf(
                    TransferFailure(
                        TransferGate.T3,
                        "LOCK_NOT_HELD",
                        "The lock of the task is held by " + (lock.holderOf(input.taskId) ?: "another holder") + ".",
                    ),
                ),
                conflicts = emptyList(),
                record = null,
                tree = emptyMap(),
                evidence = emptyMap(),
            )
        }
        try {
            val head = heads.head(repository, input.taskId)
            val application = applyAccepted(head.tree, input.acceptedPatches)
            val conflict = application.exceptionOrNull() as? TransferConflictException
            if (conflict != null) {
                return recordConflict(input, head, conflict)
            }
            val (appliedTree, changedPaths) = application.getOrThrow()
            val transferredPaths = changedPaths.filter { path -> appliedTree.containsKey(path) }
            val deletedPaths = changedPaths.filter { path -> !appliedTree.containsKey(path) }
            val transferredContent = transferredPaths.associateWith { path -> appliedTree.getValue(path) }

            val acceptedWork = AcceptedWorkRecord(
                taskId = input.taskId,
                responseId = input.responseId,
                responseCommitSha = input.submission.commitSha,
                priorTaskHeadSha = head.sha,
                signOffRecordId = input.signOff.recordId,
                validationRecordId = input.validation.recordId,
                operatorSubject = input.signOff.operatorSubject,
                transferredPaths = transferredPaths,
                deletedPaths = deletedPaths,
                transferredAt = input.at,
            )
            val ledger = ledgerOf(head.tree, input.taskId).with(
                LedgerEntry(
                    responseId = input.responseId,
                    responseCommitSha = input.submission.commitSha,
                    priorTaskHeadSha = head.sha,
                    signOffRecordId = input.signOff.recordId,
                    validationRecordId = input.validation.recordId,
                    acceptedAt = input.at,
                ),
            )
            val files = linkedMapOf<String, ByteArray>()
            transferredContent.forEach { (path, bytes) -> files[path] = bytes }
            files[TransferPolicy.responseRecordPath(input.responseId)] =
                Json.write(acceptedWork.toJson()).toByteArray(Charsets.UTF_8)
            files[TransferPolicy.ledgerPath(input.taskId)] =
                Json.write(ledger.toJson()).toByteArray(Charsets.UTF_8)

            val second = heads.head(repository, input.taskId)
            val gate = TransferGate.evaluate(
                TransferGateInput(
                    taskId = input.taskId,
                    responseId = input.responseId,
                    submission = input.submission,
                    signOff = input.signOff,
                    validation = input.validation,
                    baseline = input.baseline,
                    contract = input.contract,
                    dependencyGraph = input.dependencyGraph,
                    dependencies = input.dependencies,
                    currentTaskHeadSha = head.sha,
                    currentTaskTree = head.tree,
                    resultingTree = appliedTree,
                    transferredPaths = transferredPaths,
                    deletedPaths = deletedPaths,
                    transferredContent = transferredContent,
                    reportPaths = input.reportPaths,
                    lockHeld = true,
                    headUnchanged = second.sha == head.sha,
                    acceptedWork = acceptedWork,
                    recordChainProblems = store.verifyChain(),
                ),
            )
            if (!gate.accepted) {
                return TransferOutcome(
                    status = TransferStatus.REFUSED,
                    failures = gate.failures,
                    conflicts = emptyList(),
                    record = null,
                    tree = appliedTree,
                    evidence = gate.evidence,
                )
            }

            val operationId = "transfer-" + input.taskId + "-" + input.responseId + "-" + head.sha
            val commit = try {
                committer.commit(
                    repository = repository,
                    taskId = input.taskId,
                    files = files,
                    deletedPaths = deletedPaths,
                    message = message(input, acceptedWork),
                    parentSha = head.sha,
                    operationId = operationId,
                )
            } catch (error: Exception) {
                val failureRecord = store.append(
                    TransferRecord.FAILURE_KIND,
                    jsonObject(
                        "task_id" to JsonValue.Text(input.taskId),
                        "response_id" to JsonValue.Text(input.responseId),
                        "response_commit_sha" to JsonValue.Text(input.submission.commitSha),
                        "prior_task_head_sha" to JsonValue.Text(head.sha),
                        "reason" to JsonValue.Text(error.message ?: "Transfer commit failed."),
                        "recorded_at" to JsonValue.Text(input.at),
                    ),
                    input.at,
                )
                return TransferOutcome(
                    status = TransferStatus.FAILED,
                    failures = listOf(
                        TransferFailure(
                            TransferGate.T7,
                            "TRANSFER_COMMIT_FAILED",
                            "Transfer commit failed without modifying task head: " + (error.message ?: ""),
                        ),
                    ),
                    conflicts = emptyList(),
                    record = null,
                    tree = head.tree,
                    evidence = gate.evidence + mapOf("failure_record_id" to failureRecord.id),
                )
            }

            val record = TransferRecord(
                taskId = input.taskId,
                responseId = input.responseId,
                responseCommitSha = input.submission.commitSha,
                priorTaskHeadSha = head.sha,
                resultingTaskHeadSha = commit,
                signOffRecordId = input.signOff.recordId,
                validationRecordId = input.validation.recordId,
                operatorSubject = input.signOff.operatorSubject,
                transferredPaths = transferredPaths,
                deletedPaths = deletedPaths,
                excludedPaths = input.reportPaths,
                transferredAt = input.at,
            )
            val failures = mutableListOf<TransferFailure>()
            failures += TransferGate.verifyRecordLinks(record, acceptedWork, commit)
            failures += verifyCommitted(repository, input, files, deletedPaths, commit)
            val move = ResponseLifecycle.move(
                responseId = input.responseId,
                from = input.fromState,
                to = ResponseState.TRANSFERRED,
                actor = input.holder,
                at = input.at,
                note = "The accepted work of the response is in the accepted work of the task.",
            )
            if (move.isFailure) {
                failures += TransferFailure(
                    TransferGate.T7,
                    "STATE_MOVE_REFUSED",
                    "The response did not move to the transferred state: " +
                        (move.exceptionOrNull()?.message ?: ""),
                )
            }
            if (failures.isNotEmpty()) {
                return TransferOutcome(
                    status = TransferStatus.FAILED,
                    failures = failures,
                    conflicts = emptyList(),
                    record = record,
                    tree = appliedTree,
                    evidence = gate.evidence,
                )
            }
            val stored = store.append(TransferRecord.KIND, record.toJson(), input.at)
            return TransferOutcome(
                status = TransferStatus.TRANSFERRED,
                failures = emptyList(),
                conflicts = emptyList(),
                record = record.copy(recordId = stored.id),
                tree = appliedTree,
                evidence = gate.evidence + mapOf("resulting_task_head_sha" to commit),
            )
        } finally {
            lock.release(input.taskId, input.holder)
        }
    }

    /** Records a conflict and routes it for an explicit resolution. */
    private fun recordConflict(
        input: TransferInput,
        head: TaskHead,
        conflict: TransferConflictException,
    ): TransferOutcome {
        val recorded = store.append(
            TransferRecord.CONFLICT_KIND,
            jsonObject(
                "task_id" to JsonValue.Text(input.taskId),
                "response_id" to JsonValue.Text(input.responseId),
                "response_commit_sha" to JsonValue.Text(input.submission.commitSha),
                "prior_task_head_sha" to JsonValue.Text(head.sha),
                "path" to JsonValue.Text(conflict.path),
                "reason" to JsonValue.Text(conflict.reason),
                "recorded_at" to JsonValue.Text(input.at),
            ),
            input.at,
        )
        val move = ResponseLifecycle.move(
            responseId = input.responseId,
            from = input.fromState,
            to = ResponseState.CONFLICT,
            actor = input.holder,
            at = input.at,
            note = "The transfer met a conflict on " + conflict.path + ".",
        )
        val failures = mutableListOf<TransferFailure>()
        if (move.isFailure) {
            failures += TransferFailure(
                TransferGate.T7,
                "STATE_MOVE_REFUSED",
                "The response did not move to the conflict state: " + (move.exceptionOrNull()?.message ?: ""),
            )
        }
        return TransferOutcome(
            status = TransferStatus.CONFLICT,
            failures = failures,
            conflicts = listOf(TransferConflict(conflict.path, conflict.reason)),
            record = null,
            tree = head.tree,
            evidence = mapOf("conflict_record_id" to recorded.id),
        )
    }

    /**
     * Checks that the branch of the task carries what the commit wrote.
     *
     * The check reads the branch back, so that the transfer is not only made but proven.
     */
    private suspend fun verifyCommitted(
        repository: RepositoryRef,
        input: TransferInput,
        files: Map<String, ByteArray>,
        deletedPaths: List<String>,
        commit: String,
    ): List<TransferFailure> {
        val failures = mutableListOf<TransferFailure>()
        val after = heads.head(repository, input.taskId)
        if (after.sha != commit) {
            failures += TransferFailure(
                TransferGate.T7,
                "COMMIT_NOT_HEAD",
                "The branch of the task does not point at the commit of the transfer.",
            )
            return failures
        }
        for ((path, bytes) in files) {
            val held = after.tree[path]
            if (held == null || !held.contentEquals(bytes)) {
                failures += TransferFailure(
                    TransferGate.T7,
                    "CONTENT_NOT_COMMITTED",
                    "The path " + path + " does not carry what the transfer committed.",
                )
            }
        }
        for (path in deletedPaths) {
            if (after.tree.containsKey(path)) {
                failures += TransferFailure(
                    TransferGate.T7,
                    "DELETION_NOT_COMMITTED",
                    "The path " + path + " was not removed by the transfer.",
                )
            }
        }
        return failures
    }

    /**
     * Applies the accepted patches to the tree of the head of the task.
     *
     * The application happens in a copy of the tree, so that the attempt is isolated: a
     * patch that does not apply leaves the tree of the task untouched.
     */
    private fun applyAccepted(
        tree: Map<String, ByteArray>,
        patches: List<ParsedPatch>,
    ): Result<Pair<Map<String, ByteArray>, List<String>>> {
        var current = tree
        val changed = mutableListOf<String>()
        for (patch in patches) {
            val applied = InMemoryPatchApplier.apply(current, patch)
            if (applied.isFailure) {
                val error = applied.exceptionOrNull()!!
                return Result.failure(
                    TransferConflictException(
                        conflictingPath(tree, patch),
                        error.message ?: "The patch does not apply to the accepted work of the task.",
                    ),
                )
            }
            val result = applied.getOrThrow()
            current = result.tree
            changed += result.changedPaths
        }
        return Result.success(current to changed.distinct())
    }

    /**
     * The path on which a patch and the accepted work of the task disagree.
     *
     * @param tree the tree of the head of the task.
     * @param patch the patch that does not apply.
     */
    private fun conflictingPath(tree: Map<String, ByteArray>, patch: ParsedPatch): String {
        for (section in patch.files) {
            when (section.kind) {
                PatchChangeKind.ADD -> if (tree.containsKey(section.effectivePath)) {
                    return section.effectivePath
                }

                PatchChangeKind.MODIFY -> if (!tree.containsKey(section.effectivePath)) {
                    return section.effectivePath
                }

                PatchChangeKind.DELETE -> if (!tree.containsKey(section.effectivePath)) {
                    return section.effectivePath
                }
            }
        }
        return patch.files.firstOrNull()?.effectivePath ?: ""
    }

    /** The ledger of the accepted work of the task, with one more entry. */
    private fun ledgerOf(tree: Map<String, ByteArray>, taskId: String): AcceptedWorkLedger {
        val ledger = AcceptedWorkLedger.parse(tree[TransferPolicy.ledgerPath(taskId)])
        return if (ledger.taskId.isBlank()) AcceptedWorkLedger(taskId, ledger.entries) else ledger
    }

    /** The message of the commit of a transfer, with the trailers that trace it. */
    private fun message(input: TransferInput, acceptedWork: AcceptedWorkRecord): String = buildString {
        appendLine("Transfer the accepted work of the response " + input.responseId)
        appendLine()
        appendLine("Build-Branch-Task-Id: " + input.taskId)
        appendLine("Build-Branch-Response-Id: " + input.responseId)
        appendLine("Build-Branch-Response-Commit: " + input.submission.commitSha)
        appendLine("Build-Branch-Sign-Off-Record: " + acceptedWork.signOffRecordId)
        appendLine("Build-Branch-Validation-Record: " + acceptedWork.validationRecordId)
        appendLine("Build-Branch-Operator: " + acceptedWork.operatorSubject)
        appendLine("Build-Branch-Prior-Task-Head: " + acceptedWork.priorTaskHeadSha)
        appendLine("Build-Branch-Transferred-Paths: " + acceptedWork.transferredPaths.joinToString(","))
    }
}

/**
 * The conflict that a transfer met.
 *
 * @property path the path on which the accepted work and the task disagree.
 * @property reason what the conflict is.
 */
private class TransferConflictException(
    val path: String,
    val reason: String,
) : IllegalStateException(reason)
