package com.inscopexlabs.gitana.bbranch.workflow

import com.inscopexlabs.gitana.bbranch.application.InMemoryTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleSnapshot
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubFileEntry
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.model.BuildBranchErrorCode
import com.inscopexlabs.gitana.bbranch.model.BuildBranchFailure
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.DiscoveredOutput
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.model.RejectedOutput
import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import com.inscopexlabs.gitana.bbranch.storage.ArtifactStore
import com.inscopexlabs.gitana.bbranch.storage.InMemoryTaskRecordStore
import com.inscopexlabs.gitana.bbranch.storage.TaskRecordStore
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.bbranch.task.TaskIdentityGenerator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * A failure of a Build Branch operation, carried inside a failed [Result].
 *
 * The exception is the transport of the typed failure; it never carries a credential and it
 * never carries the body of a provider answer.
 */
class BuildBranchException(val failure: BuildBranchFailure) : Exception(failure.message)

/**
 * The result of a discovery of the task output directory.
 *
 * @property task the task with the lifecycle position that the discovery produced.
 * @property accepted the files that may be collected.
 * @property rejected the files that were found but must not be collected.
 */
data class OutputDiscovery(
    val task: BuildBranchTask,
    val accepted: List<DiscoveredOutput>,
    val rejected: List<RejectedOutput>,
)

/**
 * The result of a collection of one output file.
 *
 * @property task the task with the lifecycle position that the collection produced.
 * @property artifact the stored artifact.
 */
data class CollectedOutput(
    val task: BuildBranchTask,
    val artifact: StoredArtifact,
)

/**
 * The application workflow of the Build Branch POC.
 *
 * The coordinator owns the sequence of the POC plan: provision the workspace, hand the task
 * to an agent, discover the output, collect and verify it, and finally delete the disposable
 * branch. It is the only place that decides whether a step succeeded.
 *
 * Every operation reports failure instead of throwing, so that the operator interface can
 * show the reason and offer a retry (coding standards, Standard 1, Stage 3).
 *
 * Standard 2, Stage 4: the workflow runs on the injected [dispatcher], never on the thread
 * of the caller.
 * Standard 2, Stage 5: every dependency is a constructor parameter, so the workflow can be
 * driven by fakes without a network.
 */
