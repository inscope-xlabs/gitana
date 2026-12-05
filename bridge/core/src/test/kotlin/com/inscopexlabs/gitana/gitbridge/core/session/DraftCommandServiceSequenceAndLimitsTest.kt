package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E7 — Sequence discipline, UTF-8 byte limits, 512-command budget, and integer overflow protection.
 */
class DraftCommandServiceSequenceAndLimitsTest {

    // ---------------------------------------------------------------
    // Sequence advance discipline
    // ---------------------------------------------------------------

    @Test
    fun `accepted set advances sequence exactly once`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        val seqBefore = service.nextSeq(session.id)

        val res = service.handle(session, command = "set", seq = seqBefore, field = "path", value = "$DIRECTORY/a.md")
        assertTrue(res is CommandResult.Accepted)
        assertEquals(seqBefore + 1, (res as CommandResult.Accepted).nextSeq)
        assertEquals(seqBefore + 1, service.nextSeq(session.id))
    }

    @Test
    fun `accepted append advances sequence exactly once`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        val seqBefore = service.nextSeq(session.id)

        val res = service.handle(
            session,
            command = "append",
            seq = seqBefore,
            field = "content",
            enc = "text",
            data = "chunk",
        )
        assertTrue(res is CommandResult.Accepted)
        assertEquals(seqBefore + 1, (res as CommandResult.Accepted).nextSeq)
        assertEquals(seqBefore + 1, service.nextSeq(session.id))
    }

    @Test
    fun `refused command does not advance sequence`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        val seqBefore = service.nextSeq(session.id)

        val refused = service.handle(session, command = "set", seq = seqBefore, field = "bad_field", value = "x")
        assertTrue(refused is CommandResult.Refused)
        assertEquals(seqBefore, (refused as CommandResult.Refused).nextSeq)
        assertEquals(seqBefore, service.nextSeq(session.id))
    }

    @Test
    fun `show does not advance sequence`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "append", seq = 2, field = "content", enc = "text", data = "hello")
        val seqBefore = service.nextSeq(session.id)

        val res = service.handle(session, command = "show", seq = seqBefore, field = "content", page = 1)
        assertTrue(res is CommandResult.Accepted)
        assertEquals(seqBefore, (res as CommandResult.Accepted).nextSeq)
        assertEquals(seqBefore, service.nextSeq(session.id))
    }

    @Test
    fun `status does not advance sequence`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        val seqBefore = service.nextSeq(session.id)

        val res = service.handle(session, command = "status")
        assertTrue(res is CommandResult.Accepted)
        assertEquals(seqBefore, (res as CommandResult.Accepted).nextSeq)
        assertEquals(seqBefore, service.nextSeq(session.id))
    }

    @Test
    fun `preview does not advance sequence`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/p.md")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "hi")
        val seqBefore = service.nextSeq(session.id)

        val res = service.handle(session, command = "preview", seq = seqBefore)
        assertTrue(res is CommandResult.Accepted)
        assertEquals(seqBefore, (res as CommandResult.Accepted).nextSeq)
        assertEquals(seqBefore, service.nextSeq(session.id))
    }

    // ---------------------------------------------------------------
    // Duplicate/gap/stale
    // ---------------------------------------------------------------

    @Test
    fun `duplicate sequence input is refused`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        assertTrue(service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName) is CommandResult.Accepted)
        assertTrue(service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/a.md") is CommandResult.Accepted)

        val dup = service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/b.md")
        assertTrue(dup is CommandResult.Refused)
        assertEquals(CommandRejection.SEQ_INVALID, (dup as CommandResult.Refused).kind)
    }

    @Test
    fun `stale sequence input is refused`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/a.md")
        service.handle(session, command = "set", seq = 3, field = "message", value = "m1")

        val stale = service.handle(session, command = "set", seq = 1, field = "message", value = "stale")
        assertTrue(stale is CommandResult.Refused)
        assertEquals(CommandRejection.SEQ_INVALID, (stale as CommandResult.Refused).kind)
    }

    @Test
    fun `gap in sequence input is refused`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val gap = service.handle(session, command = "set", seq = 5, field = "path", value = "$DIRECTORY/gap.md")
        assertTrue(gap is CommandResult.Refused)
        assertEquals(CommandRejection.SEQ_INVALID, (gap as CommandResult.Refused).kind)
    }

    // ---------------------------------------------------------------
    // Integer overflow
    // ---------------------------------------------------------------

    @Test
    fun `sequence integer overflow is refused safely`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.setNextSeqForTesting(session.id, Int.MAX_VALUE)

        val refused = service.handle(
            session,
            command = "set",
            seq = Int.MAX_VALUE,
            field = "path",
            value = "$DIRECTORY/overflow.md",
        )
        assertTrue(refused is CommandResult.Refused)
        assertEquals(CommandRejection.SEQ_INVALID, (refused as CommandResult.Refused).kind)
        assertEquals(Int.MAX_VALUE, service.nextSeq(session.id))
    }

    // ---------------------------------------------------------------
    // 512-command budget
    // ---------------------------------------------------------------

    @Test
    fun `512-command budget is enforced`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        assertTrue(service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName) is CommandResult.Accepted)

        repeat(511) { idx ->
            val r = service.handle(
                session,
                command = "set",
                seq = service.nextSeq(session.id),
                field = "message",
                value = "msg-$idx",
            )
            assertTrue("Expected command #${idx + 2} to be accepted, got $r", r is CommandResult.Accepted)
        }
        assertEquals(SessionDraft.MAX_COMMANDS_PER_SESSION, service.commandsAccepted(session.id))
        assertEquals(0, service.remainingBudget(session.id))

        val overBudget = service.handle(
            session,
            command = "set",
            seq = service.nextSeq(session.id),
            field = "message",
            value = "513th",
        )
        assertTrue(overBudget is CommandResult.Refused)
        assertEquals(CommandRejection.BUDGET_EXHAUSTED, (overBudget as CommandResult.Refused).kind)
        assertEquals(ErrorCode.RATE_LIMITED, overBudget.errorCode)
    }

    @Test
    fun `budget exhaustion is fail-closed`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        repeat(511) { idx ->
            service.handle(session, command = "set", seq = idx + 2, field = "message", value = "m-$idx")
        }
        val beforeBytes = E7Fixture.snapshotDraftBytes(service.currentDraft(session.id))

        val refused = service.handle(
            session,
            command = "set",
            seq = 513,
            field = "path",
            value = "$DIRECTORY/should_not_apply.md",
        ) as CommandResult.Refused

        assertEquals(ErrorCode.RATE_LIMITED, refused.errorCode)
        assertEquals(CommandRejection.BUDGET_EXHAUSTED, refused.kind)
        assertEquals(513, refused.nextSeq)
        assertArrayEquals(beforeBytes, E7Fixture.snapshotDraftBytes(service.currentDraft(session.id)))
    }

    @Test
    fun `budget is per-session, not global`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val sessionA = E7Fixture.fakeSession(sessionId = "ses_budget_a")
        val sessionB = E7Fixture.fakeSession(sessionId = "ses_budget_b")

        service.handle(sessionA, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        repeat(511) { idx ->
            service.handle(sessionA, command = "set", seq = idx + 2, field = "message", value = "a-$idx")
        }
        assertEquals(0, service.remainingBudget(sessionA.id))
        assertEquals(SessionDraft.MAX_COMMANDS_PER_SESSION, service.remainingBudget(sessionB.id))

        val acceptedB = service.handle(sessionB, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        assertTrue(acceptedB is CommandResult.Accepted)
        assertEquals(SessionDraft.MAX_COMMANDS_PER_SESSION - 1, service.remainingBudget(sessionB.id))
    }

    // ---------------------------------------------------------------
    // UTF-8 byte limits
    // ---------------------------------------------------------------

    @Test
    fun `64 KB total draft limit measured in UTF-8 bytes`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        // 32 chunks * 2048 UTF-8 bytes using multi-byte chars (682 * '中' = 2046 + "ab" = 2048) -> 65,536 bytes exact.
        val multiByteChunk = "中".repeat(682) + "ab"
        assertEquals(2_048, multiByteChunk.toByteArray(Charsets.UTF_8).size)
        repeat(32) {
            val res = service.handle(
                session,
                command = "append",
                seq = service.nextSeq(session.id),
                field = "content",
                enc = "text",
                data = multiByteChunk,
            )
            assertTrue("Expected chunk #${it + 1} to fit within 64 KB UTF-8 limit, got $res", res is CommandResult.Accepted)
        }
        assertEquals(SessionDraft.MAX_DRAFT_BYTES, service.currentDraft(session.id)?.sizeBytes())
    }

    @Test
    fun `64 KB total draft limit +1 byte refused`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val multiByteChunk = "中".repeat(682) + "ab"
        repeat(32) {
            service.handle(
                session,
                command = "append",
                seq = service.nextSeq(session.id),
                field = "content",
                enc = "text",
                data = multiByteChunk,
            )
        }
        assertEquals(SessionDraft.MAX_DRAFT_BYTES, service.currentDraft(session.id)?.sizeBytes())

        val refused = service.handle(
            session,
            command = "append",
            seq = service.nextSeq(session.id),
            field = "content",
            enc = "text",
            data = "x",
        )
        assertTrue(refused is CommandResult.Refused)
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, (refused as CommandResult.Refused).errorCode)
        assertEquals(CommandRejection.LIMIT_EXCEEDED, refused.kind)
    }

    @Test
    fun `2 KB per-command limit measured in UTF-8 bytes`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val exact = "中".repeat(682) + "ab"
        assertEquals(SessionDraft.MAX_ENCODED_DATA_PER_COMMAND, exact.toByteArray(Charsets.UTF_8).size)
        val res = service.handle(
            session,
            command = "append",
            seq = 2,
            field = "content",
            enc = "text",
            data = exact,
        )
        assertTrue(res is CommandResult.Accepted)
    }

    @Test
    fun `2 KB per-command limit +1 byte refused`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val plusOne = "中".repeat(682) + "abc"
        assertEquals(SessionDraft.MAX_ENCODED_DATA_PER_COMMAND + 1, plusOne.toByteArray(Charsets.UTF_8).size)
        val refused = service.handle(
            session,
            command = "append",
            seq = 2,
            field = "content",
            enc = "text",
            data = plusOne,
        )
        assertTrue(refused is CommandResult.Refused)
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, (refused as CommandResult.Refused).errorCode)
        assertEquals(CommandRejection.LIMIT_EXCEEDED, refused.kind)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `limit refusal does not echo the over-limit content`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val secretMarker = "OVER_LIMIT_SECRET_9911"
        val overLimit = secretMarker + "x".repeat(SessionDraft.MAX_ENCODED_DATA_PER_COMMAND)
        val refused = service.handle(
            session,
            command = "append",
            seq = 2,
            field = "content",
            enc = "text",
            data = overLimit,
        ) as CommandResult.Refused

        assertFalse(refused.reason.contains(secretMarker))
    }
}
