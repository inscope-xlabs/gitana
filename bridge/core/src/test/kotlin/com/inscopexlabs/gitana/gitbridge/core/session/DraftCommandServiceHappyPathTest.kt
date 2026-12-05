package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * E7 — Full happy path per supported command and ToolOperation.
 */
class DraftCommandServiceHappyPathTest {

    // ---------------------------------------------------------------
    // Per-command happy path
    // ---------------------------------------------------------------

    @Test
    fun `new with valid params creates an open draft`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()

        val result = service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        assertTrue(result is CommandResult.Accepted)
        val accepted = result as CommandResult.Accepted
        assertEquals(2, accepted.nextSeq)
        assertEquals(2, service.nextSeq(session.id))
        val draft = service.currentDraft(session.id)
        assertNotNull(draft)
        assertEquals(DraftState.OPEN, draft!!.state)
        assertEquals(ToolOperation.WRITE_FILE, draft.operation)
    }

    @Test
    fun `set with valid params updates draft content`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val result = service.handle(
            session,
            command = "set",
            seq = 2,
            field = "path",
            value = "$DIRECTORY/note.md",
        ) as CommandResult.Accepted

        assertEquals(3, result.nextSeq)
        assertEquals(
            DraftFieldValue.Scalar("$DIRECTORY/note.md"),
            service.currentDraft(session.id)?.get("path"),
        )
    }

    @Test
    fun `append with valid params appends draft content`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val r1 = service.handle(
            session,
            command = "append",
            seq = 2,
            field = "content",
            enc = "text",
            data = "line1\n",
        ) as CommandResult.Accepted
        val r2 = service.handle(
            session,
            command = "append",
            seq = 3,
            field = "content",
            enc = "text",
            data = "line2\n",
        ) as CommandResult.Accepted

        assertEquals(4, r2.nextSeq)
        assertEquals(3, r1.nextSeq)
        val parts = service.currentDraft(session.id)?.get("content") as DraftFieldValue.Parts
        assertEquals(2, parts.parts.size)
        assertEquals("line1\nline2\n", parts.concatenated().toString(Charsets.UTF_8))
    }

    @Test
    fun `replace with valid params replaces matching content`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "append", seq = 2, field = "content", enc = "text", data = "old-chunk")
        val partId = (service.currentDraft(session.id)?.get("content") as DraftFieldValue.Parts).parts.single().id

        val result = service.handle(
            session,
            command = "replace",
            seq = 3,
            part = partId,
            enc = "text",
            data = "new-chunk",
        ) as CommandResult.Accepted

        assertEquals(4, result.nextSeq)
        val updated = service.currentDraft(session.id)?.get("content") as DraftFieldValue.Parts
        assertEquals(partId, updated.parts.single().id)
        assertEquals("new-chunk", updated.concatenated().toString(Charsets.UTF_8))
    }

    @Test
    fun `unset with valid params removes matching content`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/tmp.md")

        val result = service.handle(
            session,
            command = "unset",
            seq = 3,
            field = "path",
        ) as CommandResult.Accepted

        assertEquals(4, result.nextSeq)
        assertNull(service.currentDraft(session.id)?.get("path"))
    }

    @Test
    fun `preview with valid draft returns digest path and head`() = runTest {
        val targetPort = FakeTargetStatePort(branchHeadSha = "head_abc", fileSha = "file_xyz")
        val service = E7Fixture.newServiceUnderTest(targetStatePort = targetPort)
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/note.md")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "hello")

        val seqBefore = service.nextSeq(session.id)
        val preview = service.handle(session, command = "preview", seq = seqBefore) as CommandResult.Accepted

        assertEquals(seqBefore, preview.nextSeq)
        assertEquals(seqBefore, service.nextSeq(session.id))
        assertNotNull(preview.previewDigest)
        assertEquals("$DIRECTORY/note.md", preview.draft?.previewPath)
        assertEquals("head_abc", preview.draft?.previewHeadSha)
        assertEquals("file_xyz", preview.draft?.previewFileSha)
        assertEquals(DraftState.PREVIEWED, preview.draft?.state)
    }

    @Test
    fun `show returns current draft without mutation`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "append", seq = 2, field = "content", enc = "text", data = "body-data")

        val beforeBytes = E7Fixture.snapshotDraftBytes(service.currentDraft(session.id))
        val seqBefore = service.nextSeq(session.id)

        val result = service.handle(
            session,
            command = "show",
            seq = seqBefore,
            field = "content",
            page = 1,
        ) as CommandResult.Accepted

        assertEquals(seqBefore, result.nextSeq)
        assertEquals(seqBefore, service.nextSeq(session.id))
        assertArrayEquals(beforeBytes, E7Fixture.snapshotDraftBytes(service.currentDraft(session.id)))
    }

    @Test
    fun `commit dispatches the previewed content through BridgeService`() = runTest {
        val clock = TestClock(2_000_000L)
        val dispatchedEnvelopes = CopyOnWriteArrayList<RequestEnvelope>()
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
                        dispatchedEnvelopes += request
                        val args = request.arguments as WriteFileArgs
                        return ToolResult.FileWritten(args.path, "commit_sha_1")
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

        val service = E7Fixture.newServiceUnderTest(
            clock = clock,
            targetStatePort = FakeTargetStatePort(),
            commitDispatcher = DraftCommitDispatcher { sess, op, digest, normalizedPath, committedContent ->
                val rawBytes = (committedContent["content"] as DraftFieldValue.Parts).concatenated()
                val req = RequestEnvelope(
                    contractVersion = ContractVersion.CURRENT,
                    requestId = "req-$digest",
                    issuedAtMillis = clock.nowMillis(),
                    expiresAtMillis = clock.nowMillis() + 60_000L,
                    principal = Principal("relay-agent", TransportKind.RELAY),
                    operation = op,
                    arguments = WriteFileArgs(
                        repo = sess.grant.repository,
                        path = normalizedPath!!,
                        content = Base64.getEncoder().encodeToString(rawBytes),
                        branch = sess.grant.baseBranch,
                        message = "e7 commit",
                    ),
                )
                val response = runBlocking { bridgeService.submit(req, permitGuard) }
                response.state == RequestState.SUCCEEDED
            },
        )
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/note.md")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = "final-text")
        val preview = service.handle(session, command = "preview", seq = 4) as CommandResult.Accepted

        val committed = service.handle(
            session,
            command = "commit",
            seq = 4,
            hash = preview.previewDigest,
        ) as CommandResult.Accepted

        assertEquals(5, committed.nextSeq)
        assertEquals(DraftState.COMMITTED, service.currentDraft(session.id)?.state)
        assertEquals(1, dispatchedEnvelopes.size)
        val written = dispatchedEnvelopes.single().arguments as WriteFileArgs
        assertEquals("$DIRECTORY/note.md", written.path)
        assertEquals("final-text", Base64.getDecoder().decode(written.content).toString(Charsets.UTF_8))
    }

    @Test
    fun `cancel closes the draft without dispatch`() = runTest {
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(commitDispatcher = dispatcher)
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/tmp.md")

        val cancelled = service.handle(session, command = "cancel", seq = 3) as CommandResult.Accepted
        assertEquals(4, cancelled.nextSeq)
        assertNull(service.currentDraft(session.id))
        assertEquals(0, dispatcher.dispatchCount)
    }

    @Test
    fun `status reports current state without mutation`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/status.md")

        val beforeBytes = E7Fixture.snapshotDraftBytes(service.currentDraft(session.id))
        val seqBefore = service.nextSeq(session.id)

        val status = service.handle(session, command = "status") as CommandResult.Accepted
        assertEquals(seqBefore, status.nextSeq)
        assertEquals(seqBefore, service.nextSeq(session.id))
        assertTrue(status.panelHint.contains("draft"))
        assertArrayEquals(beforeBytes, E7Fixture.snapshotDraftBytes(service.currentDraft(session.id)))
    }

    // ---------------------------------------------------------------
    // Cross-command flows
    // ---------------------------------------------------------------

    @Test
    fun `full new to set to append to preview to commit flow succeeds`() = runTest {
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(
            targetStatePort = FakeTargetStatePort(),
            commitDispatcher = dispatcher,
        )
        val session = E7Fixture.fakeSession()

        assertTrue(service.handleUrl(session, "https://relay.example/s?t=cap&cmd=new&op=write_file&seq=1") is CommandResult.Accepted)
        assertTrue(service.handleUrl(session, "https://relay.example/s?t=cap&cmd=set&field=path&value=$DIRECTORY/flow.md&seq=2") is CommandResult.Accepted)
        assertTrue(service.handleUrl(session, "https://relay.example/s?t=cap&cmd=append&field=content&enc=text&data=partA%20&seq=3") is CommandResult.Accepted)
        assertTrue(service.handleUrl(session, "https://relay.example/s?t=cap&cmd=append&field=content&enc=text&data=partB&seq=4") is CommandResult.Accepted)

        val preview = service.handleUrl(session, "https://relay.example/s?t=cap&cmd=preview&seq=5") as CommandResult.Accepted
        val commit = service.handleUrl(session, "https://relay.example/s?t=cap&cmd=commit&hash=${preview.previewDigest}&seq=5") as CommandResult.Accepted

        assertEquals(6, commit.nextSeq)
        assertEquals(1, dispatcher.dispatchCount)
        val dispatchedContent = dispatcher.dispatched.single().committedContent["content"] as DraftFieldValue.Parts
        assertEquals("partA partB", dispatchedContent.concatenated().toString(Charsets.UTF_8))
    }

    // ---------------------------------------------------------------
    // Required fields per ToolOperation
    // ---------------------------------------------------------------

    @Test
    fun `every supported ToolOperation accepts its required-field payload`() = runTest {
        val requiredPayloads: Map<ToolOperation, Map<String, String>> = mapOf(
            ToolOperation.LIST_BRANCHES to emptyMap(),
            ToolOperation.READ_FILE to mapOf("path" to "$DIRECTORY/readme.md"),
            ToolOperation.WRITE_FILE to mapOf("path" to "$DIRECTORY/write.md", "content" to "hello"),
            ToolOperation.CREATE_BRANCH to mapOf("name" to "feature/e7"),
            ToolOperation.DELETE_FILE to mapOf("path" to "$DIRECTORY/old.md"),
            ToolOperation.CREATE_PULL_REQUEST to mapOf("title" to "E7 PR", "head" to "feature/e7"),
        )
        assertEquals(ToolOperation.entries.toSet(), requiredPayloads.keys)

        ToolOperation.entries.forEach { op ->
            val dispatcher = RecordingCommitDispatcher()
            val service = E7Fixture.newServiceUnderTest(
                targetStatePort = FakeTargetStatePort(),
                commitDispatcher = dispatcher,
            )
            val session = E7Fixture.fakeSession(sessionId = "ses_op_${op.wireName}", operations = setOf(op))

            assertTrue(
                "new failed for ${op.wireName}",
                service.handle(session, command = "new", seq = service.nextSeq(session.id), op = op.wireName) is CommandResult.Accepted,
            )
            requiredPayloads.getValue(op).forEach { (field, value) ->
                val res = service.handle(
                    session,
                    command = "set",
                    seq = service.nextSeq(session.id),
                    field = field,
                    value = value,
                )
                assertTrue("set $field failed for ${op.wireName}: $res", res is CommandResult.Accepted)
            }
            val preview = service.handle(
                session,
                command = "preview",
                seq = service.nextSeq(session.id),
            ) as CommandResult.Accepted
            val commit = service.handle(
                session,
                command = "commit",
                seq = service.nextSeq(session.id),
                hash = preview.previewDigest,
            )
            assertTrue("commit failed for ${op.wireName}: $commit", commit is CommandResult.Accepted)
            assertEquals(1, dispatcher.dispatchCount)
        }
    }

    @Test
    fun `every supported ToolOperation refuses a missing-required-field payload`() = runTest {
        val requiredPayloads: Map<ToolOperation, Map<String, String>> = mapOf(
            ToolOperation.READ_FILE to mapOf("path" to "$DIRECTORY/readme.md"),
            ToolOperation.WRITE_FILE to mapOf("path" to "$DIRECTORY/write.md", "content" to "hello"),
            ToolOperation.CREATE_BRANCH to mapOf("name" to "feature/e7"),
            ToolOperation.DELETE_FILE to mapOf("path" to "$DIRECTORY/old.md"),
            ToolOperation.CREATE_PULL_REQUEST to mapOf("title" to "E7 PR", "head" to "feature/e7"),
        )

        requiredPayloads.forEach { (op, fields) ->
            fields.keys.forEach { missingField ->
                val service = E7Fixture.newServiceUnderTest()
                val session = E7Fixture.fakeSession(sessionId = "ses_miss_${op.wireName}_$missingField", operations = setOf(op))
                service.handle(session, command = "new", seq = service.nextSeq(session.id), op = op.wireName)
                fields.filterKeys { it != missingField }.forEach { (k, v) ->
                    service.handle(session, command = "set", seq = service.nextSeq(session.id), field = k, value = v)
                }
                val preview = service.handle(session, command = "preview", seq = service.nextSeq(session.id))
                assertTrue(
                    "Expected preview refusal when dropping $missingField on ${op.wireName}, got $preview",
                    preview is CommandResult.Refused,
                )
            }
        }
    }

    @Test
    fun `every NavigationPanelBuilder command template parses cleanly via parseUrlQuery`() = runTest {
        val harness = E6SessionHarness()
        val templates = harness.fakeCommandTemplateRegistry(nextSeq = 1)
        val service = E7Fixture.newServiceUnderTest()

        templates.forEach { template ->
            val concreteUrl = template.rawQuery
                .replace("<operation>", "write_file")
                .replace("<name>", "path")
                .replace("<value>", "tasks/note.md")
                .replace("<text>", "hello")
                .replace("<id>", "prt_00000001")
                .replace("<n>", "1")
                .replace("<draft digest>", "a".repeat(64))
            val parsed = service.parseUrlQuery("https://relay.example/s?t=cap_token$concreteUrl")
            assertTrue(
                "Expected emitted template ${template.rawQuery} to parse cleanly, got $parsed",
                parsed is CommandParseResult.Parsed,
            )
        }
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `privacy - command results contain no draft content in exception path`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        val secretContent = "TOP_SECRET_DRAFT_CONTENT_7391"

        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/secret.md")
        service.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = secretContent)

        val refused = service.handle(session, command = "commit", seq = 4, hash = "wrong") as CommandResult.Refused
        assertFalse(refused.reason.contains(secretContent))
        assertFalse(refused.reason.contains("$DIRECTORY/secret.md"))
    }
}
