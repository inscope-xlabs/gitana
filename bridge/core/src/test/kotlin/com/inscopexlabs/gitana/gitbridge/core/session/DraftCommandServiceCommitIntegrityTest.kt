package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * E7 — Commit integrity: exact approved content is dispatched through the real pipeline,
 * digest and normalized path match preview, and branch head or file hash movement between
 * preview and commit prevents mutation.
 */
class DraftCommandServiceCommitIntegrityTest {

    // ---------------------------------------------------------------
    // Exact content dispatch
    // ---------------------------------------------------------------

    @Test
    fun `content dispatched at commit is byte-for-byte the content approved at preview`() = runTest {
        val clock = TestClock(1_000_000L)
        val dispatchedPayloads = CopyOnWriteArrayList<ByteArray>()
        val bridgeService = BridgeService(
            pipeline = RequestPipeline(
                policyEngine = object : PolicyEngine {
                    override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                        PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
                },
                approvalGate = object : ApprovalGate {
                    override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult =
                        ApprovalResult.APPROVED
                },
                githubAdapter = object : GitHubAdapter {
                    override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                        val args = request.arguments as WriteFileArgs
                        dispatchedPayloads += Base64.getDecoder().decode(args.content)
                        return ToolResult.FileWritten(args.path, "committed_sha")
                    }
                },
                auditSink = object : AuditSink {
                    override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                },
                writeCoordinator = InMemoryWriteCoordinator(),
                clock = clock,
            ),
            clock = clock,
        )
        val permitGuard = object : RequestGuard {
            override val owner: String = "ses_e7_active"
            override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision = GuardDecision.Permit()
            override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
            override fun filter(result: ToolResult): ToolResult = result
        }

        val targetPort = FakeTargetStatePort(branchHeadSha = "head_1", fileSha = "file_1")
        val service = E7Fixture.newServiceUnderTest(
            clock = clock,
            targetStatePort = targetPort,
            commitDispatcher = DraftCommitDispatcher { sess, op, digest, path, content ->
                val raw = (content["content"] as DraftFieldValue.Parts).concatenated()
                val req = RequestEnvelope(
                    contractVersion = ContractVersion.CURRENT,
                    requestId = "req-$digest",
                    issuedAtMillis = clock.nowMillis(),
                    expiresAtMillis = clock.nowMillis() + 60_000L,
                    principal = Principal("relay-agent", TransportKind.RELAY),
                    operation = op,
                    arguments = WriteFileArgs(
                        repo = sess.grant.repository,
                        path = path!!,
                        content = Base64.getEncoder().encodeToString(raw),
                        branch = sess.grant.baseBranch,
                        message = "e7 integrity",
                    ),
                )
                runBlocking { bridgeService.submit(req, permitGuard) }.state == RequestState.SUCCEEDED
            },
        )
        val session = E7Fixture.fakeSession()
        val exactBytes = "line1\n€-utf8-exact-\uD83D\uDE80\nline2".toByteArray(Charsets.UTF_8)

        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/exact.txt")
        service.handle(
            session,
            command = "append",
            seq = 3,
            field = "content",
            enc = "base64",
            data = Base64.getEncoder().encodeToString(exactBytes),
        )

        val preview = E7Fixture.previewThenCapture(service, session)
        val expectedAtPreview = (preview.fields["content"] as DraftFieldValue.Parts).concatenated()
        assertArrayEquals(exactBytes, expectedAtPreview)

