package com.inscopexlabs.gitana.gitbridge.storage.audit

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline.PipelineResult
import com.inscopexlabs.gitana.gitbridge.core.audit.AuditEmitter
import com.inscopexlabs.gitana.gitbridge.core.audit.AuditRejectedException
import com.inscopexlabs.gitana.gitbridge.core.audit.ValidatingAuditSink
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

/**
 * Plan task F2: the emitter writes through the validating sink into the real Room sink.
 * Retention, clear and field bounds of the sink itself are covered by [RoomAuditSinkTest].
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RoomAuditSinkF2Test {

    private class FixedClock(private val now: Long = 1_798_761_600_000L) : ClockPort {
        override fun nowMillis(): Long = now
    }

    private val sha = "0123456789abcdef0123456789abcdef01234567"
    private val secret = "SECRET_FILE_CONTENT_F2"

    private suspend fun <T> withSink(clock: ClockPort, block: suspend (RoomAuditSink) -> T): T {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = BridgeDatabase.open(context, "f2_audit_${System.nanoTime()}.db")
        try {
            return block(RoomAuditSink(db.auditDao(), clock))
        } finally {
            db.close()
        }
    }

    private fun write(requestId: String) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = requestId,
        issuedAtMillis = 1_798_761_600_000L,
        expiresAtMillis = 1_798_761_660_000L,
        principal = Principal("relay-agent:f2", TransportKind.RELAY),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs("Example-Org/Sandbox", "docs/hello.md", secret, "task/t1", "commit message"),
    )

    @Test
    fun `an emitted outcome is stored in the real Room sink without content`() = runBlocking<Unit> {
        val clock = FixedClock()
        withSink(clock) { sink ->
            val emitter = AuditEmitter(ValidatingAuditSink(sink), clock)

            emitter.record(write("req-f2-room-1"), PipelineResult.Success(ToolResult.FileWritten("docs/hello.md", sha)), "docs/hello.md")

            assertEquals(0, emitter.failureCount)
            val stored = sink.listRecent().single()
            assertEquals("req-f2-room-1", stored.requestId)
            assertEquals(TransportKind.RELAY, stored.transport)
            assertEquals("example-org/sandbox", stored.repo)
            assertEquals("succeeded", stored.outcome)
            assertEquals(sha, stored.commitSha)
            assertFalse(stored.toString().contains(secret))
        }
    }

    @Test
    fun `an event carrying a token is refused before it reaches Room and nothing is stored`() = runBlocking<Unit> {
        val clock = FixedClock()
        withSink(clock) { sink ->
            val event = AuditEvent(
                timestampMillis = clock.nowMillis(),
                requestId = "req-f2-token-1",
                principalId = "local-agent",
                transport = TransportKind.LOCALHOST,
                repo = "example-org/sandbox",
                operation = "write_file",
                branch = "task/ghp_A1b2C3d4E5f6G7h8I9j0K1l2M3n4",
                path = "docs/hello.md",
                decision = "allowed",
                outcome = "succeeded",
            )
            try {
                ValidatingAuditSink(sink).record(event)
                fail("Expected the event to be refused")
            } catch (refused: AuditRejectedException) {
                assertEquals(listOf("branch"), refused.fields)
            }
            assertTrue(sink.listRecent().isEmpty())
        }
    }

    @Test
    fun `a storage failure is counted by the emitter and does not throw`() = runBlocking<Unit> {
        val clock = FixedClock()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = BridgeDatabase.open(context, "f2_audit_closed_${System.nanoTime()}.db")
        val sink = RoomAuditSink(db.auditDao(), clock)
        db.close()

        val emitter = AuditEmitter(ValidatingAuditSink(sink), clock)
        emitter.record(write("req-f2-closed-1"), PipelineResult.Success(ToolResult.FileWritten("docs/hello.md", sha)), "docs/hello.md")

        assertEquals(1, emitter.failureCount)
    }
}
