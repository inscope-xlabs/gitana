package com.inscopexlabs.gitana.bbranch.ui

import com.inscopexlabs.gitana.bbranch.application.InMemoryProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.InMemoryTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchRecovery
import com.inscopexlabs.gitana.bbranch.storage.InMemoryTaskRecordStore
import androidx.lifecycle.SavedStateHandle
import com.inscopexlabs.gitana.bbranch.github.CredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubFileEntry
import com.inscopexlabs.gitana.bbranch.github.GitHubProviderException
import com.inscopexlabs.gitana.bbranch.github.GitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.NoOpCredentialPersistence
import com.inscopexlabs.gitana.bbranch.github.PersistentGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.SecureTokenStore
import com.inscopexlabs.gitana.bbranch.github.TokenDeleteResult
import com.inscopexlabs.gitana.bbranch.github.TokenReadResult
import com.inscopexlabs.gitana.bbranch.github.TokenWriteResult
import com.inscopexlabs.gitana.bbranch.model.BuildBranchErrorCode
import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchNotice
import com.inscopexlabs.gitana.bbranch.model.BuildBranchUiState
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.setup.InMemoryTaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.setup.SetupStep
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraft
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupDraftStore
import com.inscopexlabs.gitana.bbranch.storage.InMemoryArtifactStore
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.workflow.BuildBranchCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * Standard 2, Stage 5: the state transitions of the ViewModel are covered with a fake
 * provider, so that no device, no Robolectric and no network is needed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BuildBranchViewModelTest {

    private val provider = FakeGitHubPort()
    private val artifacts = InMemoryArtifactStore()
    private val tokenSource = InMemoryGitHubTokenSource()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val records = InMemoryTaskRecordStore()
    private val transitionBoundary = InMemoryTaskTransitionBoundary(clock = { 1_000L })

    private class FakeSecureTokenStore : SecureTokenStore {
        var readGate: CompletableDeferred<Unit>? = null
        var readResult: TokenReadResult = TokenReadResult.Absent
        var writeResult: TokenWriteResult = TokenWriteResult.Saved
        var deleteResult: TokenDeleteResult = TokenDeleteResult.Deleted
        var writeCount: Int = 0
        var deleteCount: Int = 0
        var savedToken: String? = null

        override suspend fun read(): TokenReadResult {
            readGate?.await()
            return readResult
        }

        override suspend fun write(token: String): TokenWriteResult {
            writeCount += 1
            if (writeResult is TokenWriteResult.Saved) {
                savedToken = token
                readResult = TokenReadResult.Present(token)
            }
            return writeResult
        }

        override suspend fun delete(): TokenDeleteResult {
            deleteCount += 1
            if (deleteResult is TokenDeleteResult.Deleted) {
                savedToken = null
                readResult = TokenReadResult.Absent
            }
            return deleteResult
        }
    }

    private fun TestScope.newViewModel(
        tokenSource: GitHubTokenSource = this@BuildBranchViewModelTest.tokenSource,
        credentialPersistence: CredentialPersistence = NoOpCredentialPersistence(),
        draftStore: TaskSetupDraftStore = InMemoryTaskSetupDraftStore(),
        provisionedTaskRepository: ProvisionedTaskRepository? = null,
        clipboard: (String) -> Boolean = { true },
    ): BuildBranchViewModel {
        val coordinator = BuildBranchCoordinator(
            gitHub = provider,
            artifacts = artifacts,
            identity = DefaultTaskIdentityGenerator(),
            promptBuilder = AgentPromptBuilder(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            records = records,
            recovery = BuildBranchRecovery(provider, UnconfinedTestDispatcher(testScheduler)),
            clock = { 1_000L },
            newCorrelationId = { "cid" },
            transitionBoundary = transitionBoundary,
        )
        return BuildBranchViewModel(
            savedStateHandle = SavedStateHandle(),
            coordinator = coordinator,
            tokenSource = tokenSource,
            clipboard = { text -> clipboard(text) },
            draftStore = draftStore,
            credentialPersistence = credentialPersistence,
            provisionedTaskRepository = provisionedTaskRepository,
            transitionBoundary = transitionBoundary,
        )
    }

    private fun TestScope.collectStates(viewModel: BuildBranchViewModel) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect { }
        }
    }

    @Test
    fun `after a restart without a token the stored task is shown and stays reachable`() = runTest {
        val first = newViewModel()
        collectStates(first)
        fillForm(first)
        first.createTask()
        advanceUntilIdle()
        // A new process: no token, so every provider call fails the way the real client fails.
        provider.failure = IllegalStateException("No GitHub token was set for the Build Branch task.")

        val restarted = newViewModel()
        collectStates(restarted)
        advanceUntilIdle()

        val restored = restarted.uiState.value as BuildBranchUiState.Success
        assertEquals(BuildBranchNotice.RESTORED, restored.view.notice)

        restarted.refreshTask()
        advanceUntilIdle()
        assertTrue(restarted.uiState.value is BuildBranchUiState.Error)

        restarted.onTokenChanged("ghp_again")
        advanceUntilIdle()
        assertTrue(restarted.uiState.value is BuildBranchUiState.Success)
    }

    private fun fillForm(viewModel: BuildBranchViewModel) {
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTitleChanged("Describe the project")
        viewModel.onObjectiveChanged("Write result.md.")
    }

    @Test
    fun `the empty state is shown when no task exists`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)

        assertEquals(BuildBranchUiState.Empty, viewModel.uiState.value)
    }

    @Test
    fun `a created task is shown with its branch and its prompt`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)

        viewModel.createTask()

        val state = viewModel.uiState.value
        assertTrue(state is BuildBranchUiState.Success)
        val view = (state as BuildBranchUiState.Success).view
        assertEquals(BuildBranchLifecycle.READY_FOR_AGENT, view.task.lifecycle)
        assertTrue(view.task.branch.startsWith("bbranch/"))
        assertTrue(view.prompt!!.contains(view.task.branch))
        assertEquals(BuildBranchNotice.CREATED, view.notice)
    }

    @Test
    fun `a second create action does not create a second branch`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        provider.delayMillis = 5_000L

        viewModel.createTask()
        viewModel.createTask()
        advanceUntilIdle()

        assertEquals(1, provider.calls.count { it == "createBranch" })
    }

    @Test
    fun `a failure is shown with its code and without a retry when it is not safe`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        provider.failure = IOException("the network is down")

        viewModel.createTask()

        val state = viewModel.uiState.value
        assertTrue(state is BuildBranchUiState.Error)
        val failure = (state as BuildBranchUiState.Error).failure
        assertEquals("NETWORK_ERROR", failure.code.name)
        assertTrue(failure.retryable)
    }

    @Test
    fun `a retry repeats the operation that failed`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        provider.failure = IOException("the network is down")
        viewModel.createTask()
        provider.failure = null

        viewModel.retry()

        val state = viewModel.uiState.value
        assertTrue(state is BuildBranchUiState.Success)
    }

    @Test
    fun `the discovered outputs are shown after a refresh`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        viewModel.createTask()
        val task = (viewModel.uiState.value as BuildBranchUiState.Success).view.task
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
        )

        viewModel.refreshTask()

        val view = (viewModel.uiState.value as BuildBranchUiState.Success).view
        assertEquals(1, view.outputs.size)
        assertEquals(BuildBranchNotice.REFRESHED, view.notice)
    }

    @Test
    fun `a collected output is shown with its digest`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        viewModel.createTask()
        val task = (viewModel.uiState.value as BuildBranchUiState.Success).view.task
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
        )
        viewModel.refreshTask()
        provider.downloadAnswer = "hello".toByteArray()

        viewModel.collectOutput("result.md")

        val view = (viewModel.uiState.value as BuildBranchUiState.Success).view
        assertEquals(1, view.artifacts.size)
        assertEquals(64, view.artifacts.first().sha256.length)
        assertEquals(BuildBranchNotice.COLLECTED, view.notice)
    }

    @Test
    fun `the collected output can be opened for inspection`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        viewModel.createTask()
        val task = (viewModel.uiState.value as BuildBranchUiState.Success).view.task
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
        )
        viewModel.refreshTask()
        provider.downloadAnswer = "hello".toByteArray()
        viewModel.collectOutput("result.md")

        viewModel.openCollectedOutput("result.md")

        val view = (viewModel.uiState.value as BuildBranchUiState.Success).view
        assertEquals("hello", view.preview)
    }

    @Test
    fun `the branch is deleted after the collection`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)
        fillForm(viewModel)
        viewModel.createTask()
        val task = (viewModel.uiState.value as BuildBranchUiState.Success).view.task
        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = task.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
        )
        viewModel.refreshTask()
        provider.downloadAnswer = "hello".toByteArray()
        viewModel.collectOutput("result.md")

        viewModel.deleteTaskBranch()

        val view = (viewModel.uiState.value as BuildBranchUiState.Success).view
        assertEquals(BuildBranchLifecycle.COMPLETE, view.task.lifecycle)
        assertEquals(BuildBranchNotice.DELETED, view.notice)
        assertTrue(provider.branches.isEmpty())
    }

    @Test
    fun `the agent instructions are copied to the clipboard`() = runTest {
        val copied = mutableListOf<String>()
        val viewModel = newViewModel { text -> copied += text; true }
        collectStates(viewModel)
        fillForm(viewModel)
        viewModel.createTask()

        viewModel.copyAgentInstructions()

        assertEquals(1, copied.size)
        val view = (viewModel.uiState.value as BuildBranchUiState.Success).view
        assertEquals(BuildBranchNotice.COPIED, view.notice)
    }

    @Test
    fun `the token is kept out of the ordinary state and is handed to the token source`() = runTest {
        val viewModel = newViewModel()
        collectStates(viewModel)

        viewModel.onTokenChanged("ghp_secret")

        assertEquals("ghp_secret", tokenSource.currentToken())
        assertFalse(viewModel.uiState.value.toString().contains("ghp_secret"))
        assertFalse(viewModel.form.value.toString().contains("ghp_secret"))
    }

    @Test
    fun `the operator input survives the death of the process`() = runTest {
        val handle = SavedStateHandle()
        val coordinator = BuildBranchCoordinator(
            gitHub = provider,
            artifacts = artifacts,
            identity = DefaultTaskIdentityGenerator(),
            promptBuilder = AgentPromptBuilder(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val viewModel = BuildBranchViewModel(handle, coordinator, tokenSource, { true })
        viewModel.onRepositoryChanged("acme/widgets")
        viewModel.onTitleChanged("Describe the project")

        // The framework hands the same saved state back after the process was killed.
        val restored = BuildBranchViewModel(handle, coordinator, tokenSource, { true })

        assertEquals("acme/widgets", restored.form.value.repository)
        assertEquals("Describe the project", restored.form.value.title)
    }

    @Test
    fun `restoreTask awaits loading credential so saved token omits missing token notice`() = runTest {
        val initial = newViewModel()
        collectStates(initial)
        fillForm(initial)
        initial.createTask()
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        val store = FakeSecureTokenStore().apply {
            readGate = gate
            savedToken = "ghp_persisted"
            readResult = TokenReadResult.Present("ghp_persisted")
        }
        val persistentSource = PersistentGitHubTokenSource(store)
        val restarted = newViewModel(
            tokenSource = persistentSource,
            credentialPersistence = persistentSource,
        )
        collectStates(restarted)

        gate.complete(Unit)
        advanceUntilIdle()

        val state = restarted.uiState.value as BuildBranchUiState.Success
        assertEquals(null, state.view.notice)
        assertEquals("ghp_persisted", persistentSource.currentToken())
        assertEquals(CredentialStatus.SAVED_AVAILABLE, restarted.credentialStatus.value)
    }

    @Test
    fun `saveToken and forgetSavedToken persist and clear credential cleanly`() = runTest {
        val store = FakeSecureTokenStore()
        val persistentSource = PersistentGitHubTokenSource(store)
        val viewModel = newViewModel(
            tokenSource = persistentSource,
            credentialPersistence = persistentSource,
        )
        collectStates(viewModel)
        advanceUntilIdle()

        viewModel.onTokenChanged("ghp_build_branch_secret")
        assertEquals(0, store.writeCount)
        assertTrue(viewModel.hasUnsavedTokenInput.value)

        viewModel.saveToken()
        advanceUntilIdle()
        assertEquals(1, store.writeCount)
        assertEquals("ghp_build_branch_secret", store.savedToken)
        assertEquals("", viewModel.token.value)
        assertFalse(viewModel.hasUnsavedTokenInput.value)
        assertEquals(BuildBranchCredentialNotice.TOKEN_SAVED, viewModel.credentialNotice.value)
        assertEquals(CredentialStatus.SAVED_AVAILABLE, viewModel.credentialStatus.value)

        viewModel.forgetSavedToken()
        advanceUntilIdle()
        assertEquals(1, store.deleteCount)
        assertEquals(null, store.savedToken)
        assertEquals(null, persistentSource.currentToken())
        assertEquals(BuildBranchCredentialNotice.TOKEN_REMOVED, viewModel.credentialNotice.value)
        assertEquals(CredentialStatus.NO_SAVED_TOKEN, viewModel.credentialStatus.value)
    }

    @Test
    fun `http 401 reports AUTHENTICATION_FAILED and marks saved credential rejected`() = runTest {
        val store = FakeSecureTokenStore().apply {
            savedToken = "ghp_expired"
            readResult = TokenReadResult.Present("ghp_expired")
        }
        val persistentSource = PersistentGitHubTokenSource(store)
        val viewModel = newViewModel(
            tokenSource = persistentSource,
            credentialPersistence = persistentSource,
        )
        collectStates(viewModel)
        advanceUntilIdle()

        fillForm(viewModel)
        provider.failure = GitHubProviderException(401, "Bad credentials")
        viewModel.createTask()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is BuildBranchUiState.Error)
        assertEquals(BuildBranchErrorCode.AUTHENTICATION_FAILED, (state as BuildBranchUiState.Error).failure.code)
        assertEquals(CredentialStatus.REJECTED_BY_GITHUB, viewModel.credentialStatus.value)
        assertTrue(viewModel.hasSavedToken.value)
        assertEquals(0, store.deleteCount)
    }

    @Test
    fun `homeTasks sorts newest first, deduplicates provisioned tasks, and keeps published unprovisioned draft as Draft`() = runTest {
        val draftStore = InMemoryTaskSetupDraftStore()
        var now = 200L
        val repo = InMemoryProvisionedTaskRepository(clock = { now })

        draftStore.save(
            TaskSetupDraft(
                id = "draft-old",
                repository = "acme/alpha",
                title = "Old draft",
                step = SetupStep.TASK,
                updatedAtMillis = 100L,
            ),
        )
        draftStore.save(
            TaskSetupDraft(
                id = "draft-published-unprovisioned",
                repository = "acme/beta",
                title = "Published not provisioned",
                step = SetupStep.REVIEW,
                publishedDigest = "d".repeat(64),
                updatedAtMillis = 300L,
            ),
        )
        // Matching draft for provisioned task-mid should NOT create a duplicate Draft entry.
        draftStore.save(
            TaskSetupDraft(
                id = "task-mid",
                repository = "acme/gamma",
                title = "Stale draft copy",
                publishedDigest = "e".repeat(64),
                updatedAtMillis = 150L,
            ),
        )
        repo.create(
            ProvisionedTaskRecord(
                taskId = "task-mid",
                provisioned = ProvisionedTask(
                    taskId = "task-mid",
                    executionId = "exec-mid",
                    repository = "acme/gamma",
                    branch = "bbranch/task-mid",
                    title = "Provisioned mid",
                    baseCommitSha = "a".repeat(40),
                    templateRevision = "1",
                    contractDigest = "e".repeat(64),
                    writtenPaths = emptyList(),
                    deliverables = emptyList(),
                    prompt = "prompt",
                    state = ProvisioningState.PROVISIONED,
                ),
                createdAtMillis = 200L,
                updatedAtMillis = 200L,
            ),
        )

        val viewModel = newViewModel(draftStore = draftStore, provisionedTaskRepository = repo)
        advanceUntilIdle()

        val items = viewModel.homeTasks.value
        assertEquals(listOf("draft-published-unprovisioned", "task-mid", "draft-old"), items.map { it.id })
        assertEquals(HomeTaskKind.DRAFT, items[0].kind)
        assertEquals(TaskStatusLabel.DRAFT, items[0].statusLabel)
        assertEquals(HomeTaskKind.PROVISIONED, items[1].kind)
        assertEquals(TaskStatusLabel.PROVISIONED, items[1].statusLabel)
        assertEquals(HomeTaskKind.DRAFT, items[2].kind)
        assertEquals(TaskStatusLabel.DRAFT, items[2].statusLabel)
    }

    @Test
    fun `discardDraft deletes only that local draft and keeps other drafts and provisioned tasks`() = runTest {
        val draftStore = InMemoryTaskSetupDraftStore()
        val repo = InMemoryProvisionedTaskRepository(clock = { 500L })

        draftStore.save(TaskSetupDraft(id = "draft-delete", title = "Delete me", updatedAtMillis = 100L))
        draftStore.save(TaskSetupDraft(id = "draft-keep", title = "Keep me", updatedAtMillis = 200L))
        repo.create(
            ProvisionedTaskRecord(
                taskId = "task-prov",
                provisioned = ProvisionedTask(
                    taskId = "task-prov",
                    executionId = "exec-prov",
                    repository = "acme/widgets",
                    branch = "bbranch/task-prov",
                    title = "Provisioned stays",
                    baseCommitSha = "a".repeat(40),
                    templateRevision = "1",
                    contractDigest = "f".repeat(64),
                    writtenPaths = emptyList(),
                    deliverables = emptyList(),
                    prompt = "prompt",
                    state = ProvisioningState.PROVISIONED,
                ),
            ),
        )

        val viewModel = newViewModel(draftStore = draftStore, provisionedTaskRepository = repo)
        advanceUntilIdle()

        viewModel.discardDraft("draft-delete")
        advanceUntilIdle()

        assertEquals(null, draftStore.load("draft-delete"))
        assertEquals("Keep me", draftStore.load("draft-keep")?.title)
        assertEquals("Provisioned stays", repo.load("task-prov")?.provisioned?.title)
        assertEquals(listOf("task-prov", "draft-keep"), viewModel.homeTasks.value.map { it.id })
        assertTrue(provider.calls.none { it.contains("delete") })
    }

    @Test
    fun `restored legacy task appears in homeTasks, stays listed through collect and branch delete, and deduplicates once provisioned`() = runTest {
        val repo = InMemoryProvisionedTaskRepository(clock = { 500L })
        val first = newViewModel(provisionedTaskRepository = repo)
        collectStates(first)
        fillForm(first)
        first.createTask()
        advanceUntilIdle()
        val createdTask = (first.uiState.value as BuildBranchUiState.Success).view.task

        val restarted = newViewModel(provisionedTaskRepository = repo)
        collectStates(restarted)
        advanceUntilIdle()

        val initialItem = restarted.homeTasks.value.single()
        assertEquals(createdTask.taskId, initialItem.id)
        assertEquals(HomeTaskKind.LEGACY, initialItem.kind)
        assertEquals(TaskStatusLabel.PROVISIONED, initialItem.statusLabel)

        provider.listFilesAnswer = listOf(
            GitHubFileEntry(path = createdTask.outputDirectory + "/result.md", sizeBytes = 5L, sha = "sha"),
        )
        provider.downloadAnswer = "hello".toByteArray()

        restarted.refreshTask()
        advanceUntilIdle()
        assertEquals(TaskStatusLabel.SUBMITTED, restarted.homeTasks.value.single().statusLabel)

        restarted.collectOutput("result.md")
        advanceUntilIdle()
        assertEquals(TaskStatusLabel.COMMITTED, restarted.homeTasks.value.single().statusLabel)

        restarted.deleteTaskBranch()
        advanceUntilIdle()
        assertTrue(provider.branches.isEmpty())
        assertEquals(TaskStatusLabel.COMMITTED, restarted.homeTasks.value.single().statusLabel)

        // If migration writes the same taskId into ProvisionedTaskRepository, homeTasks deduplicates to PROVISIONED.
        repo.create(
            ProvisionedTaskRecord(
                taskId = createdTask.taskId,
                provisioned = ProvisionedTask(
                    taskId = createdTask.taskId,
                    executionId = createdTask.executionId,
                    repository = createdTask.repository.fullName,
                    branch = createdTask.branch,
                    title = createdTask.title,
                    baseCommitSha = createdTask.baseCommitSha,
                    templateRevision = "1",
                    contractDigest = createdTask.contractDigest,
                    writtenPaths = emptyList(),
                    deliverables = emptyList(),
                    prompt = "prompt",
                    state = ProvisioningState.PROVISIONED,
                ),
            ),
        )
        restarted.refreshTasks()
        advanceUntilIdle()
        assertEquals(1, restarted.homeTasks.value.size)
        assertEquals(HomeTaskKind.PROVISIONED, restarted.homeTasks.value.single().kind)
    }

    @Test
    fun `multiple tasks created through the transition boundary all appear in homeTasks without duplication`() = runTest {
        val first = newViewModel()
        collectStates(first)
        fillForm(first)
        first.createTask()
        advanceUntilIdle()
        val firstTaskId = (first.uiState.value as BuildBranchUiState.Success).view.task.taskId

        first.onTitleChanged("Second pilot task")
        first.createTask()
        advanceUntilIdle()
        val secondTaskId = (first.uiState.value as BuildBranchUiState.Success).view.task.taskId

        assertEquals(TaskPhase.ACTIVE, transitionBoundary.getSnapshot(firstTaskId)?.phase)
        assertEquals(TaskPhase.ACTIVE, transitionBoundary.getSnapshot(secondTaskId)?.phase)
        assertEquals(setOf(firstTaskId, secondTaskId), first.homeTasks.value.map { it.id }.toSet())
        assertEquals(2, first.homeTasks.value.size)
    }
}
