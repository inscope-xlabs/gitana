package com.inscopexlabs.gitana.gitbridge.storage.request

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.core.ports.InMemoryRequestStore
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorageException
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorePort
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * One behaviour for both [RequestStorePort] implementations (B11, Standard 2, Stage 5): every case
 * runs against the process-memory store and against Room.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RequestStoreContractB11Test {

    private val error = BridgeError(
        code = ErrorCode.OUTCOME_UNKNOWN,
        category = ErrorCategory.entries.first(),
        httpStatus = 502,
        retryable = false,
        executionState = ExecutionState.OUTCOME_UNKNOWN,
        message = "lost acknowledgement",
    )

    private fun record(id: String, state: RequestState, error: BridgeError? = null) = RequestRecord(
        requestId = id,
        fingerprint = "fp-$id",
        state = state,
        operation = "write_file",
        repo = "example-org/sandbox",
        targetPath = "docs/note.md",
        branch = "feature/b11",
        owner = "owner-1",
        createdAtMillis = 10L,
        updatedAtMillis = 20L,
        terminalError = error,
    )

    private fun forEachStore(block: suspend TestScope.(RequestStorePort) -> Unit) =
        runTest(UnconfinedTestDispatcher()) {
            block(InMemoryRequestStore())

            val context = ApplicationProvider.getApplicationContext<Context>()
            val database = BridgeDatabase.open(context, "b11_contract_${System.nanoTime()}.db")
            try {
                block(RoomRequestStore(database, UnconfinedTestDispatcher(testScheduler)))
            } finally {
                database.close()
            }
        }

    private suspend fun assertStorageFailure(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected RequestStorageException")
        } catch (_: RequestStorageException) {
            // Expected
        }
    }

    @Test
    fun `every field of a record round trips, including its error`() = forEachStore { store ->
        val original = record("full", RequestState.MANUAL_REVIEW, error)
        assertTrue(store.insert(original))
        assertEquals(original, store.find("full"))
        assertNull(store.find("absent"))
    }

    @Test
    fun `an error without an HTTP status round trips`() = forEachStore { store ->
        val local = error.copy(httpStatus = null)
        store.insert(record("no-status", RequestState.FAILED, local))
        assertEquals(local, store.find("no-status")?.terminalError)
    }

    @Test
    fun `duplicate and blank identifiers are refused`() = forEachStore { store ->
        assertTrue(store.insert(record("one", RequestState.RECEIVED)))
        assertFalse(store.insert(record("one", RequestState.SUCCEEDED)))
        assertEquals(RequestState.RECEIVED, store.find("one")?.state)
        assertStorageFailure { store.insert(record(" ", RequestState.RECEIVED)) }
    }

    @Test
    fun `resolving a record without an error clears the earlier one`() = forEachStore { store ->
        store.insert(record("resolved", RequestState.MANUAL_REVIEW, error))

        assertTrue(
            store.compareAndSetState("resolved", RequestState.MANUAL_REVIEW, RequestState.SUCCEEDED, 30L, 30L),
        )

        val resolved = store.find("resolved")!!
        assertEquals(RequestState.SUCCEEDED, resolved.state)
        assertNull(resolved.terminalError)
        assertEquals(30L, resolved.completedAtMillis)
    }

    @Test
    fun `owner cancellation returns and persists records without an error`() = forEachStore { store ->
        store.insert(record("review", RequestState.MANUAL_REVIEW, error))

        val cancelled = store.cancelOwnedInStates("owner-1", setOf(RequestState.MANUAL_REVIEW), 40L)

        assertNull(cancelled.single().terminalError)
        assertEquals(cancelled.single(), store.find("review"))
    }

    @Test
    fun `updateState keeps the recorded error and refuses illegal edges`() = forEachStore { store ->
        store.insert(record("update", RequestState.OUTCOME_UNKNOWN, error))

        store.updateState("update", RequestState.RECONCILING, 50L)
        assertEquals(error, store.find("update")?.terminalError)

        assertStorageFailure { store.updateState("update", RequestState.RECEIVED, 60L) }
        assertEquals(RequestState.RECONCILING, store.find("update")?.state)
        store.updateState("absent", RequestState.RECEIVED, 60L)
        assertNull(store.find("absent"))
    }
}
