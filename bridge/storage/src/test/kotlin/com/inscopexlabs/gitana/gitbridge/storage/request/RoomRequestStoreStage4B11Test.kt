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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

/** Standard 2 evidence for [RoomRequestStore]: dispatcher confinement, cancellation, failure mapping. */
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
    fun `a write already started commits and reports success to a cancelled caller`() = runBlocking<Unit> {
        val database = BridgeDatabase.open(context(), "b11_cancel_${System.nanoTime()}.db")
        val executor = Executors.newSingleThreadExecutor()
        val io = executor.asCoroutineDispatcher()
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val gatedDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                io.dispatch(context) {
                    started.countDown()
                    gate.await()
                    block.run()
                }
            }
        }
        try {
            val store = RoomRequestStore(database, gatedDispatcher)
            var inserted: Boolean? = null
            var continued = false
            val job = launch(Dispatchers.Default) {
                inserted = store.insert(record("in-flight"))
                yield()
                continued = true
            }

            assertTrue(started.await(5, TimeUnit.SECONDS))
            job.cancel()
            gate.countDown()
            job.join()

            assertEquals(true, inserted)
            assertFalse(continued)
            assertEquals(RequestState.RECEIVED, store.find("in-flight")?.state)
        } finally {
            gate.countDown()
            database.close()
            io.close()
        }
    }

    @Test
    fun `a corrupt stored error fails closed`() = runBlocking<Unit> {
        val database = BridgeDatabase.open(context(), "b11_bad_error_${System.nanoTime()}.db")
        try {
            val store = RoomRequestStore(database)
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
