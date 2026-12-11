package com.inscopexlabs.gitana.gitbridge.storage.audit

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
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

/** Standard 2 Stage 4 & 5 evidence for [RoomAuditSink] & [BridgeDatabase] (`IR-014`). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RoomAuditSinkStage4F4Test {

    private class FixedClock(var now: Long = 1_700_000_000_000L) : ClockPort {
        override fun nowMillis(): Long = now
    }

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun event(id: String = "req-stage4-0001") = AuditEvent(
        timestampMillis = 1_700_000_000_000L,
        requestId = id,
        principalId = "operator-1",
        transport = TransportKind.LOCALHOST,
        repo = "example-org/sandbox",
        operation = "write_file",
        branch = "agent/task-1",
        path = "tasks/task-1/hello.md",
        decision = "allowed",
        outcome = "succeeded",
        upstreamStatusCategory = null,
        commitSha = null,
        pullRequestNumber = null,
    )

    @Test
    fun `BridgeDatabase forbids main-thread queries while RoomAuditSink runs on injected ioDispatcher`() =
        runBlocking<Unit> {
            val database = BridgeDatabase.open(context(), "f4_io_${System.nanoTime()}.db")
            // Calling Room directly on the Android main thread now throws because allowMainThreadQueries() is removed.
            try {
                database.runInTransaction { }
                fail("Expected BridgeDatabase.open to reject main-thread database work")
            } catch (expected: IllegalStateException) {
                assertTrue(
                    expected.message?.contains("main thread", ignoreCase = true) == true,
                )
            }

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
                val sink = RoomAuditSink(database.auditDao(), FixedClock(), ioDispatcher = counting)
                sink.probe()
                sink.record(event("req-off-main-1"))
                assertEquals(1, sink.listRecent().size)
                assertTrue(dispatches.get() >= 3)
            } finally {
                database.close()
                io.close()
            }
        }

    @Test
    fun `an audit write already started commits even when the caller is cancelled`() = runBlocking<Unit> {
        val database = BridgeDatabase.open(context(), "f4_cancel_${System.nanoTime()}.db")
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
            val sink = RoomAuditSink(
                database.auditDao(),
                FixedClock(),
                ioDispatcher = gatedDispatcher,
            )
            var continued = false
            val job = launch(Dispatchers.Default) {
                sink.record(event("req-in-flight-1"))
                yield()
                continued = true
            }

            assertTrue(started.await(5, TimeUnit.SECONDS))
            job.cancel()
            gate.countDown()
            job.join()

            assertFalse(continued)
            assertEquals("req-in-flight-1", sink.listRecent().single().requestId)
        } finally {
            gate.countDown()
            database.close()
            io.close()
        }
    }

    @Test
    fun `CancellationException from DAO propagates without wrapping in AuditStorageException`() = runTest {
        val cancellingDao = object : AuditDao {
            override suspend fun insert(entity: AuditEntity): Long = throw CancellationException("cancelled insert")
            override suspend fun listRecent(limit: Int): List<AuditEntity> = throw CancellationException("cancelled list")
            override suspend fun pruneOlderThan(olderThanMillis: Long): Int = throw CancellationException("cancelled prune")
            override suspend fun probe(): Int = throw CancellationException("cancelled probe")
            override suspend fun clearAll(): Int = throw CancellationException("cancelled clear")
        }
        val sink = RoomAuditSink(cancellingDao, FixedClock(), ioDispatcher = UnconfinedTestDispatcher(testScheduler))

        try {
            sink.record(event())
            fail("Expected CancellationException on record")
        } catch (_: CancellationException) {
        }
        try {
            sink.probe()
            fail("Expected CancellationException on probe")
        } catch (_: CancellationException) {
        }
        try {
            sink.listRecent()
            fail("Expected CancellationException on listRecent")
        } catch (_: CancellationException) {
        }
        try {
            sink.pruneExpired()
            fail("Expected CancellationException on pruneExpired")
        } catch (_: CancellationException) {
        }
        try {
            sink.clearAll()
            fail("Expected CancellationException on clearAll")
        } catch (_: CancellationException) {
        }
    }
}
