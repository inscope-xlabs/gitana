package com.inscopexlabs.gitana.bbranch.di

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.ProvisionedTaskRecord
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.PersistentGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.github.TokenKeyException
import com.inscopexlabs.gitana.bbranch.github.TokenKeyProvider
import com.inscopexlabs.gitana.bbranch.provision.DeliverableStatus
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.setup.RepositoryHistoryStatus
import com.inscopexlabs.gitana.bbranch.setup.SetupNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class BuildBranchGraphPersistenceTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var context: Context

    private class SoftwareKeyProvider : TokenKeyProvider {
        private var key: SecretKey? = null
        var invalidated: Boolean = false

        override fun getOrCreateKeyForEncrypt(): SecretKey {
            if (invalidated) {
                throw TokenKeyException(invalidated = true, message = "Invalidated")
            }
            return key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
        }

        override fun getKeyForDecrypt(): SecretKey? {
            if (invalidated) {
                throw TokenKeyException(invalidated = true, message = "Invalidated")
            }
            return key
        }

        override fun deleteKey() {
            key = null
            invalidated = false
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        File(context.filesDir, "bbranch").deleteRecursively()
        File(context.noBackupFilesDir, "bbranch").deleteRecursively()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `production graph wires PersistentGitHubTokenSource and shares single instance with ViewModels`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val graph = BuildBranchGraph(
            context = context,
            dispatcher = dispatcher,
            secureTokenStore = com.inscopexlabs.gitana.bbranch.github.FileSecureTokenStore(
                rootDirectory = folder.newFolder(),
                dispatcher = dispatcher,
                keyProvider = SoftwareKeyProvider(),
            ),
        )
        advanceUntilIdle()

        assertTrue(graph.tokenSource is PersistentGitHubTokenSource)
        assertFalse(graph.tokenSource is InMemoryGitHubTokenSource)
        assertSame(graph.tokenSource, graph.credentialPersistence)

        val setupVm = graph.buildTaskSetupViewModel(SavedStateHandle())
        val branchVm = graph.buildViewModel(SavedStateHandle())
        setupVm.start(null)
        advanceUntilIdle()

        setupVm.onTokenChanged("ghp_shared_token")
        assertEquals("ghp_shared_token", graph.tokenSource.currentToken())

        setupVm.saveToken()
        advanceUntilIdle()

        assertEquals(CredentialStatus.SAVED_AVAILABLE, setupVm.uiState.value.credentialStatus)
        assertEquals(CredentialStatus.SAVED_AVAILABLE, branchVm.credentialStatus.value)
        assertEquals("ghp_shared_token", graph.tokenSource.currentToken())
    }

    @Test
    fun `recovery runs when the graph is built without saving a token`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val graph = BuildBranchGraph(
            context = context,
            dispatcher = dispatcher,
            secureTokenStore = com.inscopexlabs.gitana.bbranch.github.FileSecureTokenStore(
                rootDirectory = folder.newFolder(),
                dispatcher = dispatcher,
                keyProvider = SoftwareKeyProvider(),
            ),
        )

        withContext(Dispatchers.Default) { withTimeout(10_000) { graph.startupRecovery.join() } }

        assertTrue(graph.credentialAwareRecoveryCoordinator.resumeState.value != null)
    }

    @Test
    fun `recreating BuildBranchGraph restores saved credential and repository history across simulated restart`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val tokenDir = folder.newFolder()
        val keyProvider = SoftwareKeyProvider()

        val firstGraph = BuildBranchGraph(
            context = context,
            dispatcher = dispatcher,
            secureTokenStore = com.inscopexlabs.gitana.bbranch.github.FileSecureTokenStore(
                rootDirectory = tokenDir,
                dispatcher = dispatcher,
                keyProvider = keyProvider,
            ),
        )
        val firstSetup = firstGraph.buildTaskSetupViewModel(SavedStateHandle())
        firstSetup.start(null)
        advanceUntilIdle()

        firstSetup.onRepositoryChanged("acme/widgets")
        firstSetup.onTokenChanged("ghp_persist_across_restart")
        firstSetup.saveToken()
        firstSetup.next()
        advanceUntilIdle()

        val secondGraph = BuildBranchGraph(
            context = context,
            dispatcher = dispatcher,
            secureTokenStore = com.inscopexlabs.gitana.bbranch.github.FileSecureTokenStore(
                rootDirectory = tokenDir,
                dispatcher = dispatcher,
                keyProvider = keyProvider,
            ),
        )
        val secondSetup = secondGraph.buildTaskSetupViewModel(SavedStateHandle())
        secondSetup.start(null)
        advanceUntilIdle()

        assertEquals(CredentialStatus.SAVED_AVAILABLE, secondSetup.uiState.value.credentialStatus)
        assertEquals("ghp_persist_across_restart", secondGraph.tokenSource.currentToken())
        // Input field stays masked/unfilled (never pre-filled with decrypted token).
        assertEquals("", secondSetup.token.value)
        assertEquals("acme/widgets", secondSetup.uiState.value.draft.repository)
        assertEquals(RepositoryHistoryStatus.OK, secondSetup.uiState.value.repositoryHistoryStatus)
    }

    @Test
    fun `credential unreadable failure does not discard repository history`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val tokenDir = folder.newFolder()
        val keyProvider = SoftwareKeyProvider()

        val firstGraph = BuildBranchGraph(
            context = context,
            dispatcher = dispatcher,
            secureTokenStore = com.inscopexlabs.gitana.bbranch.github.FileSecureTokenStore(
                rootDirectory = tokenDir,
                dispatcher = dispatcher,
                keyProvider = keyProvider,
            ),
        )
        val firstSetup = firstGraph.buildTaskSetupViewModel(SavedStateHandle())
        firstSetup.start(null)
        advanceUntilIdle()
        firstSetup.onRepositoryChanged("acme/widgets")
        firstSetup.onTokenChanged("ghp_will_invalidate")
        firstSetup.saveToken()
        firstSetup.next()
        advanceUntilIdle()

        keyProvider.invalidated = true

        val secondGraph = BuildBranchGraph(
            context = context,
            dispatcher = dispatcher,
            secureTokenStore = com.inscopexlabs.gitana.bbranch.github.FileSecureTokenStore(
                rootDirectory = tokenDir,
                dispatcher = dispatcher,
                keyProvider = keyProvider,
            ),
        )
        val secondSetup = secondGraph.buildTaskSetupViewModel(SavedStateHandle())
        secondSetup.start(null)
        advanceUntilIdle()

        assertEquals(CredentialStatus.UNREADABLE, secondSetup.uiState.value.credentialStatus)
        assertEquals(RepositoryHistoryStatus.OK, secondSetup.uiState.value.repositoryHistoryStatus)
        assertEquals("acme/widgets", secondSetup.uiState.value.draft.repository)

        keyProvider.invalidated = false
        secondSetup.forgetSavedToken()
        advanceUntilIdle()
        assertEquals(SetupNotice.TOKEN_REMOVED, secondSetup.uiState.value.notice)
        assertEquals(CredentialStatus.NO_SAVED_TOKEN, secondSetup.uiState.value.credentialStatus)
    }

    @Test
    fun `default production graph targets noBackupFilesDir for secure credential store`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val graph = BuildBranchGraph(
            context = context,
            dispatcher = dispatcher,
        )
        advanceUntilIdle()

        // Default graph initializes safely without crashing on Robolectric, and does not write
        // any credentials under normal backed-up filesDir.
        assertFalse(File(context.filesDir, "bbranch/credentials/github_token.enc").exists())
        assertTrue(graph.tokenSource is PersistentGitHubTokenSource)
        assertEquals(3, graph.database.openHelper.readableDatabase.version)
        graph.database.close()
    }

    @Test
    fun `recreating BuildBranchGraph restores provisioned task progress from Room database`() = runTest {
        context.deleteDatabase(BuildBranchDatabase.NAME)
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val tokenDir = folder.newFolder()
        val keyProvider = SoftwareKeyProvider()

        val firstGraph = BuildBranchGraph(
            context = context,
            dispatcher = dispatcher,
            secureTokenStore = com.inscopexlabs.gitana.bbranch.github.FileSecureTokenStore(
                rootDirectory = tokenDir,
                dispatcher = dispatcher,
                keyProvider = keyProvider,
            ),
        )
        val setup1 = firstGraph.buildTaskSetupViewModel(SavedStateHandle())
        setup1.start(null)
        advanceUntilIdle()

        val taskId = setup1.uiState.value.draft.id
        setup1.onRepositoryChanged("acme/widgets")
        setup1.onTitleChanged("Persisted graph task")
        setup1.onObjectiveChanged("Survive graph recreation")
        firstGraph.provisionedTaskRepository.create(
            ProvisionedTaskRecord(
                taskId = taskId,
                provisioned = ProvisionedTask(
                    taskId = taskId,
                    executionId = setup1.uiState.value.draft.executionId,
                    repository = "acme/widgets",
                    branch = "bbranch/$taskId",
                    title = "Persisted graph task",
                    baseCommitSha = "a".repeat(40),
                    templateRevision = "1",
                    contractDigest = "d".repeat(64),
                    writtenPaths = listOf(".bbranch/tasks/$taskId/TASK.md"),
                    deliverables = listOf(
                        DeliverableStatus(
                            path = ".bbranch/tasks/$taskId/outputs/out.md",
                            required = true,
                            mediaType = "text/markdown",
                            state = "pending",
                        ),
                    ),
                    prompt = "Prompt text for $taskId",
                    state = ProvisioningState.PROVISIONED,
                ),
            ),
        )
        firstGraph.database.close()

        val secondGraph = BuildBranchGraph(
            context = context,
            dispatcher = dispatcher,
            secureTokenStore = com.inscopexlabs.gitana.bbranch.github.FileSecureTokenStore(
                rootDirectory = tokenDir,
                dispatcher = dispatcher,
                keyProvider = keyProvider,
            ),
        )
        try {
            val taskVm = secondGraph.buildTaskViewModel(taskId, SavedStateHandle())
            val loadedState = withContext(Dispatchers.Default.limitedParallelism(1)) {
                withTimeout(5_000L) {
                    taskVm.uiState.first { it.loaded && it.taskId == taskId }
                }
            }

            assertEquals("Prompt text for $taskId", loadedState.provisioned?.prompt)
            assertEquals(ProvisioningState.PROVISIONED, loadedState.provisioned?.state)
            assertEquals(PilotTaskPhase.ACTIVE, loadedState.taskPhase)
            assertEquals(TaskStatusLabel.PROVISIONED, loadedState.taskStatusLabel)
        } finally {
            secondGraph.database.close()
            context.deleteDatabase(BuildBranchDatabase.NAME)
        }
    }
}
