package com.inscopexlabs.gitana.gitbridge.storage.audit

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.core.audit.AuditRejectedException
import com.inscopexlabs.gitana.gitbridge.core.audit.ValidatingAuditSink
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Plan task F2: audit history can be inspected, expires after the retention window and can be cleared (RTB-56). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RoomAuditSinkF2Test {

    private val day = 24L * 60L * 60L * 1000L

    private class FixedClock(private val now: Long = 1_798_761_600_000L) : ClockPort {
        override fun nowMillis(): Long = now
    }

    private fun event(id: String, at: Long) = AuditEvent(
        timestampMillis = at,
        requestId = id,
        principalId = "local-agent",
        transport = TransportKind.LOCALHOST,
        repo = "example-org/sandbox",
        operation = "write_file",
        branch = "task/t1",
        path = "docs/hello.md",
        decision = "allowed",
        outcome = "succeeded",
        upstreamStatusCategory = "2xx",
        commitSha = "0123456789abcdef0123456789abcdef01234567",
    )

    private fun <T> withSink(clock: ClockPort, block: (RoomAuditSink) -> T): T {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = BridgeDatabase.open(context, "f2_audit_${System.nanoTime()}.db")
        try {
            return block(RoomAuditSink(db.auditDao(), clock))
        } finally {
            db.close()
        }
    }

    @Test
    fun `an event is stored and read back with every metadata field`() {
        val clock = FixedClock()
        withSink(clock) { sink ->
            val stored = event("req-f2-room-1", clock.nowMillis())
            sink.record(stored)
            assertEquals(listOf(stored), sink.listRecent())
        }
    }

    @Test
    fun `events older than the retention window are pruned and newer ones are kept`() {
        val clock = FixedClock()
        withSink(clock) { sink ->
            sink.record(event("req-f2-old-1", clock.nowMillis() - 31 * day))
            sink.record(event("req-f2-new-1", clock.nowMillis() - 29 * day))

            assertEquals(1, sink.pruneExpired())
            assertEquals(listOf("req-f2-new-1"), sink.listRecent().map { it.requestId })
        }
    }

    @Test
    fun `the operator can clear all audit history`() {
        val clock = FixedClock()
        withSink(clock) { sink ->
            sink.record(event("req-f2-clear-1", clock.nowMillis()))
            sink.record(event("req-f2-clear-2", clock.nowMillis()))

            assertEquals(2, sink.clearAll())
            assertTrue(sink.listRecent().isEmpty())
        }
    }

    @Test
    fun `an event carrying a token is refused and nothing is stored`() {
        val clock = FixedClock()
        withSink(clock) { sink ->
            val guarded = ValidatingAuditSink(sink)
            try {
                guarded.record(event("req-f2-token-1", clock.nowMillis()).copy(branch = "task/ghp_A1b2C3d4E5f6G7h8I9j0K1l2M3n4"))
                fail("Expected the event to be refused")
            } catch (refused: AuditRejectedException) {
                assertEquals(listOf("branch"), refused.fields)
            }
            assertTrue(sink.listRecent().isEmpty())
        }
    }
}
