package com.inscopexlabs.gitana.gitbridge.storage.audit

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Standard 1 - Stage 3 evidence for the Room audit sink (`RTB-07`, `RTB-56`, `RTB-D26`).
 *
 * The sink is the only place an audit row is written, so these tests pin the metadata-only
 * guarantee (no content, token or body), the retention and clear behaviour, and the fail-closed
 * handling of a storage error or a corrupt row.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RoomAuditSinkTest {

    private class FixedClock(var now: Long = 1_700_000_000_000L) : ClockPort {
        override fun nowMillis(): Long = now
    }

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun auditEvent(
        requestId: String = "req-audit-0001",
        timestampMillis: Long = 1_699_999_000_000L,
        principalId: String = "operator-1",
        transport: TransportKind = TransportKind.LOCALHOST,
        repo: String? = "example-org/sandbox",
        operation: String? = "write_file",
        branch: String? = "agent/task-1",
        path: String? = "tasks/task-1/hello.md",
        decision: String = "approved",
        outcome: String = "SUCCEEDED",
        upstreamStatusCategory: String? = null,
        commitSha: String? = null,
        pullRequestNumber: Int? = null,
    ): AuditEvent = AuditEvent(
        timestampMillis = timestampMillis,
        requestId = requestId,
        principalId = principalId,
        transport = transport,
        repo = repo,
        operation = operation,
        branch = branch,
        path = path,
        decision = decision,
        outcome = outcome,
        upstreamStatusCategory = upstreamStatusCategory,
        commitSha = commitSha,
        pullRequestNumber = pullRequestNumber,
    )

    @Test
    fun `audit event survives database close and reopen`() = runBlocking<Unit> {
        val dbName = "f4_audit_roundtrip_${System.nanoTime()}.db"
        val clock = FixedClock()

        val db1 = BridgeDatabase.open(context(), dbName)
        try {
            RoomAuditSink(db1.auditDao(), clock).record(auditEvent())
        } finally {
            db1.close()
        }

        val db2 = BridgeDatabase.open(context(), dbName)
        try {
            val events = RoomAuditSink(db2.auditDao(), clock).listRecent()
            assertEquals(1, events.size)
            val event = events.first()
            assertEquals("req-audit-0001", event.requestId)
            assertEquals("operator-1", event.principalId)
            assertEquals(TransportKind.LOCALHOST, event.transport)
            assertEquals("example-org/sandbox", event.repo)
            assertEquals("write_file", event.operation)
            assertEquals("agent/task-1", event.branch)
            assertEquals("tasks/task-1/hello.md", event.path)
            assertEquals("approved", event.decision)
            assertEquals("SUCCEEDED", event.outcome)
            assertEquals(1_699_999_000_000L, event.timestampMillis)
        } finally {
            db2.close()
        }
    }

    @Test
    fun `metadata beyond the contract bound is rejected and never persisted`() = runBlocking<Unit> {
        val dbName = "f4_audit_bounds_${System.nanoTime()}.db"
        val db = BridgeDatabase.open(context(), dbName)
        try {
            val sink = RoomAuditSink(db.auditDao(), FixedClock())

            try {
                sink.record(auditEvent(decision = "d".repeat(65)))
                fail("Expected an over-long decision to be rejected")
            } catch (expected: AuditStorageException) {
                assertTrue(expected.message!!.contains("decision"))
            }

            try {
                sink.record(auditEvent(requestId = "req-audit-0002", principalId = "p".repeat(129)))
                fail("Expected an over-long principal id to be rejected")
            } catch (expected: AuditStorageException) {
                assertTrue(expected.message!!.contains("principal_id"))
            }

            try {
                sink.record(auditEvent(requestId = "req-audit-0003", outcome = "o".repeat(65)))
                fail("Expected an over-long outcome to be rejected")
            } catch (expected: AuditStorageException) {
                assertTrue(expected.message!!.contains("outcome"))
            }

            try {
                sink.record(auditEvent(requestId = "req-audit-0004", commitSha = "deadbeef"))
                fail("Expected a malformed commit sha to be rejected")
            } catch (expected: AuditStorageException) {
                assertTrue(expected.message!!.contains("commit_sha"))
            }

            try {
                sink.record(auditEvent(requestId = "req-audit-0005", repo = "not a repository"))
                fail("Expected a malformed repository name to be rejected")
            } catch (expected: AuditStorageException) {
                assertTrue(expected.message!!.contains("repo"))
            }

            try {
                sink.record(auditEvent(requestId = "req-audit-0006", path = "tasks/task-1/\u0007bell.md"))
                fail("Expected a control character in a path to be rejected")
            } catch (expected: AuditStorageException) {
                assertTrue(expected.message!!.contains("path"))
            }

            try {
                sink.record(auditEvent(requestId = "req-audit-0007", decision = ""))
                fail("Expected a blank decision to be rejected")
            } catch (expected: AuditStorageException) {
                assertTrue(expected.message!!.contains("decision"))
            }

            assertTrue(sink.listRecent().isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun `retention pruning removes only rows older than the window`() = runBlocking<Unit> {
        val dbName = "f4_audit_retention_${System.nanoTime()}.db"
        val clock = FixedClock()
        val day = 24L * 60L * 60L * 1000L
        val db = BridgeDatabase.open(context(), dbName)
        try {
            val sink = RoomAuditSink(db.auditDao(), clock)
            sink.record(auditEvent(requestId = "req-audit-old", timestampMillis = clock.now - 40L * day))
            sink.record(auditEvent(requestId = "req-audit-new", timestampMillis = clock.now - 2L * day))

            assertEquals(1, sink.pruneExpired())

            val remaining = sink.listRecent()
            assertEquals(1, remaining.size)
            assertEquals("req-audit-new", remaining.first().requestId)
        } finally {
            db.close()
        }
    }

    @Test
    fun `clear removes every audit row`() = runBlocking<Unit> {
        val dbName = "f4_audit_clear_${System.nanoTime()}.db"
        val db = BridgeDatabase.open(context(), dbName)
        try {
            val sink = RoomAuditSink(db.auditDao(), FixedClock())
            sink.record(auditEvent(requestId = "req-audit-1", timestampMillis = 100L))
            sink.record(auditEvent(requestId = "req-audit-2", timestampMillis = 200L))
            sink.record(auditEvent(requestId = "req-audit-3", timestampMillis = 300L))

            assertEquals(3, sink.listRecent().size)
            assertEquals(3, sink.clearAll())
            assertTrue(sink.listRecent().isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun `listing is bounded and returns the newest rows first`() = runBlocking<Unit> {
        val dbName = "f4_audit_listing_${System.nanoTime()}.db"
        val db = BridgeDatabase.open(context(), dbName)
        try {
            val sink = RoomAuditSink(db.auditDao(), FixedClock())
            sink.record(auditEvent(requestId = "req-audit-1", timestampMillis = 100L))
            sink.record(auditEvent(requestId = "req-audit-2", timestampMillis = 300L))
            sink.record(auditEvent(requestId = "req-audit-3", timestampMillis = 200L))

            val recent = sink.listRecent(limit = 2)
            assertEquals(2, recent.size)
            assertEquals("req-audit-2", recent[0].requestId)
            assertEquals("req-audit-3", recent[1].requestId)

            try {
                sink.listRecent(limit = 0)
                fail("Expected a non-positive listing limit to be refused")
            } catch (expected: AuditStorageException) {
                assertTrue(expected.message!!.contains("limit"))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `corrupt transport value fails closed`() = runBlocking<Unit> {
        val dbName = "f4_audit_corrupt_${System.nanoTime()}.db"
        val db = BridgeDatabase.open(context(), dbName)
        try {
            val sink = RoomAuditSink(db.auditDao(), FixedClock())
            sink.record(auditEvent())
            db.openHelper.writableDatabase.execSQL(
                "UPDATE audit_events SET transport = 'GHOST'",
            )

            try {
                sink.listRecent()
                fail("Expected a corrupt transport value to fail closed")
            } catch (expected: AuditStorageException) {
                assertTrue(expected.message!!.contains("transport"))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `closed database fails closed instead of crashing`() = runBlocking<Unit> {
        val dbName = "f4_audit_closed_${System.nanoTime()}.db"
        val db = BridgeDatabase.open(context(), dbName)
        val sink = RoomAuditSink(db.auditDao(), FixedClock())
        db.close()

        try {
            sink.record(auditEvent())
            fail("Expected writing to a closed database to fail closed")
        } catch (expected: AuditStorageException) {
            assertTrue(expected.message!!.contains("Audit storage write failed"))
        }

        try {
            sink.listRecent()
            fail("Expected reading from a closed database to fail closed")
        } catch (expected: AuditStorageException) {
            assertTrue(expected.message!!.contains("Audit storage read failed"))
        }
    }

    @Test
    fun `audit table holds only approved metadata columns and no credentials`() = runBlocking<Unit> {
        val dbName = "f4_audit_minimization_${System.nanoTime()}.db"
        val db = BridgeDatabase.open(context(), dbName)
        try {
            RoomAuditSink(db.auditDao(), FixedClock()).record(auditEvent())

            val columns = mutableSetOf<String>()
            db.openHelper.readableDatabase.query("PRAGMA table_info(audit_events)").use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    columns += cursor.getString(nameCol)
                }
            }
            assertEquals(
                setOf(
                    "id",
                    "timestampMillis",
                    "requestId",
                    "principalId",
                    "transport",
                    "repo",
                    "operation",
                    "branch",
                    "path",
                    "decision",
                    "outcome",
                    "upstreamStatusCategory",
                    "commitSha",
                    "pullRequestNumber",
                ),
                columns,
            )
        } finally {
            db.close()
        }

        val dbFile: File = context().getDatabasePath(dbName)
        val rawBytesText = dbFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(rawBytesText.contains("ghp_"))
        assertFalse(rawBytesText.contains("fileContent"))
        assertFalse(rawBytesText.contains("responseBody"))
    }
}
