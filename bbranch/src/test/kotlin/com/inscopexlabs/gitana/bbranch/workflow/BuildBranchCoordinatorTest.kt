package com.inscopexlabs.gitana.bbranch.workflow

import com.inscopexlabs.gitana.bbranch.application.InMemoryTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubBranch
import com.inscopexlabs.gitana.bbranch.github.GitHubFileEntry
import com.inscopexlabs.gitana.bbranch.model.BuildBranchErrorCode
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.DiscoveredOutput
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.provision.FileOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import com.inscopexlabs.gitana.bbranch.storage.FileTaskRecordStore
import com.inscopexlabs.gitana.bbranch.storage.InMemoryArtifactStore
import com.inscopexlabs.gitana.bbranch.storage.InMemoryTaskRecordStore
import com.inscopexlabs.gitana.bbranch.storage.TaskRecordStore
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/**
 * Standard 2, Stage 5: the workflow is covered with a fake provider, so that the whole
 * lifecycle of the POC is proven without a network and without a device.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BuildBranchCoordinatorTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val provider = FakeGitHubPort()
    private val artifacts = InMemoryArtifactStore()
    private val transitionBoundary = InMemoryTaskTransitionBoundary(clock = { 1_000L })

    private fun coordinator(
        gitHub: BBranchGitHubPort = provider,
        records: TaskRecordStore = InMemoryTaskRecordStore(),
        journal: OperationJournal = FileOperationJournal(temporaryFolder.root, UnconfinedTestDispatcher()),
        boundary: TaskTransitionBoundary = transitionBoundary,
    ) = BuildBranchCoordinator(
        gitHub = gitHub,
        artifacts = artifacts,
        identity = DefaultTaskIdentityGenerator(),
        promptBuilder = AgentPromptBuilder(),
        dispatcher = UnconfinedTestDispatcher(),
        records = records,
        journal = journal,
        clock = { 1_000L },
        newCorrelationId = { "cid" },
        transitionBoundary = boundary,
    )

    private suspend fun createTask(): BuildBranchTask {
        val result = coordinator().createTask(
            repositoryOwner = "acme",
            repositoryName = "widgets",
            title = "Describe the project",
            objective = "Write result.md.",
            outputFileName = "result.md",
        )
        return result.getOrThrow()
    }

    @Test
    fun `a created task has a branch, the task files and a digest`() = runTest {
        val task = createTask()

        assertTrue(task.branch.startsWith("bbranch/"))
        assertTrue(provider.branches.containsKey(task.branch))
        assertTrue(provider.writtenFiles.contains(task.contractPath))
        assertTrue(provider.writtenFiles.contains(task.instructionPath))
        assertTrue(provider.writtenFiles.contains(task.outputDirectory + "/.gitkeep"))
        assertEquals(64, task.contractDigest.length)
        assertEquals(BuildBranchLifecycle.READY_FOR_AGENT, task.lifecycle)
        assertEquals(DeliveryState.PENDING, task.deliveryState)
    }

    @Test
    fun `the directory placeholder is neither listed as an output nor collectable`() = runTest {
        val task = createTask()

        val discovery = coordinator().discoverOutputs(task).getOrThrow()

        assertTrue(discovery.accepted.isEmpty())
        assertTrue(discovery.rejected.isEmpty())
        assertEquals(BuildBranchLifecycle.WAITING_FOR_AGENT, discovery.task.lifecycle)
        val collected = coordinator().collectOutput(task, DiscoveredOutput(task.outputDirectory + "/.gitkeep", 0L, "sha"))
        assertTrue(collected.isFailure)
    }

    @Test
    fun `a failed provisioning leaves no branch behind`() = runTest {
        provider.failure = IOException("the network is down")

        val result = coordinator().createTask("acme", "widgets", "Describe the project", "Write result.md.", "result.md")

        assertTrue(result.isFailure)
        assertTrue(provider.branches.isEmpty())
    }

    @Test
    fun `an empty repository is rejected before anything is sent to the provider`() = runTest {
        val result = coordinator().createTask("", "widgets", "Title", "Objective", "result.md")

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.INVALID_INPUT, failure.code)
        assertTrue(provider.calls.isEmpty())
    }

    @Test
    fun `an empty objective is rejected`() = runTest {
        val result = coordinator().createTask("acme", "widgets", "Title", "  ", "result.md")

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.INVALID_INPUT, failure.code)
    }

    @Test
    fun `a file name with a path separator is rejected`() = runTest {
        val result = coordinator().createTask("acme", "widgets", "Title", "Objective", "sub/result.md")

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.INVALID_INPUT, failure.code)
    }

    @Test
    fun `a provider failure is reported as a retryable failure`() = runTest {
        provider.failure = IOException("the network is down")

        val result = coordinator().createTask("acme", "widgets", "Title", "Objective", "result.md")

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.NETWORK_ERROR, failure.code)
        assertTrue(failure.retryable)
    }

    @Test
    fun `a file outside the output directory is rejected and reported`() = runTest {
        val task = createTask()
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
            GitHubFileEntry(path = "../escaped.md", sizeBytes = 5L, sha = "sha"),
        )

        val discovery = coordinator().discoverOutputs(task).getOrThrow()

        assertEquals(1, discovery.accepted.size)
        assertEquals(1, discovery.rejected.size)
        assertTrue(discovery.rejected.first().path.endsWith("escaped.md"))
    }

    @Test
    fun `an oversized file is rejected`() = runTest {
        val task = createTask()
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/big.bin", sizeBytes = BuildBranchCoordinator.MAX_OUTPUT_BYTES + 1, sha = "sha"),
        )

        val discovery = coordinator().discoverOutputs(task).getOrThrow()

        assertTrue(discovery.accepted.isEmpty())
        assertEquals(1, discovery.rejected.size)
        assertTrue(discovery.rejected.first().reason.contains("size limit"))
    }

    @Test
    fun `an output outside the permitted directory is refused`() = runTest {
        val task = createTask()
        val output = DiscoveredOutput(path = ".bbranch/tasks/" + task.taskId + "/task.json", sizeBytes = 5L, sha = "sha")

        val result = coordinator().collectOutput(task, output)

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.PATH_NOT_PERMITTED, failure.code)
    }

    @Test
    fun `an oversized output is refused`() = runTest {
        val task = createTask()
        val output = DiscoveredOutput(
            path = task.outputPath,
            sizeBytes = BuildBranchCoordinator.MAX_OUTPUT_BYTES + 1,
            sha = "sha",
        )

        val result = coordinator().collectOutput(task, output)

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.FILE_TOO_LARGE, failure.code)
    }

    @Test
    fun `a download that does not match the reported size does not collect the output`() = runTest {
        val task = createTask()
        provider.downloadAnswer = "too short".toByteArray()
        val output = DiscoveredOutput(path = task.outputPath, sizeBytes = 100L, sha = "sha")

        val result = coordinator().collectOutput(task, output)

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.INTEGRITY_MISMATCH, failure.code)
        assertTrue(artifacts.listAllAttempts(task.taskId).isEmpty())
    }

    @Test
    fun `a collected output is stored with its digest`() = runTest {
        val task = createTask()
        provider.downloadAnswer = "hello".toByteArray()
        val output = DiscoveredOutput(path = task.outputPath, sizeBytes = 5L, sha = "sha")

        val collected = coordinator().collectOutput(task, output).getOrThrow()

        assertEquals("result.md", collected.artifact.fileName)
        assertEquals(5L, collected.artifact.sizeBytes)
        assertEquals(64, collected.artifact.sha256.length)
        assertEquals(DeliveryState.DELIVERED, collected.task.deliveryState)
    }

    @Test
    fun `the branch is not deleted while the output was not collected`() = runTest {
        val task = createTask()

        val result = coordinator().deleteTaskBranch(task)

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.INVALID_STATE, failure.code)
        assertTrue(provider.branches.containsKey(task.branch))
    }

    @Test
    fun `the branch is deleted after a successful collection`() = runTest {
        val task = createTask()
        provider.downloadAnswer = "hello".toByteArray()
        val collected = coordinator()
            .collectOutput(task, DiscoveredOutput(task.outputPath, 5L, "sha"))
            .getOrThrow()

        val completed = coordinator().deleteTaskBranch(collected.task).getOrThrow()

        assertEquals(BuildBranchLifecycle.COMPLETE, completed.lifecycle)
        assertTrue(provider.branches.isEmpty())
    }

    @Test
    fun `a failed deletion is reported and the task stays incomplete`() = runTest {
        val task = createTask()
        provider.downloadAnswer = "hello".toByteArray()
        val collected = coordinator()
            .collectOutput(task, DiscoveredOutput(task.outputPath, 5L, "sha"))
            .getOrThrow()
        provider.deleteFails = true

        val result = coordinator().deleteTaskBranch(collected.task)

        val failure = (result.exceptionOrNull() as BuildBranchException).failure
        assertEquals(BuildBranchErrorCode.PROVIDER_ERROR, failure.code)
        assertTrue(provider.branches.containsKey(task.branch))
    }

    @Test
    fun `the collected output stays available after the branch was deleted`() = runTest {
        val task = createTask()
        provider.downloadAnswer = "hello".toByteArray()
        val collected = coordinator()
            .collectOutput(task, DiscoveredOutput(task.outputPath, 5L, "sha"))
            .getOrThrow()

        coordinator().deleteTaskBranch(collected.task).getOrThrow()

        assertTrue(provider.branches.isEmpty())
        assertEquals(1, artifacts.listAllAttempts(task.taskId).size)
        assertEquals("hello", String(coordinator().readCollected(task.taskId, task.executionId, "result.md")!!))
    }

    @Test
    fun `the handoff prompt names the branch of the task`() = runTest {
        val task = createTask()

        val prompt = coordinator().handoffPrompt(task)

        assertTrue(prompt.contains(task.branch))
        assertTrue(prompt.contains(task.outputPath))
    }

    @Test
    fun `a collected artifact can be read back`() = runTest {
        val task = createTask()
        provider.downloadAnswer = "hello".toByteArray()
        coordinator().collectOutput(task, DiscoveredOutput(task.outputPath, 5L, "sha")).getOrThrow()

        val bytes = coordinator().readCollected(task.taskId, task.executionId, "result.md")

        assertNotNull(bytes)
        assertEquals("hello", String(bytes!!))
        assertNull(coordinator().readCollected(task.taskId, task.executionId, "other.md"))
    }

    @Test
    fun `failure on createBranch leaves a durable intent and preserves previous task record`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val records = FileTaskRecordStore(temporaryFolder.root, dispatcher)
        val previous = existingTask()
        records.saveTask(previous)
        val journal = FileOperationJournal(temporaryFolder.root, dispatcher)
        var intentSeenBeforeCreateBranch: OperationIntent? = null
        val port = DelegatingGitHubPort(
            delegate = provider,
            onCreateBranch = { _, _, _ ->
                intentSeenBeforeCreateBranch = journal.pendingIntents().singleOrNull()
                throw IOException("branch creation failed")
            },
        )

        val result = coordinator(gitHub = port, records = records, journal = journal)
            .createTask("acme", "widgets", "New task", "Write output", "result.md")

        assertTrue(result.isFailure)
        assertTrue(provider.branches.isEmpty())
        assertNotNull(intentSeenBeforeCreateBranch)
        assertEquals(OperationType.CREATE_BRANCH, intentSeenBeforeCreateBranch!!.operationType)
        assertEquals("acme/widgets", intentSeenBeforeCreateBranch!!.repository)

        val reopenedJournal = FileOperationJournal(temporaryFolder.root, dispatcher)
        val pending = reopenedJournal.pendingIntents()
        assertEquals(1, pending.size)
        assertFalse(reopenedJournal.isDone(pending.first().operationId))
        assertTrue(reopenedJournal.doneOperations().isEmpty())
        assertEquals(previous.taskId, FileTaskRecordStore(temporaryFolder.root, dispatcher).loadTask()?.taskId)
    }

    @Test
    fun `failure after createBranch leaves a discoverable intent without overwriting task record`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val records = FileTaskRecordStore(temporaryFolder.root, dispatcher)
        val previous = existingTask()
        records.saveTask(previous)
        val journal = FileOperationJournal(temporaryFolder.root, dispatcher)
        var intentSeenBeforeCreateBranch: OperationIntent? = null
        val port = DelegatingGitHubPort(
            delegate = provider,
            onCreateBranch = { _, _, _ ->
                intentSeenBeforeCreateBranch = journal.pendingIntents().singleOrNull()
            },
            onWriteFile = { _, _, _ ->
                throw IOException("write failed after branch creation")
            },
        )

        val result = coordinator(gitHub = port, records = records, journal = journal)
            .createTask("acme", "widgets", "New task", "Write output", "result.md")

        assertTrue(result.isFailure)
        assertEquals(1, provider.branches.size)
        assertNotNull(intentSeenBeforeCreateBranch)

        val reopenedJournal = FileOperationJournal(temporaryFolder.root, dispatcher)
        val pending = reopenedJournal.pendingIntents()
        assertEquals(1, pending.size)
        val intent = pending.first()
        assertEquals("acme/widgets", intent.repository)
        assertTrue(intent.branch.startsWith("bbranch/"))
        assertEquals(provider.repositoryInfo.headSha, intent.baseSha)
        assertFalse(reopenedJournal.isDone(intent.operationId))
        assertTrue(reopenedJournal.doneOperations().isEmpty())
        assertEquals(previous.taskId, FileTaskRecordStore(temporaryFolder.root, dispatcher).loadTask()?.taskId)
    }

    @Test
    fun `successful createTask records intent before branch creation and completes journal afterwards`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val records = FileTaskRecordStore(temporaryFolder.root, dispatcher)
        val journal = FileOperationJournal(temporaryFolder.root, dispatcher)
        var intentSeenBeforeCreateBranch: OperationIntent? = null
        val port = DelegatingGitHubPort(
            delegate = provider,
            onCreateBranch = { _, _, _ ->
                intentSeenBeforeCreateBranch = journal.pendingIntents().singleOrNull()
            },
        )

        val task = coordinator(gitHub = port, records = records, journal = journal)
            .createTask("acme", "widgets", "New task", "Write output", "result.md")
            .getOrThrow()

        assertNotNull(intentSeenBeforeCreateBranch)
        assertEquals(task.taskId, intentSeenBeforeCreateBranch!!.taskId)
        assertEquals(task.branch, intentSeenBeforeCreateBranch!!.branch)
        assertTrue(journal.pendingIntents().isEmpty())
        assertTrue(journal.isDone("create-task-${task.taskId}"))
        assertEquals(listOf("create-task-${task.taskId}.done"), journal.doneOperations())
        assertEquals(task.taskId, records.loadTask()?.taskId)
    }

    @Test
    fun `full original flow routes phase, branch, delivery, and operation transitions through boundary`() = runTest {
        val task = createTask()
        var snapshot = transitionBoundary.getSnapshot(task.taskId)!!
        assertEquals(TaskPhase.ACTIVE, snapshot.phase)
        assertEquals(BranchState.PRESENT, snapshot.branch?.state)
        assertEquals(OperationState.SUCCEEDED, snapshot.operations.single().state)

        // Empty discovery stays in ACTIVE (P0.2 §6.1).
        val emptyDiscovery = coordinator().discoverOutputs(task).getOrThrow()
        assertTrue(emptyDiscovery.accepted.isEmpty())
        assertEquals(TaskPhase.ACTIVE, transitionBoundary.getSnapshot(task.taskId)!!.phase)

        // Non-empty discovery transitions ACTIVE -> COLLECTING.
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "abc123"),
        )
        val discovery = coordinator().discoverOutputs(task).getOrThrow()
        assertEquals(1, discovery.accepted.size)
        assertEquals(TaskPhase.COLLECTING, transitionBoundary.getSnapshot(task.taskId)!!.phase)

        // Collection drives delivery to DELIVERED and phase COLLECTING -> DELIVERING -> COMPLETE.
        provider.downloadAnswer = "hello".toByteArray()
        val collected = coordinator().collectOutput(discovery.task, discovery.accepted.single()).getOrThrow()
        snapshot = transitionBoundary.getSnapshot(task.taskId)!!
        assertEquals(TaskPhase.COMPLETE, snapshot.phase)
        assertEquals(DeliveryLifecycleState.DELIVERED, snapshot.latestDelivery?.state)
        assertEquals(BranchState.PRESENT, snapshot.branch?.state)

        // Branch cleanup transitions PRESENT -> DELETED even after COMPLETE (LIF-3).
        coordinator().deleteTaskBranch(collected.task).getOrThrow()
        snapshot = transitionBoundary.getSnapshot(task.taskId)!!
        assertEquals(TaskPhase.COMPLETE, snapshot.phase)
        assertEquals(BranchState.DELETED, snapshot.branch?.state)

        val eventSummaries = transitionBoundary.eventsFor(task.taskId).map { it.summary }
        assertTrue(eventSummaries.contains("Task created in DRAFT"))
        assertTrue(eventSummaries.contains("Phase DRAFT -> FROZEN"))
        assertTrue(eventSummaries.contains("Phase FROZEN -> ACTIVE"))
        assertTrue(eventSummaries.contains("Phase ACTIVE -> COLLECTING"))
        assertTrue(eventSummaries.contains("Phase COLLECTING -> DELIVERING"))
        assertTrue(eventSummaries.contains("Phase DELIVERING -> COMPLETE"))
        assertTrue(eventSummaries.contains("Branch task PRESENT -> DELETED"))
    }

    @Test
    fun `createTask failure marks operation OUTCOME_UNKNOWN and records attention without advancing phase`() = runTest {
        val boundary = InMemoryTaskTransitionBoundary(clock = { 1_000L })
        val port = DelegatingGitHubPort(
            delegate = provider,
            onCreateBranch = { _, _, _ -> throw IOException("network drop") },
        )

        val result = coordinator(gitHub = port, boundary = boundary)
            .createTask("acme", "widgets", "New task", "Write output", "result.md")

        assertTrue(result.isFailure)
        val snapshot = boundary.listActiveTasks().single()
        assertEquals(TaskPhase.DRAFT, snapshot.phase)
        assertEquals(OperationState.OUTCOME_UNKNOWN, snapshot.operations.single().state)
        assertTrue(boundary.eventsFor(snapshot.taskId).any { it.summary == "Attention: CREATE_TASK_FAILED" })
    }

    @Test
    fun `failed branch deletion records attention and keeps branch PRESENT`() = runTest {
        val task = createTask()
        provider.downloadAnswer = "hello".toByteArray()
        val collected = coordinator()
            .collectOutput(task, DiscoveredOutput(task.outputPath, 5L, "sha"))
            .getOrThrow()
        provider.deleteFails = true

        val result = coordinator().deleteTaskBranch(collected.task)

        assertTrue(result.isFailure)
        val snapshot = transitionBoundary.getSnapshot(task.taskId)!!
        assertEquals(BranchState.PRESENT, snapshot.branch?.state)
        assertTrue(transitionBoundary.eventsFor(task.taskId).any { it.summary == "Attention: BRANCH_DELETE_FAILED" })
    }

    @Test
    fun `resumeTask records MISMATCH and attention when uncollected branch is missing`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val records = FileTaskRecordStore(temporaryFolder.root, dispatcher)
        val task = coordinator(records = records)
            .createTask("acme", "widgets", "Tracked task", "Write output", "result.md")
            .getOrThrow()
        provider.branches.clear()

        val resumed = coordinator(records = records).resumeTask()

        assertTrue(resumed.isFailure)
        assertEquals(BuildBranchErrorCode.BRANCH_MISSING, (resumed.exceptionOrNull() as BuildBranchException).failure.code)
        val snapshot = transitionBoundary.getSnapshot(task.taskId)!!
        assertEquals(BranchState.MISMATCH, snapshot.branch?.state)
        assertTrue(transitionBoundary.eventsFor(task.taskId).any { it.summary == "Attention: BRANCH_MISSING" })
    }

    private fun existingTask(): BuildBranchTask = BuildBranchTask(
        taskId = "task-previous",
        executionId = "exec-previous",
        repository = RepositoryRef("acme", "existing"),
        branch = "bbranch/task-previous",
        title = "Existing task",
        objective = "Keep me intact",
        outputFileName = "existing.md",
        baseCommitSha = "0000000000000000000000000000000000000000",
        lifecycle = BuildBranchLifecycle.READY_FOR_AGENT,
        repositoryState = RepositoryState.BRANCH_CREATED,
        deliveryState = DeliveryState.PENDING,
        contractDigest = "digest",
        createdAtMillis = 500L,
    )

    private class DelegatingGitHubPort(
        private val delegate: FakeGitHubPort,
        private val onCreateBranch: suspend (RepositoryRef, String, String) -> Unit = { _, _, _ -> },
        private val onWriteFile: suspend (RepositoryRef, String, String) -> Unit = { _, _, _ -> },
    ) : BBranchGitHubPort by delegate {

        override suspend fun createBranch(
            repository: RepositoryRef,
            branch: String,
            baseSha: String,
        ): GitHubBranch {
            onCreateBranch(repository, branch, baseSha)
            return delegate.createBranch(repository, branch, baseSha)
        }

        override suspend fun writeFile(
            repository: RepositoryRef,
            branch: String,
            path: String,
            content: String,
        ): GitHubFileEntry {
            onWriteFile(repository, branch, path)
            return delegate.writeFile(repository, branch, path, content)
        }
    }
}
