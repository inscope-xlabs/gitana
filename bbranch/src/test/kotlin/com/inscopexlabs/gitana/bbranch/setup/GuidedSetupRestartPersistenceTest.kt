package com.inscopexlabs.gitana.bbranch.setup

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.application.PilotTaskPhase
import com.inscopexlabs.gitana.bbranch.application.RoomProvisionedTaskRepository
import com.inscopexlabs.gitana.bbranch.application.RoomTaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.TaskStatusLabel
import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.delivery.GitDataCommitter
import com.inscopexlabs.gitana.bbranch.delivery.VerifiedArchive
import com.inscopexlabs.gitana.bbranch.domain.AttemptState
import com.inscopexlabs.gitana.bbranch.domain.BranchState
import com.inscopexlabs.gitana.bbranch.domain.DeliveryLifecycleState
import com.inscopexlabs.gitana.bbranch.domain.OperationState
import com.inscopexlabs.gitana.bbranch.domain.TaskPhase
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.github.InMemoryGitHubTokenSource
import com.inscopexlabs.gitana.bbranch.ledger.RoomAuditLedger
import com.inscopexlabs.gitana.bbranch.provision.ContractProvisioner
import com.inscopexlabs.gitana.bbranch.provision.InMemoryOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationDisposition
import com.inscopexlabs.gitana.bbranch.state.DeliveryState
import com.inscopexlabs.gitana.bbranch.state.ExecutionState
import com.inscopexlabs.gitana.bbranch.state.RepositoryState
import com.inscopexlabs.gitana.bbranch.ui.task.TaskViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * End-to-end restart verification for guided setup (`single_branch`) routed through
 * [RoomTaskTransitionBoundary] over a disk-backed Room database (P3.3, PR-11, PIR-003).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuidedSetupRestartPersistenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private val dbName = "guided-setup-restart-test.db"
    private val liveSecretToken = "ghp_P33GuidedSetupSecretTokenValue123456"

    private lateinit var provider: FakeGitHubPort
    private lateinit var tokenSource: InMemoryGitHubTokenSource
    private lateinit var drafts: InMemoryTaskSetupDraftStore
    private lateinit var published: InMemoryPublishedContractStore
    private lateinit var templates: InMemoryTemplateStore
    private lateinit var identity: FakeIdentityGenerator
    private lateinit var journal: InMemoryOperationJournal
    private lateinit var archiveDir: java.io.File

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
        provider = FakeGitHubPort()
        tokenSource = InMemoryGitHubTokenSource().apply { setToken(liveSecretToken) }
        drafts = InMemoryTaskSetupDraftStore()
        published = InMemoryPublishedContractStore()
        templates = InMemoryTemplateStore()
        identity = FakeIdentityGenerator()
        journal = InMemoryOperationJournal()
        archiveDir = tempFolder.newFolder("archive")
    }

    @After
    fun tearDown() {
        activeStores.forEach { it.clear() }
        activeStores.clear()
        dbExecutors.keys.toList().forEach { closeDatabaseSimulatingRestart(it) }
        context.deleteDatabase(dbName)
        Dispatchers.resetMain()
    }

    private val dbExecutors = mutableMapOf<BuildBranchDatabase, Pair<java.util.concurrent.ExecutorService, java.util.concurrent.ExecutorService>>()

    private fun openDiskDb(): BuildBranchDatabase {
        val txExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val queryExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
        return Room.databaseBuilder(context, BuildBranchDatabase::class.java, dbName)
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2, BuildBranchDatabase.MIGRATION_2_3)
            .setTransactionExecutor(txExecutor)
            .setQueryExecutor(queryExecutor)
            .allowMainThreadQueries()
            .build()
            .also { dbExecutors[it] = txExecutor to queryExecutor }
    }

    private fun boundaryOf(db: BuildBranchDatabase, clock: () -> Long = { 1_000L }) =
        RoomTaskTransitionBoundary(
            database = db,
            clock = clock,
            extraSecretsProvider = { listOfNotNull(tokenSource.currentToken()) },
        )

    private fun repoOf(db: BuildBranchDatabase, boundary: RoomTaskTransitionBoundary, clock: () -> Long = { 1_000L }) =
        RoomProvisionedTaskRepository(
            database = db,
            clock = clock,
            transitionBoundary = boundary,
        )

    private fun ledgerOf(db: BuildBranchDatabase, clock: () -> Long = { 1_000L }) =
        RoomAuditLedger(
            ledger = db.auditLedgerDao(),
            events = db.taskEventDao(),
            clock = clock,
            database = db,
            extraSecretsProvider = { listOfNotNull(tokenSource.currentToken()) },
        )

    private val activeStores = mutableListOf<androidx.lifecycle.ViewModelStore>()

    private fun trackVm(vm: androidx.lifecycle.ViewModel) {
        val store = androidx.lifecycle.ViewModelStore()
        val provider = androidx.lifecycle.ViewModelProvider(
            store,
            object : androidx.lifecycle.ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = vm as T
            },
        )
        provider.get(vm::class.java)
        activeStores += store
    }

    private fun closeDatabaseSimulatingRestart(db: BuildBranchDatabase) {
        activeStores.forEach { it.clear() }
        activeStores.clear()
        val executors = dbExecutors.remove(db)
        if (executors != null) {
            val (txExecutor, queryExecutor) = executors
            // Allow cancelled viewModelScope coroutines a brief window to unwind before draining.
            txExecutor.shutdown()
            queryExecutor.shutdown()
            txExecutor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)
            queryExecutor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        db.close()
    }

    private fun newSetupVm(
        db: BuildBranchDatabase,
        boundary: RoomTaskTransitionBoundary,
        repo: RoomProvisionedTaskRepository,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ): TaskSetupViewModel = TaskSetupViewModel(
        savedStateHandle = savedStateHandle,
        draftStore = drafts,
        publishedStore = published,
        templateStore = templates,
        gitHub = provider,
        tokenSource = tokenSource,
        identity = identity,
        provisioner = ContractProvisioner(gitHub = provider, journal = journal, identity = identity),
        provisionedTaskRepository = repo,
        operationJournal = journal,
        ledger = ledgerOf(db),
        transitionBoundary = boundary,
    ).also(::trackVm)

    private fun newTaskVm(
        taskId: String,
        db: BuildBranchDatabase,
        boundary: RoomTaskTransitionBoundary,
        repo: RoomProvisionedTaskRepository,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): TaskViewModel = TaskViewModel(
        taskId = taskId,
        savedStateHandle = SavedStateHandle(),
        provisionedTaskRepository = repo,
        gitHub = provider,
        committer = GitDataCommitter(gitHub = provider, journal = journal),
        archive = VerifiedArchive(rootDirectory = archiveDir, dispatcher = dispatcher),
        ledger = ledgerOf(db),
        identity = identity,
        transitionBoundary = boundary,
    ).also(::trackVm)

    private fun fillWizard(vm: TaskSetupViewModel, title: String) {
        vm.start(null)
        vm.onRepositoryChanged("acme/widgets")
        vm.onTokenChanged(liveSecretToken)
        vm.onTitleChanged(title)
        vm.onObjectiveChanged("Produce the verified report.")
        vm.onSuccessCriterionAdded("outputs/report.txt exists.")
        vm.onDeliverableAdded("outputs/report.txt")
        vm.onCapabilityChanged(AgentCapability.TEXT_ONLY)
    }

    private fun envelopeOf(contract: BuildTaskContract): String {
        val path = contract.delivery.requiredArtifacts[0].path
        val manifest = "{\"files\":[{\"path\":\"$path\",\"media_type\":\"text/plain\"}]}"
        return listOf(
            "--- BEGIN GITANA DELIVERY v1 ---",
            "contract: ${contract.contract.name}",
            "contract_version: ${contract.contract.version}",
            "contract_digest: ${contract.digest()}",
            "task_id: ${contract.task.taskId}",
            "execution_id: ${contract.task.executionId}",
            "manifest: $manifest",
            "--- FILE $path ---",
            "hello world",
            "--- END FILE $path ---",
            "--- END GITANA DELIVERY v1 ---",
        ).joinToString("\n")
    }

    @Test
    fun `draft saved mid wizard survives restart`() = runTest {
        val db1 = openDiskDb()
        val draftId: String
        try {
            val boundary = boundaryOf(db1)
            val repo = repoOf(db1, boundary)
            val vm1 = newSetupVm(db1, boundary, repo)
            vm1.start(null)
            advanceUntilIdle()
            draftId = vm1.uiState.value.draft.id
            vm1.onRepositoryChanged("acme/widgets")
            vm1.onTitleChanged("Mid-wizard task")
            vm1.onObjectiveChanged("Keep draft across restart.")
            vm1.onDeliverableAdded("outputs/report.txt")
            advanceUntilIdle()
        } finally {
            closeDatabaseSimulatingRestart(db1)
        }

        val db2 = openDiskDb()
        try {
            val boundary = boundaryOf(db2)
            val repo = repoOf(db2, boundary)
            val vm2 = newSetupVm(db2, boundary, repo)
            vm2.start(draftId)
            advanceUntilIdle()
            assertEquals("acme/widgets", vm2.uiState.value.draft.repository)
            assertEquals("Mid-wizard task", vm2.uiState.value.draft.title)
            assertEquals("Keep draft across restart.", vm2.uiState.value.draft.objective)
            assertNull(boundary.getSnapshot(draftId))
        } finally {
            closeDatabaseSimulatingRestart(db2)
        }
    }

    @Test
    fun `provision failure after freeze stays FROZEN with OUTCOME_UNKNOWN operation and attention notice`() = runTest {
        provider.writeFailure = IllegalStateException("Network timeout leaking $liveSecretToken")
        val db1 = openDiskDb()
        val taskId: String
        try {
            val boundary = boundaryOf(db1)
            val repo = repoOf(db1, boundary)
            val vm = newSetupVm(db1, boundary, repo)
            fillWizard(vm, "Failing provision")
            advanceUntilIdle()
            taskId = vm.uiState.value.draft.id
            vm.provision()
            awaitCondition { !vm.uiState.value.busy && vm.uiState.value.failure != null }
            assertNull(vm.uiState.value.provisioned)
        } finally {
            closeDatabaseSimulatingRestart(db1)
        }

        val db2 = openDiskDb()
        try {
            val boundary = boundaryOf(db2)
            val snapshot = boundary.getSnapshot(taskId)!!
            assertEquals(TaskPhase.FROZEN, snapshot.phase)
            assertEquals(BranchState.ABSENT, snapshot.branch?.state ?: BranchState.ABSENT)
            val op = snapshot.operations.single()
            assertEquals(OperationState.OUTCOME_UNKNOWN, op.state)
            assertEquals(OperationDisposition.RESTART, op.disposition)

            val events = db2.taskEventDao().listByTask(taskId)
            assertTrue(events.any { it.kind == "task_attention" && it.payloadJson.contains("PROVISION_FAILED") })
            assertNoSecretLeaks(db2, taskId)
            assertTrue(RoomAuditLedger(db2.auditLedgerDao(), db2.taskEventDao()).verify(taskId).intact)
        } finally {
            closeDatabaseSimulatingRestart(db2)
        }
    }

    @Test
    fun `every guided setup delivery step survives restart through transition boundary`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var now = 1_000L
        val taskId: String
        val committedSha: String

        // Step 1: Provision (ACTIVE, branch PRESENT, operation SUCCEEDED, attempt ISSUED).
        val db1 = openDiskDb()
        try {
            val boundary = boundaryOf(db1) { now }
            val repo = repoOf(db1, boundary) { now }
            val setupVm = newSetupVm(db1, boundary, repo)
            fillWizard(setupVm, "Full lifecycle task")
            advanceUntilIdle()
            setupVm.provision()
            awaitCondition { !setupVm.uiState.value.busy && setupVm.uiState.value.provisioned != null }
            taskId = setupVm.uiState.value.provisioned!!.taskId
            val snap = boundary.getSnapshot(taskId)!!
            assertEquals(TaskPhase.ACTIVE, snap.phase)
            assertEquals(BranchState.PRESENT, snap.branch?.state)
            assertTrue(snap.operations.any { it.state == OperationState.SUCCEEDED })
            assertEquals(AttemptState.ISSUED, snap.attempts.single().state)
        } finally {
            closeDatabaseSimulatingRestart(db1)
        }

        // Step 2: Restart -> validate delivery (COLLECTING, attempt VALIDATED).
        now = 2_000L
        val db2 = openDiskDb()
        try {
            val boundary = boundaryOf(db2) { now }
            val repo = repoOf(db2, boundary) { now }
            val taskVm = newTaskVm(taskId, db2, boundary, repo, dispatcher)
            awaitLoaded(taskVm, taskId)
            assertEquals(PilotTaskPhase.ACTIVE, taskVm.uiState.value.taskPhase)
            assertEquals(TaskStatusLabel.PROVISIONED, taskVm.uiState.value.taskStatusLabel)

            val prevVersion = taskVm.uiState.value.recordVersion ?: 0L
            taskVm.onDeliveryTextChanged(envelopeOf(taskVm.currentContract()!!))
            taskVm.validateDelivery()
            awaitCondition {
                !taskVm.uiState.value.busy &&
                    taskVm.uiState.value.taskPhase == PilotTaskPhase.COLLECTING &&
                    (taskVm.uiState.value.recordVersion ?: 0L) > prevVersion
            }
            val expectedV2 = taskVm.uiState.value.recordVersion!!
            val snap = boundary.getSnapshot(taskId)!!
            assertEquals(TaskPhase.COLLECTING, snap.phase)
            assertEquals(AttemptState.VALIDATED, snap.attempts.single().state)
            assertTrue(snap.recordVersion >= expectedV2)
        } finally {
            closeDatabaseSimulatingRestart(db2)
        }

        // Step 3: Restart -> commit delivery (DELIVERING, delivery DELIVERED).
        now = 3_000L
        val db3 = openDiskDb()
        try {
            val boundary = boundaryOf(db3) { now }
            val repo = repoOf(db3, boundary) { now }
            val taskVm = newTaskVm(taskId, db3, boundary, repo, dispatcher)
            awaitLoaded(taskVm, taskId)
            assertEquals(PilotTaskPhase.COLLECTING, taskVm.uiState.value.taskPhase)
            assertEquals(DeliveryState.CHECKS_PASSED, taskVm.uiState.value.taskState.delivery)

            taskVm.commitDelivery()
            awaitCondition {
                !taskVm.uiState.value.busy &&
                    taskVm.uiState.value.commitSha.isNotBlank() &&
                    taskVm.uiState.value.taskPhase == PilotTaskPhase.DELIVERING
            }
            committedSha = taskVm.uiState.value.commitSha
            assertTrue(committedSha.isNotBlank())

            val snap = boundary.getSnapshot(taskId)!!
            assertEquals(TaskPhase.DELIVERING, snap.phase)
            assertEquals(DeliveryLifecycleState.DELIVERED, snap.latestDelivery?.state)
            assertEquals(committedSha, snap.latestDelivery?.commitSha)
            assertEquals(TaskStatusLabel.COMMITTED, taskVm.uiState.value.taskStatusLabel)
        } finally {
            closeDatabaseSimulatingRestart(db3)
        }

        // Step 4: Restart -> verify DELIVERING persists -> collect & verify archive (COMPLETE, SIGNED_OFF).
        now = 4_000L
        val db4 = openDiskDb()
        try {
            val boundary = boundaryOf(db4) { now }
            val repo = repoOf(db4, boundary) { now }
            val taskVm = newTaskVm(taskId, db4, boundary, repo, dispatcher)
            awaitLoaded(taskVm, taskId)
            assertEquals(PilotTaskPhase.DELIVERING, taskVm.uiState.value.taskPhase)
            assertEquals(committedSha, taskVm.uiState.value.commitSha)
            assertEquals(TaskStatusLabel.COMMITTED, taskVm.uiState.value.taskStatusLabel)

            val prevVersion = taskVm.uiState.value.recordVersion ?: 0L
            taskVm.collectDelivery()
            awaitCondition {
                taskVm.uiState.value.failure != null || (
                    !taskVm.uiState.value.busy &&
                        taskVm.uiState.value.archiveVerification?.verified == true &&
                        (taskVm.uiState.value.recordVersion ?: 0L) > prevVersion
                    )
            }
            assertNull("Unexpected failure: ${taskVm.uiState.value.failure}", taskVm.uiState.value.failure)
            assertTrue(taskVm.uiState.value.archiveVerification?.verified == true)
            assertEquals(PilotTaskPhase.COMPLETE, taskVm.uiState.value.taskPhase)
            assertEquals(ExecutionState.COMPLETED, taskVm.uiState.value.taskState.execution)

            val snap = boundary.getSnapshot(taskId)!!
            assertEquals(TaskPhase.COMPLETE, snap.phase)
            assertEquals(AttemptState.SIGNED_OFF, snap.attempts.single().state)
        } finally {
            closeDatabaseSimulatingRestart(db4)
        }

        // Step 5: Failed branch deletion records BRANCH_DELETE_FAILED attention & leaves branch PRESENT (LIF-4).
        now = 5_000L
        provider.deleteFails = true
        val db5 = openDiskDb()
        try {
            val boundary = boundaryOf(db5) { now }
            val repo = repoOf(db5, boundary) { now }
            val taskVm = newTaskVm(taskId, db5, boundary, repo, dispatcher)
            awaitLoaded(taskVm, taskId)
            taskVm.deleteTaskBranch(confirmedUnmerged = true)
            awaitCondition { !taskVm.uiState.value.busy && taskVm.uiState.value.failure != null }

            val snap = boundary.getSnapshot(taskId)!!
            assertEquals(TaskPhase.COMPLETE, snap.phase)
            assertEquals(BranchState.PRESENT, snap.branch?.state)
            assertTrue(
                db5.taskEventDao().listByTask(taskId)
                    .any { it.kind == "task_attention" && it.payloadJson.contains("BRANCH_DELETE_FAILED") },
            )
        } finally {
            closeDatabaseSimulatingRestart(db5)
        }

        // Step 6: Successful branch deletion transitions PRESENT -> DELETED even when COMPLETE (LIF-3).
        now = 6_000L
        provider.deleteFails = false
        val db6 = openDiskDb()
        try {
            val boundary = boundaryOf(db6) { now }
            val repo = repoOf(db6, boundary) { now }
            val taskVm = newTaskVm(taskId, db6, boundary, repo, dispatcher)
            awaitLoaded(taskVm, taskId)
            val prevVersion = taskVm.uiState.value.recordVersion ?: 0L
            taskVm.deleteTaskBranch(confirmedUnmerged = true)
            awaitCondition {
                !taskVm.uiState.value.busy &&
                    taskVm.uiState.value.taskState.repository == RepositoryState.BRANCH_DELETED &&
                    (taskVm.uiState.value.recordVersion ?: 0L) > prevVersion
            }
            assertEquals(RepositoryState.BRANCH_DELETED, taskVm.uiState.value.taskState.repository)
        } finally {
            closeDatabaseSimulatingRestart(db6)
        }

        // Step 7: Final restart verifies COMPLETE, DELETED, intact hash chain, and zero secret leaks.
        val db7 = openDiskDb()
        try {
            val boundary = boundaryOf(db7) { now }
            val repo = repoOf(db7, boundary) { now }
            val loaded = repo.load(taskId)!!
            assertEquals(PilotTaskPhase.COMPLETE, loaded.phase)
            assertEquals(RepositoryState.BRANCH_DELETED, loaded.taskState.repository)
            assertEquals(BranchState.DELETED, boundary.getSnapshot(taskId)?.branch?.state)
            assertNoSecretLeaks(db7, taskId)
            assertTrue(ledgerOf(db7) { now }.verify(taskId).intact)
        } finally {
            closeDatabaseSimulatingRestart(db7)
        }
    }

    @Test
    fun `updating contract from COLLECTING returns to ACTIVE and preserves revision 1 across restart`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val taskId: String
        val db1 = openDiskDb()
        try {
            val boundary = boundaryOf(db1)
            val repo = repoOf(db1, boundary)
            val setupVm = newSetupVm(db1, boundary, repo)
            fillWizard(setupVm, "Revision 1 title")
            advanceUntilIdle()
            setupVm.provision()
            awaitCondition { !setupVm.uiState.value.busy && setupVm.uiState.value.provisioned != null }
            taskId = setupVm.uiState.value.provisioned!!.taskId

            val taskVm = newTaskVm(taskId, db1, boundary, repo, dispatcher)
            awaitLoaded(taskVm, taskId)
            val prevVersion = taskVm.uiState.value.recordVersion ?: 0L
            taskVm.onDeliveryTextChanged(envelopeOf(taskVm.currentContract()!!))
            taskVm.validateDelivery()
            awaitCondition {
                !taskVm.uiState.value.busy &&
                    taskVm.uiState.value.taskPhase == PilotTaskPhase.COLLECTING &&
                    (taskVm.uiState.value.recordVersion ?: 0L) > prevVersion
            }
            assertEquals(TaskPhase.COLLECTING, boundary.getSnapshot(taskId)?.phase)

            val editVm = newSetupVm(db1, boundary, repo)
            editVm.start(draftId = null, editTaskId = taskId)
            awaitCondition { editVm.uiState.value.loaded && editVm.uiState.value.editingTaskId == taskId }
            editVm.onTitleChanged("Revision 2 title")
            editVm.updateTask()
            awaitCondition { !editVm.uiState.value.busy && editVm.uiState.value.provisioned != null }
            assertNotNull(editVm.uiState.value.provisioned)
        } finally {
            closeDatabaseSimulatingRestart(db1)
        }

        val db2 = openDiskDb()
        try {
            val boundary = boundaryOf(db2)
            val repo = repoOf(db2, boundary)
            val revisions = repo.listContractRevisions(taskId)
            assertEquals(listOf(2, 1), revisions.map { it.revision })
            val snap = boundary.getSnapshot(taskId)!!
            assertEquals(TaskPhase.ACTIVE, snap.phase)
            val attempts = snap.attempts.sortedBy { it.attemptNumber }
            assertEquals(2, attempts.size)
            assertEquals(AttemptState.SUPERSEDED, attempts[0].state)
            assertEquals(AttemptState.ISSUED, attempts[1].state)
            assertNoSecretLeaks(db2, taskId)
            assertTrue(ledgerOf(db2).verify(taskId).intact)
        } finally {
            closeDatabaseSimulatingRestart(db2)
        }
    }

    private suspend fun awaitLoaded(taskVm: TaskViewModel, taskId: String) {
        withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(5_000L) {
                taskVm.uiState.first { it.loaded && it.taskId == taskId }
            }
        }
    }

    private suspend fun awaitCondition(condition: suspend () -> Boolean) {
        withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(5_000L) {
                while (!condition()) {
                    kotlinx.coroutines.delay(15L)
                }
            }
        }
    }

    private suspend fun assertNoSecretLeaks(db: BuildBranchDatabase, taskId: String) {
        val eventsText = db.taskEventDao().listByTask(taskId).joinToString(" ") { it.payloadJson }
        val ledgerText = db.auditLedgerDao().listBySubject(taskId)
            .joinToString(" ") { "${it.summary} ${it.detail.orEmpty()}" }
        assertFalse("Secret leaked into task_events", eventsText.contains(liveSecretToken))
        assertFalse("Secret leaked into audit_ledger", ledgerText.contains(liveSecretToken))
        assertFalse("Token prefix leaked into task_events", eventsText.contains("ghp_"))
        assertFalse("Token prefix leaked into audit_ledger", ledgerText.contains("ghp_"))
    }
}
