package com.inscopexlabs.gitana.bbranch.workflow

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.application.RoomTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.GitHubBranch
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.provision.FileOperationJournal
import com.inscopexlabs.gitana.bbranch.storage.FileTaskRecordStore
import com.inscopexlabs.gitana.bbranch.storage.InMemoryArtifactStore
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import com.inscopexlabs.gitana.bbranch.task.DefaultTaskIdentityGenerator
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * Verifies P3.2 / PIR-001 end-to-end against a disk-backed [BuildBranchDatabase]:
 * ten sequential original-flow tasks persist independently across database and ViewModel
 * restarts, with intact hash-chained audit ledgers and scrubbed secrets.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OriginalFlowMultiTaskPersistenceTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun openDiskDatabase(name: String): BuildBranchDatabase =
        Room.databaseBuilder(context, BuildBranchDatabase::class.java, name)
            .addMigrations(
                BuildBranchDatabase.MIGRATION_1_2,
                BuildBranchDatabase.MIGRATION_2_3,
            )
            .addCallback(BuildBranchDatabase.LEDGER_TRIGGERS_CALLBACK)
            .build()

    @Test
    fun `ten tasks created in original flow persist independently across restart with intact ledger chains`() = runTest {
        val dbName = "bbranch-p32-pir001-${System.nanoTime()}.db"
        val provider = FakeGitHubPort()
        val artifacts = InMemoryArtifactStore()
        var now = 1_000L

        val db1 = openDiskDatabase(dbName)
        val createdTaskIds = mutableListOf<String>()
        val createdBranches = mutableSetOf<String>()
        try {
            val boundary1 = RoomTaskTransitionBoundary(db1, clock = { now++ })
            val coordinator1 = BuildBranchCoordinator(
                gitHub = provider,
                artifacts = artifacts,
                identity = DefaultTaskIdentityGenerator(),
                promptBuilder = AgentPromptBuilder(),
                dispatcher = testDispatcher,
                records = FileTaskRecordStore(temporaryFolder.root, testDispatcher),
                journal = FileOperationJournal(temporaryFolder.root, testDispatcher),
                clock = { now++ },
                transitionBoundary = boundary1,
            )
            for (index in 1..10) {
                val task = coordinator1.createTask(
                    repositoryOwner = "acme",
                    repositoryName = "widgets",
                    title = "Pilot task $index",
                    objective = "Produce result-$index.md",
                    outputFileName = "result.md",
                ).getOrThrow()
                createdTaskIds += task.taskId
                createdBranches += task.branch
            }
        } finally {
            db1.close()
        }

        assertEquals(10, createdTaskIds.toSet().size)
        assertEquals(10, createdBranches.size)

        // Reopen database & ViewModel simulating a full process restart.
        val db2 = openDiskDatabase(dbName)
        try {
            val boundary2 = RoomTaskTransitionBoundary(db2, clock = { now++ })
            val coordinator2 = BuildBranchCoordinator(
                gitHub = provider,
                artifacts = artifacts,
                identity = DefaultTaskIdentityGenerator(),
                promptBuilder = AgentPromptBuilder(),
                dispatcher = testDispatcher,
                records = FileTaskRecordStore(temporaryFolder.root, testDispatcher),
                journal = FileOperationJournal(temporaryFolder.root, testDispatcher),
                clock = { now++ },
                transitionBoundary = boundary2,
            )
            val persisted = coordinator2.trackedTasks()
            assertEquals(10, persisted.size)
            assertEquals(createdTaskIds.toSet(), persisted.map { it.taskId }.toSet())

            val ledger = RoomAuditLedger(db2.auditLedgerDao(), db2.taskEventDao())
            for (snapshot in persisted) {
                assertEquals(TaskPhase.ACTIVE, snapshot.phase)
                assertEquals(BranchState.PRESENT, snapshot.branch?.state)
                assertEquals(OperationState.SUCCEEDED, snapshot.operations.single().state)
                val entries = ledger.entries(snapshot.taskId)
                assertTrue(entries.size >= 5)
                assertTrue("Ledger chain broken for ${snapshot.taskId}", ledger.verify(snapshot.taskId).intact)
            }

            val viewModel = BuildBranchViewModel(
                savedStateHandle = SavedStateHandle(),
                coordinator = coordinator2,
                tokenSource = InMemoryGitHubTokenSource(),
                clipboard = { true },
                transitionBoundary = boundary2,
            )
            val items = kotlinx.coroutines.withContext(Dispatchers.Default) {
                withTimeout(5_000L) {
                    viewModel.homeTasks.first { it.size == 10 }
                }
            }
            assertEquals(10, items.size)
            assertEquals(createdTaskIds.toSet(), items.map { it.id }.toSet())
        } finally {
            db2.close()
        }
    }

    @Test
    fun `failure details recorded through Room boundary scrub live tokens`() = runTest {
        val db = BuildBranchDatabase.buildInMemory(context)
        val liveSecret = "custom_live_session_secret_987654"
        val patSecret = "ghp_1234567890abcdefghijklmnopqrstuvwxyz"
        try {
            val boundary = RoomTaskTransitionBoundary(
                database = db,
                clock = { 2_000L },
                extraSecretsProvider = { listOf(liveSecret) },
            )
            val failingGitHub = object : BBranchGitHubPort by FakeGitHubPort() {
                override suspend fun createBranch(
                    repository: RepositoryRef,
                    branch: String,
                    baseSha: String,
                ): GitHubBranch {
                    throw IOException("Failed with Bearer $liveSecret and token $patSecret")
                }
            }
            val coordinator = BuildBranchCoordinator(
                gitHub = failingGitHub,
                artifacts = InMemoryArtifactStore(),
                identity = DefaultTaskIdentityGenerator(),
                promptBuilder = AgentPromptBuilder(),
                dispatcher = testDispatcher,
                journal = FileOperationJournal(temporaryFolder.root, testDispatcher),
                clock = { 2_000L },
                transitionBoundary = boundary,
            )

            val result = coordinator.createTask("acme", "widgets", "Secret test", "Obj", "result.md")
            assertTrue(result.isFailure)

            val snapshot = boundary.listActiveTasks().single()
            assertEquals(TaskPhase.DRAFT, snapshot.phase)
            val eventsJson = db.taskEventDao().listByTask(snapshot.taskId).joinToString { it.payloadJson }
            val ledgerText = db.auditLedgerDao().listBySubject(snapshot.taskId)
                .joinToString { "${it.summary} ${it.detail.orEmpty()}" }
            assertFalse(eventsJson.contains(liveSecret))
            assertFalse(eventsJson.contains(patSecret))
            assertFalse(ledgerText.contains(liveSecret))
            assertFalse(ledgerText.contains(patSecret))
            assertTrue(RoomAuditLedger(db.auditLedgerDao(), db.taskEventDao()).verify(snapshot.taskId).intact)
        } finally {
            db.close()
        }
    }
}