        val commit = service.handle(
            session,
            command = "commit",
            seq = service.nextSeq(session.id),
            hash = preview.digestHex,
        )
        assertTrue(commit is CommandResult.Accepted)
        assertEquals(1, dispatchedPayloads.size)
        assertArrayEquals(expectedAtPreview, dispatchedPayloads.single())
    }

    @Test
    fun `digest computed at commit equals digest captured at preview`() = runTest {
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(
            targetStatePort = FakeTargetStatePort(),
            commitDispatcher = dispatcher,
        )
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/digest.txt")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "digest-body")

        val preview = E7Fixture.previewThenCapture(service, session)
        val commit = service.handle(
            session,
            command = "commit",
            seq = service.nextSeq(session.id),
            hash = preview.digestHex,
        ) as CommandResult.Accepted

        val dispatched = dispatcher.dispatched.single()
        val recomputed = SessionDraft.computeDigest(dispatched.operation, dispatched.committedContent)
        assertEquals(preview.digestHex, dispatched.digestHex)
        assertEquals(preview.digestHex, recomputed)
        assertEquals(preview.digestHex, commit.previewDigest)
    }

    @Test
    fun `normalized path at commit equals normalized path captured at preview`() = runTest {
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(
            targetStatePort = FakeTargetStatePort(),
            commitDispatcher = dispatcher,
        )
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "  /$DIRECTORY//sub\\file.md ")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "path-test")

        val preview = E7Fixture.previewThenCapture(service, session)
        assertEquals("$DIRECTORY/sub/file.md", preview.path)

        val commit = service.handle(
            session,
            command = "commit",
            seq = service.nextSeq(session.id),
            hash = preview.digestHex,
        )
        assertTrue(commit is CommandResult.Accepted)
        assertEquals(preview.path, dispatcher.dispatched.single().normalizedPath)
    }

    // ---------------------------------------------------------------
    // Head/file movement between preview and commit
    // ---------------------------------------------------------------

    @Test
    fun `branch head moved between preview and commit prevents mutation`() = runTest {
        val targetPort = FakeTargetStatePort(branchHeadSha = "head_v1", fileSha = "file_v1")
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(targetStatePort = targetPort, commitDispatcher = dispatcher)
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/note.md")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "body")
        val preview = E7Fixture.previewThenCapture(service, session)

        // Advance branch head before commit.
        targetPort.branchHeadSha = "head_v2"
        val refused = service.handle(
            session,
            command = "commit",
            seq = service.nextSeq(session.id),
            hash = preview.digestHex,
        )
        assertTrue(refused is CommandResult.Refused)
        assertEquals(ErrorCode.CONFLICT, (refused as CommandResult.Refused).errorCode)
        assertEquals(0, dispatcher.dispatchCount)
    }

    @Test
    fun `file hash moved between preview and commit prevents mutation`() = runTest {
        val targetPort = FakeTargetStatePort(branchHeadSha = "head_v1", fileSha = "file_v1")
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(targetStatePort = targetPort, commitDispatcher = dispatcher)
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/note.md")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "body")
        val preview = E7Fixture.previewThenCapture(service, session)

        // Change file SHA while keeping head unchanged.
        targetPort.fileSha = "file_v2"
        val refused = service.handle(
            session,
            command = "commit",
            seq = service.nextSeq(session.id),
            hash = preview.digestHex,
        )
        assertTrue(refused is CommandResult.Refused)
        assertEquals(ErrorCode.CONFLICT, (refused as CommandResult.Refused).errorCode)
        assertEquals(0, dispatcher.dispatchCount)
    }

    @Test
    fun `head and file both moved prevents mutation`() = runTest {
        val targetPort = FakeTargetStatePort(branchHeadSha = "head_v1", fileSha = "file_v1")
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(targetStatePort = targetPort, commitDispatcher = dispatcher)
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/note.md")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "body")
        val preview = E7Fixture.previewThenCapture(service, session)

        targetPort.branchHeadSha = "head_v2"
        targetPort.fileSha = "file_v2"
        val refused = service.handle(
            session,
            command = "commit",
            seq = service.nextSeq(session.id),
            hash = preview.digestHex,
        )
        assertTrue(refused is CommandResult.Refused)
        assertEquals(ErrorCode.CONFLICT, (refused as CommandResult.Refused).errorCode)
        assertEquals(0, dispatcher.dispatchCount)
    }

    @Test
    fun `head moved but restored to same value does not prevent mutation`() = runTest {
        val targetPort = FakeTargetStatePort(branchHeadSha = "head_v1", fileSha = "file_v1")
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(targetStatePort = targetPort, commitDispatcher = dispatcher)
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/note.md")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "body")
        val preview = E7Fixture.previewThenCapture(service, session)

        targetPort.branchHeadSha = "head_v2"
        targetPort.branchHeadSha = "head_v1"

        val commit = service.handle(
            session,
            command = "commit",
            seq = service.nextSeq(session.id),
            hash = preview.digestHex,
        )
        assertTrue(commit is CommandResult.Accepted)
        assertEquals(1, dispatcher.dispatchCount)
    }

    // ---------------------------------------------------------------
    // No re-execution on retry
    // ---------------------------------------------------------------

    @Test
    fun `retrying commit after a successful commit does not re-dispatch`() = runTest {
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(
            targetStatePort = FakeTargetStatePort(),
            commitDispatcher = dispatcher,
        )
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/once.md")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "once")
        val preview = E7Fixture.previewThenCapture(service, session)

        val commitSeq = service.nextSeq(session.id)
        val first = service.handle(session, command = "commit", seq = commitSeq, hash = preview.digestHex)
        assertTrue(first is CommandResult.Accepted)
        assertEquals(1, dispatcher.dispatchCount)

        // Retry with same seq and with next seq — both must refuse and never re-dispatch.
        val retrySameSeq = service.handle(session, command = "commit", seq = commitSeq, hash = preview.digestHex)
        val retryNextSeq = service.handle(session, command = "commit", seq = service.nextSeq(session.id), hash = preview.digestHex)
        assertTrue(retrySameSeq is CommandResult.Refused)
        assertTrue(retryNextSeq is CommandResult.Refused)
        assertEquals(1, dispatcher.dispatchCount)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `commit refusal error contains no draft content or file path`() = runTest {
        val targetPort = FakeTargetStatePort(branchHeadSha = "head_secret_1", fileSha = "file_secret_hash_99")
        val service = E7Fixture.newServiceUnderTest(targetStatePort = targetPort)
        val session = E7Fixture.fakeSession()
        val secretContent = "CONFIDENTIAL_COMMIT_BYTES_404"
        val secretPath = "$DIRECTORY/confidential_file.md"

        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = secretPath)
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = secretContent)
        val preview = E7Fixture.previewThenCapture(service, session)

        targetPort.fileSha = "file_secret_hash_100"
        val refused = service.handle(
            session,
            command = "commit",
            seq = service.nextSeq(session.id),
            hash = preview.digestHex,
        ) as CommandResult.Refused

        assertFalse(refused.reason.contains(secretContent))
        assertFalse(refused.reason.contains(secretPath))
        assertFalse(refused.reason.contains("file_secret_hash"))
        assertFalse(refused.reason.contains("head_secret"))
    }
}
