package com.inscopexlabs.gitana.bbranch.provision

import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.TreeEntry
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.PatchDeliveryStatus
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator

/**
 * The provisioning of a task from its frozen contract.
 *
 * The provisioning creates the branch, writes the contract, the task sheet and the
 * attached inputs onto it, and reads every file back to prove that the branch carries
 * what it should (addendum, stage 3).
 *
 * Every external step carries an operation id in the journal, so that a retry asks the
 * journal whether the step already succeeded instead of doing it twice. The token of the
 * operator is never written, never logged and never part of a file.
 *
 * Standard 1, Stage 3: a failure of the provider is reported as a failure of the
 * provisioning, with the reason in plain language.
 */
class ContractProvisioner(
    private val gitHub: BBranchGitHubPort,
    private val journal: OperationJournal,
    private val identity: TaskIdentityGenerator,
) {

    /**
     * Provisions the branch of the task.
     *
     * @param contract the frozen contract of the task.
     * @param inputs the content of the attached inputs, by their path in the contract.
     * @return the task after the provisioning.
     */
    suspend fun provision(
        contract: BuildTaskContract,
        inputs: Map<String, String> = emptyMap(),
    ): ProvisionedTask {
        val reference = repositoryRef(contract)
        val branch = contract.repository.branch.ifBlank { identity.branchName(contract.task.taskId) }
        val base = resolveBase(contract, reference)
        val taskDirectory = identity.taskDirectory(contract.task.taskId)

        val files = linkedMapOf<String, String>()
        files[taskDirectory + "/contract.json"] = TaskFileRenderer.renderContract(contract)
        files[taskDirectory + "/task.json"] = TaskFileRenderer.renderTaskJson(contract)
        files[taskDirectory + "/TASK.md"] = TaskFileRenderer.renderTaskMarkdown(contract)
        files[taskDirectory + "/" + TaskFileRenderer.AGENTS_FILE_NAME] = TaskFileRenderer.renderAgentsMarkdown()
        TaskFileRenderer.renderAccessPages().forEach { (path, content) -> files[taskDirectory + "/" + path] = content }
        contract.inputs.forEach { input ->
            val content = inputs[input.path] ?: return@forEach
            files[taskDirectory + "/inputs/" + input.path] = content
        }

        createBranch(reference, branch, base, contract.task.taskId, files)
        files.forEach { (path, content) ->
            writeFile(reference, branch, path, content, contract.task.taskId)
        }
        files.forEach { (path, content) ->
            verifyFile(reference, branch, path, content)
        }

        val currentHeadSha = gitHub.readBranchHead(reference, branch) ?: base
        return ProvisionedTask(
            taskId = contract.task.taskId,
            executionId = contract.task.executionId,
            repository = contract.repository.repository,
            branch = branch,
            title = contract.task.title,
            baseCommitSha = base,
            templateRevision = contract.repository.templateRevision,
            contractDigest = contract.digest(),
            writtenPaths = files.keys.toList(),
            deliverables = contract.delivery.requiredArtifacts.map { deliverable ->
                DeliverableStatus(
                    path = deliverable.path,
                    required = deliverable.required,
                    mediaType = deliverable.mediaType.orEmpty(),
                    state = "pending",
                )
            },
            prompt = AgentHandoffPromptBuilder.buildForContract(contract, currentHeadSha),
            state = ProvisioningState.PROVISIONED,
            branchHeadSha = currentHeadSha,
        )
    }

    /**
     * Rewrites the task files on the existing task branch for a new contract revision (CON-7)
     * in one atomic commit on top of [expectedBranchHeadSha], verifies every written file,
     * and issues a new handoff that explicitly states the old handoff is void.
     */
    suspend fun update(
        contract: BuildTaskContract,
        expectedBranchHeadSha: String,
        revision: Int,
        previousDigestVoided: String,
        previousWrittenPaths: List<String> = emptyList(),
        inputs: Map<String, String> = emptyMap(),
    ): ProvisionedTask {
        val reference = repositoryRef(contract)
        val branch = contract.repository.branch.ifBlank { identity.branchName(contract.task.taskId) }
        val taskDirectory = identity.taskDirectory(contract.task.taskId)

        val liveHead = gitHub.readBranchHead(reference, branch)
            ?: throw TaskUpdateRefusedException(
                TaskUpdateRefusal(
                    reason = TaskUpdateRefusalReason.BRANCH_MISSING,
                    message = "The task branch $branch no longer exists on ${reference.fullName}.",
                ),
            )
        if (expectedBranchHeadSha.isBlank() || liveHead != expectedBranchHeadSha) {
            throw TaskUpdateRefusedException(
                TaskUpdateRefusal(
                    reason = TaskUpdateRefusalReason.BRANCH_HEAD_MISMATCH,
                    message = "The remote branch head ($liveHead) is not the recorded head ($expectedBranchHeadSha).",
                ),
            )
        }

        val files = linkedMapOf<String, String>()
        files[taskDirectory + "/contract.json"] = TaskFileRenderer.renderContract(contract)
        files[taskDirectory + "/task.json"] = TaskFileRenderer.renderTaskJson(contract)
        files[taskDirectory + "/TASK.md"] = TaskFileRenderer.renderTaskMarkdown(contract)
        files[taskDirectory + "/" + TaskFileRenderer.AGENTS_FILE_NAME] = TaskFileRenderer.renderAgentsMarkdown()
        TaskFileRenderer.renderAccessPages().forEach { (path, content) -> files[taskDirectory + "/" + path] = content }
        contract.inputs.forEach { input ->
            val targetPath = taskDirectory + "/inputs/" + input.path
            val content = inputs[input.path]
                ?: runCatching { gitHub.downloadFile(reference, branch, targetPath).toString(Charsets.UTF_8) }.getOrNull()
                ?: return@forEach
            files[targetPath] = content
        }
        val deletedInputPaths = previousWrittenPaths
            .filter { it.startsWith(taskDirectory + "/inputs/") && it !in files.keys }

        val operationId = operationId(contract.task.taskId, "update-r$revision")
        recordIntent(operationId, contract.task.taskId, OperationType.COMMIT, reference, branch, expectedBranchHeadSha)

        val entries = mutableListOf<TreeEntry>()
        files.forEach { (path, content) ->
            val blobSha = gitHub.createBlob(reference, content.toByteArray(Charsets.UTF_8))
            entries += TreeEntry(path = path, mode = FILE_MODE, type = "blob", sha = blobSha)
        }
        deletedInputPaths.forEach { path ->
            entries += TreeEntry(path = path, mode = FILE_MODE, type = "blob", sha = null)
        }
        val baseTreeSha = gitHub.readCommitTree(reference, expectedBranchHeadSha)
        val treeSha = gitHub.createTree(reference, baseTreeSha, entries)
        val commitSha = gitHub.createCommit(
            repository = reference,
            message = "Build Branch update ${contract.task.taskId} revision $revision",
            treeSha = treeSha,
            parents = listOf(expectedBranchHeadSha),
        )
        gitHub.updateRef(reference, branch, commitSha)

        files.forEach { (path, content) ->
            verifyFile(reference, branch, path, content)
        }

        val currentHeadSha = gitHub.readBranchHead(reference, branch) ?: commitSha
        journal.record(
            operationId,
            "updated task contract revision $revision at commit $currentHeadSha",
        )
        val base = contract.repository.baseRevision.ifBlank { currentHeadSha }
        return ProvisionedTask(
            taskId = contract.task.taskId,
            executionId = contract.task.executionId,
            repository = contract.repository.repository,
            branch = branch,
            title = contract.task.title,
            baseCommitSha = base,
            templateRevision = contract.repository.templateRevision,
            contractDigest = contract.digest(),
            writtenPaths = files.keys.toList(),
            deliverables = contract.delivery.requiredArtifacts.map { deliverable ->
                DeliverableStatus(
                    path = deliverable.path,
                    required = deliverable.required,
                    mediaType = deliverable.mediaType.orEmpty(),
                    state = "pending",
                )
            },
            prompt = AgentHandoffPromptBuilder.buildForContract(
                contract = contract,
                baseCommitSha = currentHeadSha,
                contractRevision = revision,
                supersededDigest = previousDigestVoided,
            ),
            state = ProvisioningState.PROVISIONED,
            branchHeadSha = currentHeadSha,
        )
    }

    /**
     * Creates or adopts the branch of the task.
     *
     * An existing branch is adopted only when its head equals [base], or when every commit
     * between its head and [base] is recorded by [journal] for [taskId]. Foreign or
     * unverified branches are refused with a clear reason without modification (RCV-2).
     */
    private suspend fun createBranch(
        reference: RepositoryRef,
        branch: String,
        base: String,
        taskId: String,
        files: Map<String, String>,
    ) {
        val operation = operationId(taskId, "branch")
        val existingHead = gitHub.readBranchHead(reference, branch)
        if (existingHead != null) {
            verifyExistingBranch(reference, branch, base, existingHead, taskId, files)
            if (!journal.isDone(operation)) {
                recordIntent(operation, taskId, OperationType.CREATE_BRANCH, reference, branch, base)
                journal.record(
                    operation,
                    "the branch was adopted at " + existingHead + " from " + base,
                )
            }
            return
        }
        if (journal.isDone(operation)) {
            throw IllegalStateException(
                "The branch " + branch + " in " + reference.fullName +
                    " was recorded in the journal, but it no longer exists on the provider.",
            )
        }
        recordIntent(operation, taskId, OperationType.CREATE_BRANCH, reference, branch, base)
        gitHub.createBranch(reference, branch, base)
        journal.record(operation, "the branch was created from " + base)
    }

    private suspend fun verifyExistingBranch(
        reference: RepositoryRef,
        branch: String,
        base: String,
        headSha: String,
        taskId: String,
        files: Map<String, String>,
    ) {
        if (headSha == base) {
            return
        }
        val recordedCommits = recordedWriteCommits(taskId)
        val visited = linkedSetOf<String>()
        var current = headSha
        while (current != base) {
            if (!visited.add(current)) {
                throw IllegalStateException(
                    "The branch " + branch + " in " + reference.fullName +
                        " contains a commit cycle at " + current + " and cannot be adopted.",
                )
            }
            if (visited.size > MAX_COMMIT_WALK_DEPTH) {
                throw IllegalStateException(
                    "The branch " + branch + " in " + reference.fullName +
                        " has more commits above base " + base +
                        " than provisioning can verify and cannot be adopted.",
                )
            }
            if (!recordedCommits.contains(current) &&
                !adoptInterruptedWrite(reference, current, taskId, files)
            ) {
                throw IllegalStateException(
                    "The branch " + branch + " in " + reference.fullName +
                        " already exists at " + headSha + ", and commit " + current +
                        " above base " + base + " is not recorded in the operation journal.",
                )
            }
            val commitInfo = gitHub.readCommitInfo(reference, current)
            if (commitInfo.parents.size != 1) {
                throw IllegalStateException(
                    "The branch " + branch + " in " + reference.fullName +
                        " has commit " + current + " with " + commitInfo.parents.size +
                        " parents; expected a linear chain from base " + base + ".",
                )
            }
            current = commitInfo.parents.single()
        }
    }

    /**
     * Recognises a write that reached the provider before its outcome was recorded (PIR-014).
     *
     * The commit is adopted only when an unfinished write of this task names the one path the
     * commit changed, and the commit holds exactly the content that write would have sent.
     * Anything else stays unrecognised, so the branch is refused (RCV-2).
     */
    private suspend fun adoptInterruptedWrite(
        reference: RepositoryRef,
        commitSha: String,
        taskId: String,
        files: Map<String, String>,
    ): Boolean {
        val parent = gitHub.readCommitInfo(reference, commitSha).parents.singleOrNull() ?: return false
        val change = gitHub.compareChanges(reference, parent, commitSha).singleOrNull() ?: return false
        val content = files[change.path] ?: return false
        val operation = operationId(taskId, "write", change.path)
        val state = journal.state(operation)
        if (state != OperationOutcomeState.STARTED && state != OperationOutcomeState.OUTCOME_UNKNOWN) {
            return false
        }
        val stored = gitHub.readFileAtCommit(reference, commitSha, change.path) ?: return false
        if (stored.toString(Charsets.UTF_8) != content) {
            return false
        }
        journal.record(operation, WRITE_COMMIT_PREFIX + commitSha)
        return true
    }

    /**
     * Writes one file onto the branch and records the resulting commit head in the journal.
     */
    private suspend fun writeFile(
        reference: RepositoryRef,
        branch: String,
        path: String,
        content: String,
        taskId: String,
    ) {
        val operation = operationId(taskId, "write", path)
        if (journal.isDone(operation)) {
            return
        }
        recordIntent(operation, taskId, OperationType.WRITE_FILE, reference, branch, baseSha = "")
        gitHub.writeFile(reference, branch, path, content)
        val resultingHead = gitHub.readBranchHead(reference, branch)
        val detail = if (!resultingHead.isNullOrBlank()) {
            WRITE_COMMIT_PREFIX + resultingHead
        } else {
            WRITE_DETAIL_FALLBACK
        }
        journal.record(operation, detail)
    }

    /** Records the intent of one external step before its effect (PR-6). */
    private suspend fun recordIntent(
        operationId: String,
        taskId: String,
        type: OperationType,
        reference: RepositoryRef,
        branch: String,
        baseSha: String,
    ) {
        journal.recordIntent(
            OperationIntent(
                operationId = operationId,
                taskId = taskId,
                operationType = type,
                repository = reference.fullName,
                branch = branch,
                baseSha = baseSha,
                recordedAtMillis = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun recordedWriteCommits(taskId: String): Set<String> =
        journal.detailsWithPrefix(operationId(taskId, "write", "")).values
            .mapNotNull(::commitShaFromWriteDetail)
            .toSet()

    private fun commitShaFromWriteDetail(detail: String): String? {
        if (!detail.startsWith(WRITE_COMMIT_PREFIX)) {
            return null
        }
        return detail.removePrefix(WRITE_COMMIT_PREFIX)
            .trim()
            .takeIf { sha -> sha.isNotEmpty() && sha.none { it.isWhitespace() } }
    }

    /**
     * Reads a file back and proves that the branch carries what it should.
     */
    private suspend fun verifyFile(
        reference: RepositoryRef,
        branch: String,
        path: String,
        content: String,
    ) {
        val stored = gitHub.downloadFile(reference, branch, path)
        if (stored.toString(Charsets.UTF_8) != content) {
            throw IllegalStateException("The file " + path + " does not carry what was written.")
        }
    }

    /**
     * The commit the branch is cut from.
     *
     * The contract names the base commit when the operator checked the connection. When
     * it does not, the head of the default branch is read from the provider.
     */
    private suspend fun resolveBase(contract: BuildTaskContract, reference: RepositoryRef): String {
        val recorded = contract.repository.baseRevision
        if (recorded.isNotBlank()) {
            return recorded
        }
        return gitHub.readRepository(reference).headSha
    }

    /**
     * The repository of the contract, in the owner/name form.
     */
    private fun repositoryRef(contract: BuildTaskContract): RepositoryRef {
        val parts = contract.repository.repository.split("/")
        require(parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
            "The contract does not name a repository in the owner/name form."
        }
        return RepositoryRef(parts[0], parts[1])
    }

    /**
     * The identity of an external step of the provisioning.
     */
    private fun operationId(taskId: String, kind: String, path: String? = null): String =
        "provision-" + taskId + "-" + kind + (path?.let { "-" + it.replace("/", "_") } ?: "")

    companion object {
        const val WRITE_COMMIT_PREFIX: String = "the file was written at commit "
        private const val WRITE_DETAIL_FALLBACK: String = "the file was written"
        private const val MAX_COMMIT_WALK_DEPTH: Int = 100
        private const val FILE_MODE: String = "100644"
    }
}

/**
 * Why updating an already-provisioned task must be refused and offered as a copy instead.
 */
enum class TaskUpdateRefusalReason(val code: String) {
    DELIVERY_COMMITTED("UPDATE_REFUSED_DELIVERY_COMMITTED"),
    UNFINISHED_OPERATION("UPDATE_REFUSED_UNFINISHED_OPERATION"),
    BRANCH_HEAD_MISMATCH("UPDATE_REFUSED_BRANCH_HEAD_MISMATCH"),
    BRANCH_MISSING("UPDATE_REFUSED_BRANCH_MISSING"),
    PROVIDER_UNREACHABLE("UPDATE_REFUSED_PROVIDER_UNREACHABLE"),
    TASK_NOT_FOUND("UPDATE_REFUSED_TASK_NOT_FOUND"),
}

data class TaskUpdateRefusal(
    val reason: TaskUpdateRefusalReason,
    val message: String,
)

class TaskUpdateRefusedException(
    val refusal: TaskUpdateRefusal,
) : IllegalStateException(refusal.message)

/**
 * Shared guard evaluating whether a provisioned task may be updated in place (workflow merge Stage 4).
 */
object TaskUpdatePreconditions {

    suspend fun evaluate(
        record: ProvisionedTaskRecord,
        gitHub: BBranchGitHubPort,
        journal: OperationJournal? = null,
    ): TaskUpdateRefusal? {
        evaluateLocal(record, journal)?.let { return it }

        val parts = record.provisioned.repository.split("/")
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return TaskUpdateRefusal(
                reason = TaskUpdateRefusalReason.BRANCH_HEAD_MISMATCH,
                message = "The repository '${record.provisioned.repository}' is malformed; copy as a new task instead.",
            )
        }
        val repoRef = RepositoryRef(parts[0], parts[1])
        val liveHead = try {
            gitHub.readBranchHead(repoRef, record.provisioned.branch)
        } catch (t: Throwable) {
            return TaskUpdateRefusal(
                reason = TaskUpdateRefusalReason.PROVIDER_UNREACHABLE,
                message = "Could not verify the remote branch head: ${t.message ?: "provider unavailable"}. Copy as a new task instead.",
            )
        }
        if (liveHead == null) {
            return TaskUpdateRefusal(
                reason = TaskUpdateRefusalReason.BRANCH_MISSING,
                message = "The task branch ${record.provisioned.branch} no longer exists on ${repoRef.fullName}. Copy as a new task instead.",
            )
        }
        val recordedHead = record.provisioned.branchHeadSha
        if (recordedHead.isBlank() || liveHead != recordedHead) {
            return TaskUpdateRefusal(
                reason = TaskUpdateRefusalReason.BRANCH_HEAD_MISMATCH,
                message = "The remote branch head ($liveHead) does not match the recorded head ($recordedHead). Copy as a new task instead.",
            )
        }
        return null
    }

    suspend fun evaluateLocal(
        record: ProvisionedTaskRecord,
        journal: OperationJournal? = null,
    ): TaskUpdateRefusal? {
        if (record.commitSha.isNotBlank() ||
            record.taskState.delivery == DeliveryState.DELIVERED ||
            record.taskState.patchStatus == PatchDeliveryStatus.PATCH_COMMITTED ||
            record.taskState.patchStatus == PatchDeliveryStatus.ARTIFACTS_VERIFIED ||
            record.phase == PilotTaskPhase.COMPLETE ||
            record.phase == PilotTaskPhase.ABORTED ||
            record.taskState.repository == RepositoryState.BRANCH_DELETED
        ) {
            return TaskUpdateRefusal(
                reason = TaskUpdateRefusalReason.DELIVERY_COMMITTED,
                message = "This task already has a committed delivery or reached a terminal state and cannot be edited in place. Copy as a new task instead.",
            )
        }
        val hasPendingIntent = journal?.pendingIntents()?.any { it.taskId == record.taskId } == true
        val hasUnresolvedJournalRecord = journal?.recordsForTask(record.taskId)?.any {
            it.state == OperationOutcomeState.STARTED || it.state == OperationOutcomeState.OUTCOME_UNKNOWN
        } == true
        val hasInFlightState = record.provisioned.state == ProvisioningState.PROVISIONING ||
            record.taskState.patchStatus in setOf(
                PatchDeliveryStatus.PATCH_ADMISSION,
                PatchDeliveryStatus.PATCH_APPLYING,
            ) ||
            record.taskState.execution == ExecutionState.VALIDATING
        if (hasPendingIntent || hasUnresolvedJournalRecord || hasInFlightState) {
            return TaskUpdateRefusal(
                reason = TaskUpdateRefusalReason.UNFINISHED_OPERATION,
                message = "An external operation for this task is still unfinished or has an unknown outcome. Copy as a new task instead.",
            )
        }
        return null
    }
}
