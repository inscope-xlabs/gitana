package com.inscopexlabs.gitana.gitbridge.storage.request

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorageException
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RoomRequestStoreTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `request metadata survives database close and reopen`() = runBlocking<Unit> {
        val dbName = "b11_roundtrip_${System.nanoTime()}.db"
        val initial = RequestRecord(
            requestId = "req-1",
            fingerprint = "fp-123",
            state = RequestState.RECEIVED,
            operation = "write_file",
            repo = "example-org/sandbox",
            targetPath = "docs/readme.md",
            branch = "feature/test",
            owner = "session-1",
            createdAtMillis = 1_000L,
            updatedAtMillis = 1_000L,
        )

        val db1 = BridgeDatabase.open(context(), dbName)
        try {
            val store1 = RoomRequestStore(db1)
            assertTrue(store1.insert(initial))
            assertTrue(
                store1.compareAndSetState(
                    requestId = "req-1",
                    expectedState = RequestState.RECEIVED,
                    nextState = RequestState.AUTHORIZED,
                    atMillis = 1_500L,
                ),
            )
            assertTrue(
                store1.compareAndSetState(
                    requestId = "req-1",
                    expectedState = RequestState.AUTHORIZED,
                    nextState = RequestState.EXECUTING,
                    atMillis = 2_000L,
                ),
            )
            val err = BridgeError(
                code = ErrorCode.OUTCOME_UNKNOWN,
                category = ErrorCategory.TRANSPORT,
                httpStatus = 504,
                retryable = false,
                executionState = ExecutionState.OUTCOME_UNKNOWN,
                message = "Upstream timed out before ACK",
            )
            assertTrue(
                store1.compareAndSetState(
                    requestId = "req-1",
                    expectedState = RequestState.EXECUTING,
                    nextState = RequestState.OUTCOME_UNKNOWN,
                    atMillis = 2_500L,
                    completedAtMillis = null,
                    terminalError = err,
                ),
            )
        } finally {
            db1.close()
        }

        val db2 = BridgeDatabase.open(context(), dbName)
        try {
            val store2 = RoomRequestStore(db2)
            val loaded = store2.find("req-1")
            assertNotNull(loaded)
            assertEquals("fp-123", loaded!!.fingerprint)
            assertEquals(RequestState.OUTCOME_UNKNOWN, loaded.state)
            assertEquals("write_file", loaded.operation)
            assertEquals("example-org/sandbox", loaded.repo)
            assertEquals("docs/readme.md", loaded.targetPath)
            assertEquals("feature/test", loaded.branch)
            assertEquals("session-1", loaded.owner)
            assertEquals(1_000L, loaded.createdAtMillis)
            assertEquals(2_500L, loaded.updatedAtMillis)
            assertNull(loaded.completedAtMillis)
            assertEquals(ErrorCode.OUTCOME_UNKNOWN, loaded.terminalError?.code)
            assertEquals("Upstream timed out before ACK", loaded.terminalError?.message)
        } finally {
            db2.close()
        }
    }

    @Test
    fun `duplicate insert and stale or illegal compareAndSetState are rejected`() = runBlocking<Unit> {
        val db = BridgeDatabase.open(context(), "b11_cas_${System.nanoTime()}.db")
        try {
            val store = RoomRequestStore(db)
            val first = RequestRecord(
                requestId = "req-dup",
                fingerprint = "fp-a",
                state = RequestState.RECEIVED,
                operation = "create_branch",
                repo = "example-org/sandbox",
                branch = "topic",
                owner = "owner-a",
                createdAtMillis = 100L,
                updatedAtMillis = 100L,
            )
            assertTrue(store.insert(first))

            val duplicate = first.copy(fingerprint = "fp-other", state = RequestState.REJECTED)
            assertFalse(store.insert(duplicate))
            assertEquals("fp-a", store.find("req-dup")?.fingerprint)
            assertEquals(RequestState.RECEIVED, store.find("req-dup")?.state)

            // Illegal transition RECEIVED -> SUCCEEDED is rejected.
            assertFalse(
                store.compareAndSetState(
                    requestId = "req-dup",
                    expectedState = RequestState.RECEIVED,
                    nextState = RequestState.SUCCEEDED,
                    atMillis = 200L,
                ),
            )
            // Stale expectedState is rejected.
            assertFalse(
                store.compareAndSetState(
                    requestId = "req-dup",
                    expectedState = RequestState.EXECUTING,
                    nextState = RequestState.FAILED,
                    atMillis = 200L,
                ),
            )
            // Legal transition succeeds and blocks replay of old expectedState.
            assertTrue(
                store.compareAndSetState(
                    requestId = "req-dup",
                    expectedState = RequestState.RECEIVED,
                    nextState = RequestState.AUTHORIZED,
                    atMillis = 200L,
                ),
            )
            assertFalse(
                store.compareAndSetState(
                    requestId = "req-dup",
                    expectedState = RequestState.RECEIVED,
                    nextState = RequestState.REJECTED,
                    atMillis = 300L,
                ),
            )
            assertEquals(RequestState.AUTHORIZED, store.find("req-dup")?.state)
        } finally {
            db.close()
        }
    }

    @Test
    fun `retention pruning removes expired terminal records while keeping active and unreconciled records`() = runBlocking<Unit> {
        val db = BridgeDatabase.open(context(), "b11_prune_${System.nanoTime()}.db")
        try {
            val store = RoomRequestStore(db)
            val oldCutoff = 1_000L

            // Eligible expired terminal states (updatedAtMillis <= 1_000L)
            listOf(
                RequestState.SUCCEEDED,
                RequestState.FAILED,
                RequestState.EXPIRED,
                RequestState.REJECTED,
                RequestState.CANCELLED,
            ).forEachIndexed { idx, state ->
                store.insert(
                    RequestRecord(
                        requestId = "old-term-$idx",
                        state = state,
                        createdAtMillis = 100L,
                        updatedAtMillis = 900L,
                        completedAtMillis = 900L,
                    ),
                )
            }

            // Recent terminal record (must survive)
            store.insert(
                RequestRecord(
                    requestId = "fresh-term",
                    state = RequestState.SUCCEEDED,
                    createdAtMillis = 1_000L,
                    updatedAtMillis = 1_500L,
                    completedAtMillis = 1_500L,
                ),
            )

            // Active & unreconciled states older than cutoff (must NEVER be pruned)
            val protectedStates = listOf(
                RequestState.RECEIVED,
                RequestState.AUTHORIZED,
                RequestState.AWAITING_APPROVAL,
                RequestState.EXECUTING,
                RequestState.OUTCOME_UNKNOWN,
                RequestState.RECONCILING,
                RequestState.MANUAL_REVIEW,
            )
            protectedStates.forEachIndexed { idx, state ->
                store.insert(
                    RequestRecord(
                        requestId = "protected-$idx",
                        state = state,
                        createdAtMillis = 50L,
                        updatedAtMillis = 100L,
                    ),
                )
            }

            val deletedCount = store.pruneExpiredTerminalRecords(olderThanMillis = oldCutoff)
            assertEquals(5, deletedCount)

            for (idx in 0 until 5) {
                assertNull(store.find("old-term-$idx"))
            }
            assertNotNull(store.find("fresh-term"))
            for (idx in protectedStates.indices) {
                assertNotNull("Expected protected state ${protectedStates[idx]} to survive pruning", store.find("protected-$idx"))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `corrupt database row and closed storage fail closed with RequestStorageException`() = runBlocking<Unit> {
        val dbName = "b11_corrupt_${System.nanoTime()}.db"
        val db = BridgeDatabase.open(context(), dbName)
        val store = RoomRequestStore(db)
        store.insert(
            RequestRecord(
                requestId = "req-corrupt",
                state = RequestState.RECEIVED,
                createdAtMillis = 100L,
                updatedAtMillis = 100L,
            ),
        )
        // Corrupt the stored enum state directly via SQLite.
        db.openHelper.writableDatabase.execSQL(
            "UPDATE request_records SET state = 'CORRUPTED_STATE' WHERE requestId = 'req-corrupt'",
        )

        try {
            store.find("req-corrupt")
            fail("Expected corrupt state row to fail closed")
        } catch (expected: RequestStorageException) {
            assertTrue(expected.message!!.contains("Corrupt"))
        }

        try {
            store.compareAndSetState(
                requestId = "req-corrupt",
                expectedState = RequestState.RECEIVED,
                nextState = RequestState.AUTHORIZED,
                atMillis = 200L,
            )
            fail("Expected CAS on corrupt row to fail closed")
        } catch (_: RequestStorageException) {
            // Expected
        }

        db.close()
        try {
            store.find("req-corrupt")
            fail("Expected closed database to fail closed")
        } catch (_: RequestStorageException) {
            // Expected
        }
    }

    @Test
    fun `schema contains only approved metadata columns and excludes tool bodies or credentials`() = runBlocking<Unit> {
        val dbName = "b11_minimization_${System.nanoTime()}.db"
        val db = BridgeDatabase.open(context(), dbName)
        try {
            val columns = mutableSetOf<String>()
            db.openHelper.readableDatabase.query("PRAGMA table_info(request_records)").use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    columns += cursor.getString(nameCol)
                }
            }
            assertEquals(
                setOf(
                    "requestId",
                    "fingerprint",
                    "state",
                    "operation",
                    "repo",
                    "targetPath",
                    "branch",
                    "owner",
                    "createdAtMillis",
                    "updatedAtMillis",
                    "completedAtMillis",
                    "terminalErrorCode",
                    "terminalErrorCategory",
                    "terminalErrorHttpStatus",
                    "terminalErrorRetryable",
                    "terminalErrorExecutionState",
                    "terminalErrorMessage",
                ),
                columns,
            )

            val store = RoomRequestStore(db)
            store.insert(
                RequestRecord(
                    requestId = "req-min",
                    fingerprint = "fp-min",
                    state = RequestState.SUCCEEDED,
                    operation = "write_file",
                    repo = "example-org/sandbox",
                    targetPath = "src/Main.kt",
                    branch = "main",
                    owner = "owner-1",
                    createdAtMillis = 10L,
                    updatedAtMillis = 20L,
                    completedAtMillis = 20L,
                ),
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

    @Test
    fun `cancelOwnedInStates cancels only matching non-terminal records and preserves others`() = runBlocking<Unit> {
        val dbName = "b11_cancel_owned_${System.nanoTime()}.db"
        val db = BridgeDatabase.open(context(), dbName)
        try {
            val store = RoomRequestStore(db)
            val now = 5_000L
            val ownedActive = listOf(
                RequestState.RECEIVED,
                RequestState.AUTHORIZED,
                RequestState.AWAITING_APPROVAL,
            )
            for ((idx, state) in ownedActive.withIndex()) {
                assertTrue(
                    store.insert(
                        RequestRecord(
                            requestId = "owned-$idx",
                            state = state,
                            owner = "session-A",
                            createdAtMillis = now,
                            updatedAtMillis = now,
                        ),
                    ),
                )
            }
            // Different owner — must not be cancelled
            assertTrue(
                store.insert(
                    RequestRecord(
                        requestId = "other-owner",
                        state = RequestState.RECEIVED,
                        owner = "session-B",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                ),
            )
            // Already terminal — must not be cancelled
            assertTrue(
                store.insert(
                    RequestRecord(
                        requestId = "already-terminal",
                        state = RequestState.SUCCEEDED,
                        owner = "session-A",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                        completedAtMillis = now,
                    ),
                ),
            )
            // EXECUTING cannot transition to CANCELLED per lifecycle
            assertTrue(
                store.insert(
                    RequestRecord(
                        requestId = "executing",
                        state = RequestState.EXECUTING,
                        owner = "session-A",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                ),
            )

            val cancelled = store.cancelOwnedInStates(
                owner = "session-A",
                states = setOf(
                    RequestState.RECEIVED,
                    RequestState.AUTHORIZED,
                    RequestState.AWAITING_APPROVAL,
                    RequestState.EXECUTING,
                    RequestState.SUCCEEDED,
                ),
                atMillis = now + 100L,
            )

            assertEquals(3, cancelled.size)
            assertEquals(
                setOf("owned-0", "owned-1", "owned-2"),
                cancelled.map { it.requestId }.toSet(),
            )
            for (record in cancelled) {
                assertEquals(RequestState.CANCELLED, record.state)
                assertEquals(now + 100L, record.updatedAtMillis)
                assertEquals(now + 100L, record.completedAtMillis)
                assertNull(record.terminalError)
            }

            assertEquals(RequestState.CANCELLED, store.find("owned-0")!!.state)
            assertEquals(RequestState.CANCELLED, store.find("owned-1")!!.state)
            assertEquals(RequestState.CANCELLED, store.find("owned-2")!!.state)
            assertEquals(RequestState.RECEIVED, store.find("other-owner")!!.state)
            assertEquals(RequestState.SUCCEEDED, store.find("already-terminal")!!.state)
            assertEquals(RequestState.EXECUTING, store.find("executing")!!.state)
        } finally {
            db.close()
        }
    }

    @Test
    fun `cancelOwnedInStates is no-op for blank owner or empty state set`() = runBlocking<Unit> {
        val dbName = "b11_cancel_noop_${System.nanoTime()}.db"
        val db = BridgeDatabase.open(context(), dbName)
        try {
            val store = RoomRequestStore(db)
            assertTrue(
                store.insert(
                    RequestRecord(
                        requestId = "req-noop",
                        state = RequestState.RECEIVED,
                        owner = "session-A",
                        createdAtMillis = 1L,
                        updatedAtMillis = 1L,
                    ),
                ),
            )
            assertTrue(store.cancelOwnedInStates("", setOf(RequestState.RECEIVED), 2L).isEmpty())
            assertTrue(store.cancelOwnedInStates("session-A", emptySet(), 2L).isEmpty())
            assertEquals(RequestState.RECEIVED, store.find("req-noop")!!.state)
        } finally {
            db.close()
        }
    }
}
