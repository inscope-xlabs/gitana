package com.inscopexlabs.gitana.bbranch.ledger

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.data.database.TaskEventEntity
import com.inscopexlabs.gitana.bbranch.data.journal.RoomOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Room-backed ledger: chained entries, the journal's events beside them, and a forged row. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomAuditLedgerTest {

    private lateinit var db: BuildBranchDatabase
    private lateinit var ledger: RoomAuditLedger
    private var now = 1_000L

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = BuildBranchDatabase.buildInMemory(context)
        ledger = RoomAuditLedger(db.taskEventDao(), clock = { now++ })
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
    fun recordedEntriesAreStoredChainedAndInOrder() = runBlocking {
        assertTrue(ledger.record("task-1", LedgerCategory.LIFECYCLE, "task_opened", "Task opened"))
        assertTrue(
            ledger.record(
                "task-1", LedgerCategory.USER_ACTION, "primary_action", "Pressed COPY_HANDOFF",
                actor = AuditEntry.ACTOR_USER, detail = "d",
            ),
        )

        val entries = ledger.entries("task-1")

        assertEquals(listOf("task_opened", "primary_action"), entries.map { it.event })
        assertEquals(LedgerCategory.USER_ACTION, entries[1].category)
        assertEquals("user", entries[1].actor)
        assertEquals("d", entries[1].detail)
        assertEquals(entries[0].hash, entries[1].prevHash)
        assertTrue(ledger.verify("task-1").intact)
    }

    @Test
    fun entriesSurviveANewLedgerInstanceOnTheSameDatabase() = runBlocking {
        ledger.record("task-1", LedgerCategory.SYSTEM, "a", "one")

        val reopened = RoomAuditLedger(db.taskEventDao(), clock = { now++ })
        reopened.record("task-1", LedgerCategory.SYSTEM, "b", "two")

        val entries = reopened.entries("task-1")
        assertEquals(2, entries.size)
        assertEquals(entries[0].hash, entries[1].prevHash)
    }

    @Test
    fun journalEventsAppearUnchainedBesideLedgerEntries() = runBlocking {
        val journal = RoomOperationJournal(db, clock = { now++ })
        journal.recordIntent(
            OperationIntent(
                operationId = "op-1", taskId = "task-1", operationType = OperationType.CREATE_BRANCH,
                repository = "o/r", branch = "b", baseSha = "a".repeat(40),
            ),
        )
        ledger.record("task-1", LedgerCategory.USER_ACTION, "primary_action", "Pressed", actor = AuditEntry.ACTOR_USER)

        val entries = ledger.entries("task-1")

        assertEquals(2, entries.size)
        assertEquals(LedgerCategory.PROCESS, entries[0].category)
        assertFalse(entries[0].chained)
        assertTrue(entries[0].summary.contains("op-1"))
        assertTrue(entries[1].chained)
        val check = ledger.verify("task-1")
        assertTrue(check.intact)
        assertEquals(1, check.checked)
        assertEquals(1, check.unchained)
    }

    @Test
    fun aForgedLedgerRowIsFoundByVerify() = runBlocking {
        ledger.record("task-1", LedgerCategory.SYSTEM, "a", "one")
        db.taskEventDao().insert(
            TaskEventEntity(
                taskId = "task-1",
                kind = RoomAuditLedger.LEDGER_KIND,
                payloadJson = """{"v":"1","category":"system","event":"forged","actor":"system",""" +
                    """"summary":"not from the ledger","prev_hash":null,"hash":"deadbeef"}""",
                recordedAtMillis = 5_000L,
            ),
        )

        val check = ledger.verify("task-1")

        assertFalse(check.intact)
        assertEquals(ledger.entries("task-1").last().sequence, check.brokenAtSequence)
    }

    @Test
    fun aTaskThatDoesNotExistRefusesTheEntryInsteadOfThrowing() = runBlocking {
        assertFalse(ledger.record("no-such-task", LedgerCategory.SYSTEM, "a", "x"))
    }
}
