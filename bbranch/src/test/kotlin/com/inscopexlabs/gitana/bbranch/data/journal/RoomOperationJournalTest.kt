package com.inscopexlabs.gitana.bbranch.data.journal

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationOutcomeState
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * P2.4: Room journal states, events, and restart → OUTCOME_UNKNOWN.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RoomOperationJournalTest {

    private lateinit var db: BuildBranchDatabase
    private lateinit var journal: RoomOperationJournal

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = BuildBranchDatabase.buildInMemory(context)
        journal = RoomOperationJournal(db, clock = { 1_000L })
        db.taskDao().insert(
            TaskEntity(
                taskId = "task-1",
                profile = "single_branch",
                title = "T",
                repositoryId = null,
                repositorySlug = "o/r",
                baseSha = "a".repeat(40),
                phase = "ACTIVE",
                archived = false,
                createdAtMillis = 1L,
                updatedAtMillis = 1L,
            ),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun intentIsStartedNotDone() = runBlocking {
        journal.recordIntent(sampleIntent("op-1"))
        assertEquals(OperationOutcomeState.STARTED, journal.state("op-1"))
        assertFalse(journal.isDone("op-1"))
        assertEquals(1, journal.pendingIntents().size)
    }

    @Test
    fun successIsTerminal() = runBlocking {
        journal.recordIntent(sampleIntent("op-2"))
        journal.record("op-2", "COMMITTED: branch")
        assertEquals(OperationOutcomeState.SUCCEEDED, journal.state("op-2"))
        assertTrue(journal.isDone("op-2"))
        assertNull(journal.intent("op-2"))
        assertTrue(journal.pendingIntents().isEmpty())
    }

    @Test
    fun failureIsExplicit() = runBlocking {
        journal.recordIntent(sampleIntent("op-3"))
        journal.recordFailure("op-3", "network")
        assertEquals(OperationOutcomeState.FAILED, journal.state("op-3"))
        assertFalse(journal.isDone("op-3"))
    }

    @Test
    fun restartTurnsStartedIntoOutcomeUnknown() = runBlocking {
        journal.recordIntent(sampleIntent("op-4"))
        journal.recordIntent(sampleIntent("op-5"))
        journal.record("op-5", "COMMITTED: ok")

        val marked = journal.markUncertainOnRestart()
        assertEquals(1, marked)
        assertEquals(OperationOutcomeState.OUTCOME_UNKNOWN, journal.state("op-4"))
        assertEquals(OperationOutcomeState.SUCCEEDED, journal.state("op-5"))
        assertTrue(journal.pendingIntents().isEmpty())

        val events = db.taskEventDao().listByTask("task-1")
        assertTrue(events.any { it.kind == "operation_outcome_unknown" })
    }

    @Test
    fun recordsAreTaskScoped() = runBlocking {
        journal.recordIntent(sampleIntent("op-6"))
        journal.record("op-6", "done")
        val rows = journal.recordsForTask("task-1")
        assertEquals(1, rows.size)
        assertEquals("op-6", rows.single().operationId)
        assertEquals(OperationOutcomeState.SUCCEEDED, rows.single().state)
    }

    private fun sampleIntent(operationId: String) = OperationIntent(
        operationId = operationId,
        taskId = "task-1",
        operationType = OperationType.CREATE_BRANCH,
        repository = "o/r",
        branch = "bbranch/task-1",
        baseSha = "a".repeat(40),
        recordedAtMillis = 500L,
    )
}
