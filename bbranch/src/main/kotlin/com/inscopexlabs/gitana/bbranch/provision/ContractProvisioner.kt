package com.inscopexlabs.gitana.bbranch.provision

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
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
        contract.inputs.forEach { input ->
            val content = inputs[input.path] ?: return@forEach
            files[taskDirectory + "/inputs/" + input.path] = content
        }

        createBranch(reference, branch, base, contract.task.taskId)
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
     * Creates the branch of the task.
     *
     * A branch that already exists is kept: the provisioning never creates a second
     * branch for the same task.
     */
    private suspend fun createBranch(
        reference: RepositoryRef,
        branch: String,
        base: String,
        taskId: String,
    ) {
        val operation = operationId(taskId, "branch")
        if (journal.isDone(operation)) {
            return
        }
        if (gitHub.branchExists(reference, branch)) {
            journal.record(operation, "the branch existed already")
            return
        }
        journal.recordIntent(
            OperationIntent(
                operationId = operation,
                taskId = taskId,
                operationType = OperationType.CREATE_BRANCH,
                repository = reference.fullName,
                branch = branch,
                baseSha = base,
                recordedAtMillis = System.currentTimeMillis(),
            ),
        )
        gitHub.createBranch(reference, branch, base)
        journal.record(operation, "the branch was created from " + base)
    }

    /**
     * Writes one file onto the branch.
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
        gitHub.writeFile(reference, branch, path, content)
        journal.record(operation, "the file was written")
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
}
