package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E7 — Mutation rollback: refused commands leave the draft byte-for-byte unchanged,
 * do not advance sequence, and do not consume budget.
 */
class DraftCommandServiceRollbackTest {

    private fun seedDraftNearLimit(
        service: DraftCommandService,
        session: Session,
        chunkCount: Int = 31,
    ): String {
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/large.txt")
        // 31 chunks * 2048 bytes = 63,488 bytes; plus path (18 bytes) = 63,506 bytes.
        val chunk = "x".repeat(SessionDraft.MAX_ENCODED_DATA_PER_COMMAND)
        repeat(chunkCount) {
            val res = service.handle(
                session,
                command = "append",
                seq = service.nextSeq(session.id),
                field = "content",
                enc = "text",
                data = chunk,
            )
            assertTrue(res is CommandResult.Accepted)
        }
        return (service.currentDraft(session.id)?.get("content") as DraftFieldValue.Parts).parts.first().id
    }

    // ---------------------------------------------------------------
    // Byte-for-byte rollback
    // ---------------------------------------------------------------

    @Test
    fun `refused set over limit leaves draft bytes byte-for-byte unchanged`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        seedDraftNearLimit(service, session, chunkCount = 31)
        // Add 2040 more bytes so draft is ~65,546 bytes (< 65,536? Wait: 63,488 + 18 + 2000 = 65,506 bytes).
        assertTrue(
            service.handle(
                session,
                command = "append",
                seq = service.nextSeq(session.id),
                field = "content",
                enc = "text",
                data = "y".repeat(2_000),
            ) is CommandResult.Accepted,
        )

        val beforeBytes = E7Fixture.snapshotDraftBytes(service.currentDraft(session.id))
        val refused = service.handle(
            session,
            command = "set",
            seq = service.nextSeq(session.id),
            field = "message",
            value = "z".repeat(200),
        )
        assertTrue(refused is CommandResult.Refused)
        assertEquals(CommandRejection.LIMIT_EXCEEDED, (refused as CommandResult.Refused).kind)
        assertArrayEquals(beforeBytes, E7Fixture.snapshotDraftBytes(service.currentDraft(session.id)))
    }

    @Test
    fun `refused append over limit leaves draft bytes byte-for-byte unchanged`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        seedDraftNearLimit(service, session, chunkCount = 31)
        // 31 * 2048 + 18 = 63,506 bytes. Adding 2048 exceeds 65,536 bytes.
        val beforeBytes = E7Fixture.snapshotDraftBytes(service.currentDraft(session.id))

        val refused = service.handle(
            session,
            command = "append",
            seq = service.nextSeq(session.id),
            field = "content",
            enc = "text",
            data = "q".repeat(SessionDraft.MAX_ENCODED_DATA_PER_COMMAND),
        )
        assertTrue(refused is CommandResult.Refused)
        assertEquals(CommandRejection.LIMIT_EXCEEDED, (refused as CommandResult.Refused).kind)
        assertArrayEquals(beforeBytes, E7Fixture.snapshotDraftBytes(service.currentDraft(session.id)))
    }

    @Test
    fun `refused replace over limit leaves draft bytes byte-for-byte unchanged`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/rep.txt")
        // Put 10-byte first part + 31 * 2048-byte chunks + 2000-byte chunk -> ~65,516 bytes.
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "small-head")
        val firstPartId = (service.currentDraft(session.id)?.get("content") as DraftFieldValue.Parts).parts.first().id
        val chunk = "x".repeat(SessionDraft.MAX_ENCODED_DATA_PER_COMMAND)
        repeat(31) {
            service.handle(session, command = "append", seq = service.nextSeq(session.id), field = "content", enc = "text", data = chunk)
        }
        service.handle(session, command = "append", seq = service.nextSeq(session.id), field = "content", enc = "text", data = "y".repeat(2_000))

        val beforeBytes = E7Fixture.snapshotDraftBytes(service.currentDraft(session.id))
        val refused = service.handle(
            session,
            command = "replace",
            seq = service.nextSeq(session.id),
            part = firstPartId,
            enc = "text",
            data = "z".repeat(500),
        )
        assertTrue(refused is CommandResult.Refused)
        assertEquals(CommandRejection.LIMIT_EXCEEDED, (refused as CommandResult.Refused).kind)
        assertArrayEquals(beforeBytes, E7Fixture.snapshotDraftBytes(service.currentDraft(session.id)))
    }

    @Test
    fun `refused command on unknown field leaves draft bytes unchanged`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/known.md")
        val beforeBytes = E7Fixture.snapshotDraftBytes(service.currentDraft(session.id))

        val refused = service.handle(
            session,
            command = "set",
            seq = 3,
            field = "nonexistent_field",
            value = "value",
        )
        assertTrue(refused is CommandResult.Refused)
        assertEquals(CommandRejection.UNKNOWN_FIELD, (refused as CommandResult.Refused).kind)
        assertArrayEquals(beforeBytes, E7Fixture.snapshotDraftBytes(service.currentDraft(session.id)))
    }

    // ---------------------------------------------------------------
    // Refusals do not advance sequence or budget
    // ---------------------------------------------------------------

    @Test
    fun `refused command does not advance sequence`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        val seqBefore = service.nextSeq(session.id)

        val refused = service.handle(session, command = "set", seq = seqBefore, field = "unknown", value = "x")
        assertTrue(refused is CommandResult.Refused)
        assertEquals(seqBefore, (refused as CommandResult.Refused).nextSeq)
        assertEquals(seqBefore, service.nextSeq(session.id))
    }

    @Test
    fun `refused command does not consume budget`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        val budgetBefore = service.remainingBudget(session.id)

        val refused = service.handle(session, command = "set", seq = 2, field = "unknown", value = "x")
        assertTrue(refused is CommandResult.Refused)
        assertEquals(budgetBefore, service.remainingBudget(session.id))
    }

    // ---------------------------------------------------------------
    // Post-refusal state is healthy
    // ---------------------------------------------------------------

    @Test
    fun `after a refusal, a valid command still succeeds`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "unknown", value = "bad")

        val accepted = service.handle(
            session,
            command = "set",
            seq = service.nextSeq(session.id),
            field = "path",
            value = "$DIRECTORY/recovered.md",
        )
        assertTrue(accepted is CommandResult.Accepted)
    }

    @Test
    fun `after a refusal, the draft is still committable`() = runTest {
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(
            targetStatePort = FakeTargetStatePort(),
            commitDispatcher = dispatcher,
        )
        val session = E7Fixture.fakeSession()
        seedDraftNearLimit(service, session, chunkCount = 31)
        // Refused over-limit append:
        assertTrue(
            service.handle(
                session,
                command = "append",
                seq = service.nextSeq(session.id),
                field = "content",
                enc = "text",
                data = "z".repeat(SessionDraft.MAX_ENCODED_DATA_PER_COMMAND),
            ) is CommandResult.Refused,
        )

        val preview = service.handle(session, command = "preview", seq = service.nextSeq(session.id)) as CommandResult.Accepted
        val commit = service.handle(
            session,
            command = "commit",
            seq = service.nextSeq(session.id),
            hash = preview.previewDigest,
        )
        assertTrue(commit is CommandResult.Accepted)
        assertEquals(1, dispatcher.dispatchCount)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `refusal exception contains no draft content`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        val marker = "SECRET_DRAFT_PAYLOAD_314159"
        val refused = service.handle(
            session,
            command = "set",
            seq = 2,
            field = "unknown",
            value = marker,
        ) as CommandResult.Refused

        assertFalse(refused.reason.contains(marker))
        assertFalse(refused.reason.contains("unknown"))
    }
}
