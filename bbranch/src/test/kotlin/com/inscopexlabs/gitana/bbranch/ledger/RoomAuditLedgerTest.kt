package com.inscopexlabs.gitana.bbranch.ledger

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.inscopexlabs.gitana.bbranch.data.database.AuditLedgerEntity
import com.inscopexlabs.gitana.bbranch.data.database.BuildBranchDatabase
import com.inscopexlabs.gitana.bbranch.data.database.TaskEntity
import com.inscopexlabs.gitana.bbranch.data.journal.RoomOperationJournal
import com.inscopexlabs.gitana.bbranch.provision.OperationIntent
import com.inscopexlabs.gitana.bbranch.provision.OperationType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Room-backed ledger on the `audit_ledger` table: durability, append-only, journal merge. */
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
        ledger = newLedger()
        db.taskDao().insert(sampleTask("task-1"))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun newLedger() = RoomAuditLedger(db.auditLedgerDao(), db.taskEventDao(), clock = { now++ })

    private fun sampleTask(id: String) = TaskEntity(
        taskId = id,
        profile = "single_branch",
        title = "T",
        repositoryId = null,
        repositorySlug = "o/r",
        baseSha = "a".repeat(40),
        phase = "ACTIVE",
        archived = false,
        createdAtMillis = 1L,
        updatedAtMillis = 1L,
    )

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
        assertNull(entries[0].prevHash)
        assertEquals(entries[0].hash, entries[1].prevHash)
        assertTrue(ledger.verify("task-1").intact)
    }

    @Test
    fun entriesSurviveANewLedgerInstanceOnTheSameDatabase() = runBlocking {
        ledger.record("task-1", LedgerCategory.SYSTEM, "a", "one")

        val reopened = newLedger()
        reopened.record("task-1", LedgerCategory.SYSTEM, "b", "two")

        val entries = reopened.entries("task-1")
        assertEquals(2, entries.size)
        assertEquals(entries[0].hash, entries[1].prevHash)
    }

    @Test
    fun deletingTheTaskKeepsItsLedger() = runBlocking {
        ledger.record("task-1", LedgerCategory.LIFECYCLE, "task_opened", "Task opened")
        ledger.record("task-1", LedgerCategory.STATE_CHANGE, "status_changed", "Draft -> Provisioned")

        db.taskDao().deleteById("task-1")

        val entries = ledger.entries("task-1")
        assertEquals(2, entries.size)
        assertTrue(ledger.verify("task-1").intact)
    }

    @Test
    fun aSubjectThatIsNotATaskCanHaveEntries() = runBlocking {
        assertTrue(ledger.record("draft-9", LedgerCategory.USER_ACTION, "wizard_step", "Step 2", actor = AuditEntry.ACTOR_USER))

        assertEquals(1, ledger.entries("draft-9").size)
    }

    @Test
    fun theTableRefusesUpdateAndDelete() = runBlocking {
        ledger.record("task-1", LedgerCategory.SYSTEM, "a", "one")
        val raw = db.openHelper.writableDatabase

        val update = assertThrows(SQLiteException::class.java) {
            raw.execSQL("UPDATE audit_ledger SET summary = 'changed'")
        }
        val delete = assertThrows(SQLiteException::class.java) {
            raw.execSQL("DELETE FROM audit_ledger")
        }

        assertTrue(update.message.orEmpty().contains("append-only"))
        assertTrue(delete.message.orEmpty().contains("append-only"))
        assertEquals("one", ledger.entries("task-1").single().summary)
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
        assertEquals(listOf(1L, 2L), entries.map { it.sequence })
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
    fun aForgedRowIsFoundByVerify() = runBlocking {
        ledger.record("task-1", LedgerCategory.SYSTEM, "a", "one")
        db.auditLedgerDao().insert(
            AuditLedgerEntity(
                subjectId = "task-1",
                recordedAtMillis = 5_000L,
                category = "system",
                event = "forged",
                actor = "system",
                summary = "not from the ledger",
                detail = null,
                prevHash = null,
                hash = "deadbeef",
            ),
        )

        val check = ledger.verify("task-1")

        assertFalse(check.intact)
        assertEquals(ledger.entries("task-1").last().sequence, check.brokenAtSequence)
    }

    @Test
    fun migrationCopiesProofOfConceptRowsAndInstallsTheTriggers() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "ledger-migration-2-to-3.db"
        context.deleteDatabase(name)

        // Make a real v3 file, then turn it back into a v2 shape holding one proof-of-concept row.
        val first = Room.databaseBuilder(context, BuildBranchDatabase::class.java, name)
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2, BuildBranchDatabase.MIGRATION_2_3)
            .addCallback(BuildBranchDatabase.LEDGER_TRIGGERS_CALLBACK)
            .allowMainThreadQueries()
            .build()
        first.taskDao().insert(sampleTask("task-old"))
        val raw = first.openHelper.writableDatabase
        raw.execSQL("DROP TRIGGER IF EXISTS audit_ledger_no_update")
        raw.execSQL("DROP TRIGGER IF EXISTS audit_ledger_no_delete")
        raw.execSQL("DROP TABLE audit_ledger")
        val hash = entryHash(null, "task-old", 700L, LedgerCategory.LIFECYCLE, "task_opened", "system", "Task opened", null)
        raw.execSQL(
            "INSERT INTO task_events (task_id, kind, payload_json, recorded_at_millis) VALUES (?, 'ledger', ?, 700)",
            arrayOf<Any?>(
                "task-old",
                """{"v":"1","category":"lifecycle","event":"task_opened","actor":"system","summary":"Task opened","detail":null,"prev_hash":null,"hash":"$hash"}""",
            ),
        )
        raw.version = 2
        first.close()

        val migrated = Room.databaseBuilder(context, BuildBranchDatabase::class.java, name)
            .addMigrations(BuildBranchDatabase.MIGRATION_1_2, BuildBranchDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        try {
            val copied = RoomAuditLedger(migrated.auditLedgerDao(), migrated.taskEventDao()).entries("task-old")

            assertEquals(1, copied.size)
            assertEquals("Task opened", copied.single().summary)
            assertEquals(hash, copied.single().hash)
            assertTrue(RoomAuditLedger(migrated.auditLedgerDao()).verify("task-old").intact)
            assertThrows(SQLiteException::class.java) {
                migrated.openHelper.writableDatabase.execSQL("DELETE FROM audit_ledger")
            }
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun aTaskWithoutAnyRowsHasAnEmptyIntactLedger() = runBlocking {
        assertTrue(ledger.entries("task-1").isEmpty())
        assertTrue(ledger.verify("task-1").intact)
    }
}
