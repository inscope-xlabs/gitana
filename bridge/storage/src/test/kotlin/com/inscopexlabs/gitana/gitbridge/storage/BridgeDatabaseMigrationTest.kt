package com.inscopexlabs.gitana.gitbridge.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.storage.request.RoomRequestStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class BridgeDatabaseMigrationTest {

    @Test
    fun `migration from v1 to v2 preserves existing request records and adds index and metadata columns`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "b11_mig_1_2_${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { v1Db ->
            v1Db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS request_records (
                    requestId TEXT NOT NULL PRIMARY KEY,
                    fingerprint TEXT NOT NULL,
                    state TEXT NOT NULL,
                    operation TEXT,
                    repo TEXT,
                    targetPath TEXT,
                    createdAtMillis INTEGER NOT NULL,
                    updatedAtMillis INTEGER NOT NULL,
                    completedAtMillis INTEGER
                )
                """.trimIndent(),
            )
            v1Db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS audit_events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    timestampMillis INTEGER NOT NULL,
                    requestId TEXT NOT NULL,
                    principalId TEXT NOT NULL,
                    transport TEXT NOT NULL,
                    repo TEXT,
                    operation TEXT,
                    branch TEXT,
                    path TEXT,
                    decision TEXT NOT NULL,
                    outcome TEXT NOT NULL,
                    upstreamStatusCategory TEXT,
                    commitSha TEXT,
                    pullRequestNumber INTEGER
                )
                """.trimIndent(),
            )
            v1Db.execSQL("CREATE INDEX IF NOT EXISTS index_audit_events_timestampMillis ON audit_events (timestampMillis)")
            v1Db.execSQL("CREATE INDEX IF NOT EXISTS index_audit_events_requestId ON audit_events (requestId)")
            v1Db.execSQL(
                """
                INSERT INTO request_records
                    (requestId, fingerprint, state, operation, repo, targetPath, createdAtMillis, updatedAtMillis, completedAtMillis)
                VALUES
                    ('legacy-req-1', 'legacy-fp', 'OUTCOME_UNKNOWN', 'write_file', 'example-org/sandbox', 'README.md', 5000, 6000, NULL)
                """.trimIndent(),
            )
            v1Db.execSQL("PRAGMA user_version = 1")
        }

        val migratedDb = BridgeDatabase.open(context, dbName)
        try {
            val store = RoomRequestStore(migratedDb)
            val record = store.find("legacy-req-1")
            assertNotNull(record)
            assertEquals("legacy-fp", record!!.fingerprint)
            assertEquals(RequestState.OUTCOME_UNKNOWN, record.state)
            assertEquals("write_file", record.operation)
            assertEquals("example-org/sandbox", record.repo)
            assertEquals("README.md", record.targetPath)
            assertEquals(5000L, record.createdAtMillis)
            assertEquals(6000L, record.updatedAtMillis)

            val indices = mutableListOf<String>()
            migratedDb.openHelper.readableDatabase.query("PRAGMA index_list(request_records)").use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    indices += cursor.getString(nameCol)
                }
            }
            assertTrue(indices.contains("index_request_records_state_updatedAtMillis"))
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun `unrecognized schema version fails closed without destructive fallback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "b11_mig_fail_${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { badDb ->
            badDb.execSQL("CREATE TABLE dummy (id INTEGER PRIMARY KEY)")
            badDb.execSQL("PRAGMA user_version = 99")
        }

        val opened = BridgeDatabase.open(context, dbName)
        try {
            opened.openHelper.writableDatabase
            fail("Expected unrecognized schema version 99 to fail closed without destructive wipe")
        } catch (_: IllegalStateException) {
            // Expected fail-closed behavior when fallbackToDestructiveMigration is disabled.
        } finally {
            runCatching { opened.close() }
        }
    }
}