class BuildBranchCoordinator(
    private val gitHub: BBranchGitHubPort,
    private val artifacts: ArtifactStore,
    private val identity: TaskIdentityGenerator,
    private val promptBuilder: AgentPromptBuilder,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val records: TaskRecordStore = InMemoryTaskRecordStore(),
    private val recovery: BuildBranchRecovery = BuildBranchRecovery(gitHub, dispatcher),
    private val journal: OperationJournal = InMemoryOperationJournal(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val newCorrelationId: () -> String = { UUID.randomUUID().toString().take(8) },
    private val transitionBoundary: TaskTransitionBoundary = InMemoryTaskTransitionBoundary(clock = clock),
) {

    private val lifecycle = OriginalFlowTransitionAdapter(boundary = transitionBoundary)

    /**
     * Provisions the task branch and writes the task files, then reads them back.
     *
     * The branch is cut from the head commit of the default branch of the repository, and
     * the three task files are written into the task directory of the task.
     *
     * @return the created task.
     */
    suspend fun createTask(
        repositoryOwner: String,
        repositoryName: String,
        title: String,
        objective: String,
        outputFileName: String,
    ): Result<BuildBranchTask> {
        val operation = "createTask"
        val correlationId = newCorrelationId()
        val repository = RepositoryRef(repositoryOwner.trim(), repositoryName.trim())
        validate(repository, title, objective, outputFileName, operation, correlationId)?.let { failure ->
            return Result.failure(BuildBranchException(failure))
        }
        return runCatchingCancellable {
            withContext(dispatcher) {
                val repositoryInfo = gitHub.readRepository(repository)
                val taskId = identity.newTaskId()
                val branch = identity.branchName(taskId)
                val operationId = "create-task-$taskId"
                journal.recordIntent(
                    OperationIntent(
                        operationId = operationId,
                        taskId = taskId,
                        operationType = OperationType.CREATE_BRANCH,
                        repository = repository.fullName,
                        branch = branch,
                        baseSha = repositoryInfo.headSha,
                        recordedAtMillis = clock(),
                    ),
                )
                lifecycle.beginCreateTask(
                    taskId = taskId,
                    repository = repository,
                    title = title.trim(),
                    baseSha = repositoryInfo.headSha,
                    operationId = operationId,
                    correlationId = correlationId,
                )
                val task = try {
                    gitHub.createBranch(repository, branch, repositoryInfo.headSha)

                    val draftTask = BuildBranchTask(
                        taskId = taskId,
                        executionId = identity.newExecutionId(taskId),
                        repository = repository,
                        branch = branch,
                        title = title.trim(),
                        objective = objective.trim(),
                        outputFileName = outputFileName.trim(),
                        baseCommitSha = repositoryInfo.headSha,
                        lifecycle = BuildBranchLifecycle.CREATING,
                        repositoryState = RepositoryState.BRANCH_CREATED,
                        deliveryState = DeliveryState.PENDING,
                        contractDigest = "",
                        createdAtMillis = clock(),
                    )

                    val contract = promptBuilder.buildTaskContract(draftTask)
                    gitHub.writeFile(repository, branch, draftTask.contractPath, contract)
                    gitHub.writeFile(repository, branch, draftTask.instructionPath, promptBuilder.buildTaskInstructions(draftTask))
                    gitHub.writeFile(repository, branch, placeholderPath(draftTask), "")

                    val branchExists = gitHub.branchExists(repository, branch)
                    val written = gitHub.listFiles(repository, branch, draftTask.taskDirectory).map { it.path }.toSet()
                    val contractWritten = written.contains(draftTask.contractPath)
                    val instructionsWritten = written.contains(draftTask.instructionPath)
                    if (!branchExists || !contractWritten || !instructionsWritten) {
                        throw BuildBranchException(
                            BuildBranchFailure.providerError(
                                operation,
                                "The task branch was created but the task files could not be read back.",
                                correlationId,
                                retryable = false,
                            ),
                        )
                    }

                    val digest = promptBuilder.digestOf(contract)
                    lifecycle.completeCreateTask(
                        taskId = taskId,
                        repository = repository,
                        branch = branch,
                        baseSha = repositoryInfo.headSha,
                        contractDigest = digest,
                        operationId = operationId,
                        correlationId = correlationId,
                    )
                    draftTask.copy(
                        lifecycle = BuildBranchLifecycle.READY_FOR_AGENT,
                        contractDigest = digest,
                    )
                } catch (cancellation: kotlinx.coroutines.CancellationException) {
                    throw cancellation
                } catch (failure: Throwable) {
                    lifecycle.recordCreateTaskFailure(
                        taskId = taskId,
                        operationId = operationId,
                        reason = failure.message ?: "Provisioning did not complete.",
                    )
                    throw failure
                }

                records.saveTask(task)
                journal.record(
                    operationId,
                    "COMMITTED: created branch $branch from ${repositoryInfo.headSha} for $taskId",
                )
                task
            }
        }.recoverCatching { throwable -> throw toFailure(throwable, operation, correlationId) }
    }

    /** Returns the handoff prompt of [task]. */
    fun handoffPrompt(task: BuildBranchTask): String = promptBuilder.build(task)

    /**
     * Lists the files the agent left under the output directory of [task].
     *
     * Only regular files that are directly inside the output directory and that stay under
     * the size limit are accepted. Everything else is reported as rejected, so that the
     * operator sees that the app refused it (POC plan, section 9, rules 7 and 8).
     */
    suspend fun discoverOutputs(task: BuildBranchTask): Result<OutputDiscovery> {
        val operation = "discoverOutputs"
        val correlationId = newCorrelationId()
        return runCatchingCancellable {
            withContext(dispatcher) {
                val entries = listOutputDirectory(task, operation, correlationId)
                    // The placeholder the app wrote to create the directory is not an output.
                    .filterNot { it.path == placeholderPath(task) }
                val accepted = mutableListOf<DiscoveredOutput>()
                val rejected = mutableListOf<RejectedOutput>()
                for (entry in entries) {
                    // The provider answers with the full repository path of the file.
                    val path = entry.path
                    val reason = identity.rejectionReason(task.taskId, path)
                    when {
                        reason != null -> rejected += RejectedOutput(path, reason)
                        entry.isDirectory -> rejected += RejectedOutput(path, "The path is a directory.")
                        entry.sizeBytes > MAX_OUTPUT_BYTES ->
                            rejected += RejectedOutput(path, "The file is larger than the size limit.")
                        else -> accepted += DiscoveredOutput(path, entry.sizeBytes, entry.sha)
                    }
                }
                val updated = if (accepted.isEmpty()) {
                    task.copy(lifecycle = BuildBranchLifecycle.WAITING_FOR_AGENT)
                } else {
                    lifecycle.onOutputsDiscovered(task, accepted, correlationId)
                    task.copy(lifecycle = BuildBranchLifecycle.OUTPUT_AVAILABLE)
                }
                OutputDiscovery(updated, accepted, rejected)
            }
        }.recoverCatching { throwable -> throw toFailure(throwable, operation, correlationId) }
    }

    /**
     * Downloads, verifies and archives [output] for [task].
     *
     * The path is checked again before the download, the size limit is enforced and the
     * number of bytes is compared with the size that the provider reported.
     */
    suspend fun collectOutput(task: BuildBranchTask, output: DiscoveredOutput): Result<CollectedOutput> {
        val operation = "collectOutput"
        val correlationId = newCorrelationId()
        val rejection = identity.rejectionReason(task.taskId, output.path)
            ?: "The placeholder of the output directory is not an output.".takeIf { output.path == placeholderPath(task) }
        if (rejection != null) {
            return Result.failure(
                BuildBranchException(
                    BuildBranchFailure.pathNotPermitted(operation, rejection, correlationId),
                ),
            )
        }
        if (output.sizeBytes > MAX_OUTPUT_BYTES) {
            return Result.failure(
                BuildBranchException(
                    BuildBranchFailure.fileTooLarge(
                        operation,
                        "The file is larger than the size limit of the POC.",
                        correlationId,
                    ),
                ),
            )
        }
        return runCatchingCancellable {
            withContext(dispatcher) {
                val bytes = gitHub.downloadFile(task.repository, task.branch, output.path)
                if (bytes.size.toLong() != output.sizeBytes) {
                    throw BuildBranchException(
                        BuildBranchFailure.integrityMismatch(
                            operation,
                            "The downloaded file does not have the size that the provider reported.",
                            correlationId,
                        ),
                    )
                }
                val fileName = output.path.substring(output.path.lastIndexOf('/') + 1)
                val artifact = artifacts.save(task.taskId, task.executionId, fileName, bytes)
                lifecycle.onOutputCollected(task, artifact, correlationId)
                val updated = task.copy(
                    lifecycle = BuildBranchLifecycle.COLLECTED,
                    deliveryState = DeliveryState.DELIVERED,
                )
                records.saveArtifact(artifact)
                records.saveTask(updated)
                CollectedOutput(updated, artifact)
            }
        }.recoverCatching { throwable -> throw toFailure(throwable, operation, correlationId) }
    }

    /**
     * Deletes the task branch of [task] and verifies that it is gone.
     *
     * The deletion is refused while the delivery is not complete, so that a failed
     * collection can never destroy the work of the agent (POC plan, section 9, rule 6).
     */
    suspend fun deleteTaskBranch(task: BuildBranchTask): Result<BuildBranchTask> {
        val operation = "deleteTaskBranch"
        val correlationId = newCorrelationId()
        if (task.deliveryState != DeliveryState.DELIVERED) {
            return Result.failure(
                BuildBranchException(
                    BuildBranchFailure.invalidState(
                        operation,
                        "The output was not collected, so the branch is not deleted.",
                        correlationId,
                    ),
                ),
            )
        }
        return runCatchingCancellable {
            withContext(dispatcher) {
                try {
                    gitHub.deleteBranch(task.repository, task.branch)
                    val stillExists = gitHub.branchExists(task.repository, task.branch)
                    if (stillExists) {
                        throw BuildBranchException(
                            BuildBranchFailure.providerError(
                                operation,
                                "The branch was not deleted and still exists on the provider.",
                                correlationId,
                            ),
                        )
                    }
                } catch (cancellation: kotlinx.coroutines.CancellationException) {
                    throw cancellation
                } catch (failure: Throwable) {
                    lifecycle.onBranchDeleteFailed(
                        task,
                        failure.message ?: "The branch could not be deleted.",
                    )
                    throw failure
                }
                lifecycle.onBranchDeleted(task, correlationId)
                val completed = task.copy(
                    lifecycle = BuildBranchLifecycle.COMPLETE,
                    repositoryState = RepositoryState.BRANCH_DELETED,
                )
                records.saveTask(completed)
                completed
            }
        }.recoverCatching { throwable -> throw toFailure(throwable, operation, correlationId) }
    }

    /**
     * Reads the stored task and reconciles it with the provider.
     *
     * The app calls this when the screen opens, so that a task that survived the process
     * death of the app is found again (spec v3, section 12.3). When the provider cannot be
     * asked, which is always the case before the operator has entered the token again, the
     * stored task is returned as it was recorded. Only a lost branch is a failure.
     *
     * @return the stored task, or null when no task was stored.
     */
    suspend fun resumeTask(): Result<BuildBranchTask?> {
        val operation = "resumeTask"
        val correlationId = newCorrelationId()
        return runCatchingCancellable {
            withContext(dispatcher) {
                val stored = records.loadTask() ?: return@withContext null
                val reconciled = recovery.reconcile(stored).getOrElse { failure ->
                    val code = (failure as? BuildBranchException)?.failure?.code
                    if (code == BuildBranchErrorCode.BRANCH_MISSING) {
                        lifecycle.onReconcileMissingBranch(stored, delivered = false, correlationId = correlationId)
                        throw failure
                    }
                    stored
                }
                if (reconciled.repositoryState == RepositoryState.BRANCH_DELETED &&
                    stored.repositoryState != RepositoryState.BRANCH_DELETED
                ) {
                    lifecycle.onReconcileMissingBranch(stored, delivered = true, correlationId = correlationId)
                }
                reconciled
            }
        }.recoverCatching { throwable -> throw toFailure(throwable, operation, correlationId) }
    }

    /**
     * Lists all active tasks persisted through the transition boundary (P3.2 / PIR-001).
     */
    suspend fun trackedTasks(): List<TaskLifecycleSnapshot> =
        runCatchingCancellable { transitionBoundary.listActiveTasks() }.getOrDefault(emptyList())

    /**
     * Lists the artifacts that were collected for [taskId].
     */
    suspend fun collectedArtifacts(taskId: String): List<StoredArtifact> =
        runCatchingCancellable { records.listArtifacts(taskId) }.getOrDefault(emptyList())

    /**
     * Reads back an artifact that the attempt [attemptId] collected for [taskId].
     *
     * @return the bytes of the artifact, or null when it is not stored.
     */
    suspend fun readCollected(taskId: String, attemptId: String, fileName: String): ByteArray? =
        runCatchingCancellable { artifacts.read(taskId, attemptId, fileName) }.getOrNull()

    private fun placeholderPath(task: BuildBranchTask): String = task.outputDirectory + "/.gitkeep"

    /** Lists the output directory, and says so when the reason it is gone is a lost branch. */
    private suspend fun listOutputDirectory(
        task: BuildBranchTask,
        operation: String,
        correlationId: String,
    ): List<GitHubFileEntry> =
        try {
            gitHub.listFiles(task.repository, task.branch, task.outputDirectory)
        } catch (failure: GitHubProviderException) {
            if (failure.statusCode != 404 || gitHub.branchExists(task.repository, task.branch)) throw failure
            throw BuildBranchException(
                BuildBranchFailure.branchMissing(operation, "The task branch does not exist any more.", correlationId),
            )
        }

    private fun validate(
        repository: RepositoryRef,
        title: String,
        objective: String,
        outputFileName: String,
        operation: String,
        correlationId: String,
    ): BuildBranchFailure? {
        if (!NAME_PATTERN.matches(repository.owner) || !NAME_PATTERN.matches(repository.name)) {
            return BuildBranchFailure.invalidInput(
                operation,
                "The repository must be written as owner/name.",
                correlationId,
            )
        }
        if (title.isBlank()) {
            return BuildBranchFailure.invalidInput(operation, "The task title is empty.", correlationId)
        }
        if (objective.isBlank()) {
            return BuildBranchFailure.invalidInput(operation, "The objective is empty.", correlationId)
        }
        val fileNameReason = identity.rejectionReasonForFileName(outputFileName.trim())
        if (fileNameReason != null) {
            return BuildBranchFailure.invalidInput(operation, fileNameReason, correlationId)
        }
        return null
    }

    private fun toFailure(
        throwable: Throwable,
        operation: String,
        correlationId: String,
    ): BuildBranchException = when (throwable) {
        is BuildBranchException -> throwable
        is GitHubProviderException -> BuildBranchException(
            if (throwable.isAuthenticationFailure) {
                BuildBranchFailure.authenticationError(
                    operation,
                    throwable.message,
                    correlationId,
                )
            } else {
                BuildBranchFailure.providerError(
                    operation,
                    throwable.message,
                    correlationId,
                    retryable = throwable.statusCode >= 500 || throwable.statusCode == 429,
                )
            },
        )
        is java.io.IOException -> BuildBranchException(
            BuildBranchFailure.networkError(operation, "The provider could not be reached.", correlationId),
        )
        is IllegalStateException -> BuildBranchException(
            BuildBranchFailure.providerError(
                operation,
                throwable.message ?: "The provider refused the request.",
                correlationId,
                retryable = false,
            ),
        )
        is NoSuchElementException -> BuildBranchException(
            BuildBranchFailure.branchMissing(
                operation,
                throwable.message ?: "The task branch does not exist.",
                correlationId,
            ),
        )
        else -> BuildBranchException(
            BuildBranchFailure.unexpectedResponse(operation, "The operation did not complete.", correlationId),
        )
    }

    companion object {

        /** The size limit of a single collected file, as the POC plan defines it. */
        const val MAX_OUTPUT_BYTES: Long = 1024L * 1024L

        /** The characters that an owner or a repository name may consist of. */
        private val NAME_PATTERN = Regex("[A-Za-z0-9._-]{1,100}")
    }
}

/**
 * Runs [block] and captures its failure, but lets a cancellation through.
 *
 * The standard [runCatching] would swallow the cancellation of the coroutine and turn it
 * into an ordinary failure, which would hide the cancellation from the caller
 * (coding standards, Standard 2, Stage 4: cancellation must stay observable).
 */
internal inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancellation: kotlinx.coroutines.CancellationException) {
        throw cancellation
    } catch (throwable: Throwable) {
        Result.failure(throwable)
    }
