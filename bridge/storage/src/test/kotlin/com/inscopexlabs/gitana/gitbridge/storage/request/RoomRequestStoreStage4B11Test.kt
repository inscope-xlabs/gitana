package com.inscopexlabs.gitana.gitbridge.storage.request

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestStorageException
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/** Standard 2 evidence for [RoomRequestStore]: dispatcher confinement, cancellation, failure mapping. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RoomRequestStoreStage4B11Test {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun record(id: String) =
        RequestRecord(requestId = id, state = RequestState.RECEIVED, createdAtMillis = 1L)

    @Test
    fun `queries run on the injected dispatcher and need no main thread permission`() = runBlocking<Unit> {
        // Built without allowMainThreadQueries(): Room throws if a query reaches the main thread.
        val database = Room.databaseBuilder(context(), BridgeDatabase::class.java, "b11_io_${System.nanoTime()}.db")
            .build()
        val executor = Executors.newSingleThreadExecutor()
        val io = executor.asCoroutineDispatcher()
        val dispatches = AtomicInteger()
        val counting = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatches.incrementAndGet()
                io.dispatch(context, block)
            }
        }
        try {
            val store = RoomRequestStore(database, counting)
            assertTrue(store.insert(record("off-main")))
            assertEquals(RequestState.RECEIVED, store.find("off-main")?.state)
            assertTrue(dispatches.get() >= 2)
        } finally {
            database.close()
            io.close()
        }
    }

    @Test
    fun `a write already started commits and reports success to a cancelled caller`() = runTest {
        val database = BridgeDatabase.open(context(), "b11_cancel_${System.nanoTime()}.db")
        try {
            val store = RoomRequestStore(database, StandardTestDispatcher(testScheduler))
            var inserted: Boolean? = null
            var continued = false
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                inserted = store.insert(record("in-flight"))
                yield()
                continued = true
            }

            job.cancel()
            advanceUntilIdle()

            assertEquals(true, inserted)
            assertFalse(continued)
            assertEquals(RequestState.RECEIVED, store.find("in-flight")?.state)
        } finally {
            database.close()
        }
    }

    @Test
    fun `a corrupt stored error fails closed`() = runTest(UnconfinedTestDispatcher()) {
        val database = BridgeDatabase.open(context(), "b11_bad_error_${System.nanoTime()}.db")
        try {
            val store = RoomRequestStore(database, UnconfinedTestDispatcher(testScheduler))
            store.insert(record("bad-error"))
            database.openHelper.writableDatabase.execSQL(
                "UPDATE request_records SET terminalErrorCode = 'NOT_A_CODE' WHERE requestId = 'bad-error'",
            )
            try {
                store.find("bad-error")
                fail("Expected a corrupt error column to fail closed")
            } catch (expected: RequestStorageException) {
                assertTrue(expected.message!!.contains("Corrupt"))
            }
        } finally {
            database.close()
        }
    }
}
