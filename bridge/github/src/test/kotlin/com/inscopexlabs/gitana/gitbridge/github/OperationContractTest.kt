package com.inscopexlabs.gitana.gitbridge.github

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolArguments
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plan C1 acceptance: mocked-REST contract tests for success, 409 conflict and
 * 429 for each of the six operations.
 */
class OperationContractTest {
    private val github = MockGitHub()
    private val fixture = AdapterFixture(github)

    @After
    fun tearDown() = github.close()

    // list_branches

    @Test
    fun listBranchesSucceeds() = runTest {
        github.enqueue(Reply(200, """[{"name":"main"},{"name":"dev"}]"""))

        val result = fixture.execute(ToolOperation.LIST_BRANCHES, LIST)

        assertEquals(ToolResult.BranchList(listOf("main", "dev"), hasMore = false), result)
        assertRequests("GET /repos/example-org/sandbox/branches")
        assertEquals("per_page=100&page=1", github.received.single().query?.sortedPerPageFirst())
    }

    @Test
    fun listBranchesReportsConflict() = runTest {
        github.enqueue(CONFLICT)
        assertConflict(ToolOperation.LIST_BRANCHES, LIST)
        assertRequests("GET /repos/example-org/sandbox/branches")
    }

    @Test
    fun listBranchesRetriesAfter429() = runTest {
        github.enqueue(limited(), Reply(200, """[{"name":"main"}]"""))

        val result = fixture.execute(ToolOperation.LIST_BRANCHES, LIST)

        assertEquals(ToolResult.BranchList(listOf("main"), hasMore = false), result)
        assertEquals(listOf(7_000L), fixture.waits)
    }

    @Test
    fun listBranchesGivesUpOnPersistent429() = runTest {
        assertExhausted(ToolOperation.LIST_BRANCHES, LIST)
    }

    // read_file

    @Test
    fun readFileSucceeds() = runTest {
        github.enqueue(Reply(200, """{"type":"file","sha":"f1","encoding":"base64","content":"aGVs\nbG8="}"""))

        val result = fixture.execute(ToolOperation.READ_FILE, READ)

        assertEquals(ToolResult.FileContent("docs/hello.md", "main", "f1", "hello"), result)
        assertRequests("GET /repos/example-org/sandbox/contents/docs/hello.md")
        assertEquals("ref=main", github.received.single().query)
    }

    @Test
    fun readFileReportsConflict() = runTest {
        github.enqueue(CONFLICT)
        assertConflict(ToolOperation.READ_FILE, READ)
        assertEquals(1, github.received.size)
    }

    @Test
    fun readFileRetriesAfter429() = runTest {
        github.enqueue(limited(), Reply(200, """{"type":"file","sha":"f1","encoding":"base64","content":""}"""))

        val result = fixture.execute(ToolOperation.READ_FILE, READ)

        assertEquals(ToolResult.FileContent("docs/hello.md", "main", "f1", ""), result)
        assertEquals(listOf(7_000L), fixture.waits)
    }

    @Test
    fun readFileGivesUpOnPersistent429() = runTest {
        assertExhausted(ToolOperation.READ_FILE, READ)
    }

    // create_branch

    @Test
    fun createBranchSucceeds() = runTest {
        github.enqueue(BASE_HEAD, BRANCH_CREATED)

        val result = fixture.execute(ToolOperation.CREATE_BRANCH, BRANCH)

        assertEquals(ToolResult.BranchCreated("refs/heads/agent/t1", "c1"), result)
        assertRequests(
            "GET /repos/example-org/sandbox/commits/main",
            "POST /repos/example-org/sandbox/git/refs",
        )
        assertEquals("""{"ref":"refs/heads/agent/t1","sha":"c1"}""", github.received[1].body)
    }

    @Test
    fun createBranchReportsConflict() = runTest {
        github.enqueue(BASE_HEAD, CONFLICT)
        assertConflict(ToolOperation.CREATE_BRANCH, BRANCH)
        assertEquals(2, github.received.size)
    }

    @Test
    fun createBranchRetriesAfter429() = runTest {
        github.enqueue(BASE_HEAD, limited(), BASE_HEAD, BRANCH_CREATED)

        val result = fixture.execute(ToolOperation.CREATE_BRANCH, BRANCH)

        assertEquals(ToolResult.BranchCreated("refs/heads/agent/t1", "c1"), result)
        assertEquals(listOf(7_000L), fixture.waits)
    }

    @Test
    fun createBranchGivesUpOnPersistent429() = runTest {
        assertExhausted(ToolOperation.CREATE_BRANCH, BRANCH, BASE_HEAD)
    }

    // write_file

    @Test
    fun writeFileCreatesAMissingFile() = runTest {
        github.enqueue(MISSING, COMMITTED)

        val result = fixture.execute(ToolOperation.WRITE_FILE, WRITE)

        assertEquals(ToolResult.FileWritten("docs/hello.md", "c2"), result)
        assertRequests(
            "GET /repos/example-org/sandbox/contents/docs/hello.md",
            "PUT /repos/example-org/sandbox/contents/docs/hello.md",
        )
        assertEquals(
            """{"message":"write","content":"aGVsbG8=","branch":"agent/t1"}""",
            github.received[1].body,
        )
    }

    @Test
    fun writeFileUpdatesWithTheCurrentSha() = runTest {
        github.enqueue(EXISTING, COMMITTED)

        fixture.execute(ToolOperation.WRITE_FILE, WRITE)

        assertTrue(github.received[1].body.contains(""""sha":"f1""""))
    }

    @Test
    fun writeFileReportsConflictWithoutRetrying() = runTest {
        github.enqueue(EXISTING, CONFLICT)
        assertConflict(ToolOperation.WRITE_FILE, WRITE)
        assertEquals(2, github.received.size)
    }

    @Test
    fun writeFileRetriesAfter429() = runTest {
        github.enqueue(EXISTING, limited(), EXISTING, COMMITTED)

        val result = fixture.execute(ToolOperation.WRITE_FILE, WRITE)

        assertEquals(ToolResult.FileWritten("docs/hello.md", "c2"), result)
        assertEquals(listOf(7_000L), fixture.waits)
    }

    @Test
    fun writeFileGivesUpOnPersistent429() = runTest {
        assertExhausted(ToolOperation.WRITE_FILE, WRITE, EXISTING)
    }

    // delete_file

    @Test
    fun deleteFileSucceeds() = runTest {
        github.enqueue(EXISTING, COMMITTED)

        val result = fixture.execute(ToolOperation.DELETE_FILE, DELETE)

        assertEquals(ToolResult.FileDeleted("docs/hello.md", "c2"), result)
        assertRequests(
            "GET /repos/example-org/sandbox/contents/docs/hello.md",
            "DELETE /repos/example-org/sandbox/contents/docs/hello.md",
        )
        assertEquals("""{"message":"delete","sha":"f1","branch":"agent/t1"}""", github.received[1].body)
    }

    @Test
    fun deleteFileReportsConflictWithoutRetrying() = runTest {
        github.enqueue(EXISTING, CONFLICT)
        assertConflict(ToolOperation.DELETE_FILE, DELETE)
        assertEquals(2, github.received.size)
    }

    @Test
    fun deleteFileRetriesAfter429() = runTest {
        github.enqueue(EXISTING, limited(), EXISTING, COMMITTED)

        val result = fixture.execute(ToolOperation.DELETE_FILE, DELETE)

        assertEquals(ToolResult.FileDeleted("docs/hello.md", "c2"), result)
        assertEquals(listOf(7_000L), fixture.waits)
    }

    @Test
    fun deleteFileGivesUpOnPersistent429() = runTest {
        assertExhausted(ToolOperation.DELETE_FILE, DELETE, EXISTING)
    }

    // create_pull_request

    @Test
    fun createPullRequestSucceeds() = runTest {
        github.enqueue(NO_PULLS, PULL_CREATED)

        val result = fixture.execute(ToolOperation.CREATE_PULL_REQUEST, PULL)

        assertEquals(ToolResult.PullRequestCreated(5, "https://example.invalid/pull/5"), result)
        assertRequests(
            "GET /repos/example-org/sandbox/pulls",
            "POST /repos/example-org/sandbox/pulls",
        )
        assertEquals(
            """{"title":"Title","head":"example-org:agent/t1","base":"main"}""",
            github.received[1].body,
        )
    }

    @Test
    fun createPullRequestReturnsAnEquivalentOpenOne() = runTest {
        github.enqueue(Reply(200, "[${PULL_CREATED.body}]"))

        val result = fixture.execute(ToolOperation.CREATE_PULL_REQUEST, PULL)

        assertTrue((result as ToolResult.PullRequestCreated).alreadyExisted)
        assertEquals(1, github.received.size)
    }

    @Test
    fun createPullRequestReportsConflict() = runTest {
        github.enqueue(NO_PULLS, CONFLICT)
        assertConflict(ToolOperation.CREATE_PULL_REQUEST, PULL)
        assertEquals(2, github.received.size)
    }

    @Test
    fun createPullRequestRetriesAfter429() = runTest {
        github.enqueue(NO_PULLS, limited(), NO_PULLS, PULL_CREATED)

        val result = fixture.execute(ToolOperation.CREATE_PULL_REQUEST, PULL)

        assertEquals(5, (result as ToolResult.PullRequestCreated).number)
        assertEquals(listOf(7_000L), fixture.waits)
    }

    @Test
    fun createPullRequestGivesUpOnPersistent429() = runTest {
        assertExhausted(ToolOperation.CREATE_PULL_REQUEST, PULL, NO_PULLS)
    }

    // Cross-operation behaviour

    @Test
    fun requestsCarryThePinnedHeadersAndClearTheToken() = runTest {
        github.enqueue(Reply(200, "[]"))

        fixture.execute(ToolOperation.LIST_BRANCHES, LIST)

        val headers = github.received.single().headers
        assertEquals("Bearer ${FakeCredentials.TOKEN}", headers["authorization"])
        assertEquals(GitHubApiVersion.HEADER_VALUE, headers["x-github-api-version"])
        assertTrue(fixture.credentials.lastBuffer!!.all { it == '\u0000' })
    }

    @Test
    fun aRetryThatWouldOutliveTheDeadlineIsRefused() = runTest {
        github.enqueue(limited())

        val error = fixture.failureOf(ToolOperation.LIST_BRANCHES, LIST, lifetimeMillis = 6_999L)

        assertEquals(ErrorCode.RATE_LIMITED, error.code)
        assertTrue(fixture.waits.isEmpty())
    }

    @Test
    fun malformedRepositoryIsRejectedBeforeAnyCall() = runTest {
        val error = fixture.failureOf(ToolOperation.LIST_BRANCHES, ListBranchesArgs("not-a-repo"))

        assertEquals(ErrorCode.VALIDATION_FAILED, error.code)
        assertTrue(github.received.isEmpty())
    }

    @Test
    fun mismatchedArgumentsAreRejectedBeforeAnyCall() = runTest {
        val error = fixture.failureOf(ToolOperation.WRITE_FILE, LIST)

        assertEquals(ErrorCode.VALIDATION_FAILED, error.code)
        assertTrue(github.received.isEmpty())
    }

    @Test
    fun errorMessagesNeverCopyTheUpstreamBodyOrToken() = runTest {
        github.enqueue(Reply(409, """{"message":"secret upstream detail"}"""))

        val error = fixture.failureOf(ToolOperation.READ_FILE, READ)

        assertFalse(error.message.contains("secret upstream detail"))
        assertFalse(error.message.contains(FakeCredentials.TOKEN))
    }

    // Writes and unknown outcomes (RTB-43, RTB-44)

    @Test
    fun aServerErrorOnTheWriteIsUnknownAndNotReplayed() = runTest {
        github.enqueue(EXISTING, Reply(502))
        assertUnknown(ToolOperation.WRITE_FILE, WRITE, expectedRequests = 2)
    }

    @Test
    fun aLostAcknowledgementOnEveryWriteIsUnknownAndNotReplayed() = runTest {
        val cases = listOf(
            Triple(ToolOperation.CREATE_BRANCH, BRANCH as ToolArguments, BASE_HEAD),
            Triple(ToolOperation.WRITE_FILE, WRITE, EXISTING),
            Triple(ToolOperation.DELETE_FILE, DELETE, EXISTING),
            Triple(ToolOperation.CREATE_PULL_REQUEST, PULL, NO_PULLS),
        )
        for ((operation, arguments, preRead) in cases) {
            github.received.clear()
            github.enqueue(preRead, Reply(null))
            assertUnknown(operation, arguments, expectedRequests = 2)
        }
    }

    @Test
    fun anUnreadableWriteResponseIsUnknown() = runTest {
        github.enqueue(EXISTING, Reply(200, "not json"))
        assertUnknown(ToolOperation.WRITE_FILE, WRITE, expectedRequests = 2)
    }

    @Test
    fun anOversizedWriteResponseIsUnknown() = runTest {
        github.enqueue(EXISTING, Reply(200, "x".repeat(4 * 1024 * 1024 + 1)))
        assertUnknown(ToolOperation.WRITE_FILE, WRITE, expectedRequests = 2)
    }

    @Test
    fun aFailedPreReadIsRetriedBecauseNothingWasWritten() = runTest {
        github.enqueue(Reply(503), EXISTING, COMMITTED)

        val result = fixture.execute(ToolOperation.WRITE_FILE, WRITE)

        assertEquals(ToolResult.FileWritten("docs/hello.md", "c2"), result)
    }

    @Test
    fun anUnreadablePreReadIsNotReportedAsAnUnknownWrite() = runTest {
        repeat(5) { github.enqueue(Reply(200, "not json")) }

        val error = fixture.failureOf(ToolOperation.WRITE_FILE, WRITE)

        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, error.code)
        assertTrue(github.received.all { it.method == "GET" })
    }

    @Test
    fun aDroppedPreReadIsNotReportedAsAnUnknownWrite() = runTest {
        repeat(20) { github.enqueue(Reply(null)) }

        val error = fixture.failureOf(ToolOperation.DELETE_FILE, DELETE)

        assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, error.code)
        assertTrue(github.received.all { it.method == "GET" })
    }

    // Documented edge cases (plan C1, RTB-T19)

    @Test
    fun anEmptyRepositoryListsNoBranches() = runTest {
        github.enqueue(Reply(200, "[]"))

        val result = fixture.execute(ToolOperation.LIST_BRANCHES, LIST)

        assertEquals(ToolResult.BranchList(emptyList(), hasMore = false), result)
    }

    @Test
    fun branchListingFollowsPagesAndReportsMore() = runTest {
        repeat(10) { page -> github.enqueue(Reply(200, """[{"name":"b$page"}]""")) }

        val result = fixture.execute(ToolOperation.LIST_BRANCHES, ListBranchesArgs(REPO, perPage = 1))

        val list = result as ToolResult.BranchList
        assertEquals(10, list.branches.size)
        assertTrue(list.hasMore)
    }

    @Test
    fun unreadableFilesProduceTypedErrors() = runTest {
        val cases = listOf(
            MISSING to ErrorCode.NOT_FOUND,
            Reply(200, """{"type":"submodule","sha":"f1"}""") to ErrorCode.UNSUPPORTED_CONTENT,
            Reply(200, """{"type":"file","sha":"f1","encoding":"base64","content":"//4="}""") to
                ErrorCode.UNSUPPORTED_CONTENT,
            Reply(200, """{"type":"file","sha":"f1","encoding":"none","content":""}""") to
                ErrorCode.PAYLOAD_TOO_LARGE,
        )
        for ((reply, code) in cases) {
            github.enqueue(reply)
            assertEquals(code, fixture.failureOf(ToolOperation.READ_FILE, READ).code)
        }
    }

    @Test
    fun oversizedContentIsRejectedBeforeAnyCall() = runTest {
        val args = WRITE.copy(content = "x".repeat(2 * 1024 * 1024 + 1))

        val error = fixture.failureOf(ToolOperation.WRITE_FILE, args)

        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, error.code)
        assertTrue(github.received.isEmpty())
    }

    @Test
    fun deletingAMissingFileSendsNoDelete() = runTest {
        github.enqueue(MISSING)

        val error = fixture.failureOf(ToolOperation.DELETE_FILE, DELETE)

        assertEquals(ErrorCode.NOT_FOUND, error.code)
        assertEquals(1, github.received.size)
    }

    @Test
    fun aMissingBaseBranchCreatesNothing() = runTest {
        github.enqueue(MISSING)

        val error = fixture.failureOf(ToolOperation.CREATE_BRANCH, BRANCH)

        assertEquals(ErrorCode.NOT_FOUND, error.code)
        assertEquals(1, github.received.size)
    }

    @Test
    fun anInvalidPullRequestHeadIsRejectedBeforeAnyCall() = runTest {
        for (head in listOf("bad..name", "owner_x:branch")) {
            val error = fixture.failureOf(ToolOperation.CREATE_PULL_REQUEST, PULL.copy(head = head))
            assertEquals(ErrorCode.VALIDATION_FAILED, error.code)
        }
        assertTrue(github.received.isEmpty())
    }

    @Test
    fun aServerErrorWithRetryAfterOnAnyWriteIsNotReplayed() = runTest {
        val cases = listOf(
            Triple(ToolOperation.CREATE_BRANCH, BRANCH as ToolArguments, BASE_HEAD),
            Triple(ToolOperation.WRITE_FILE, WRITE, EXISTING),
            Triple(ToolOperation.DELETE_FILE, DELETE, EXISTING),
            Triple(ToolOperation.CREATE_PULL_REQUEST, PULL, NO_PULLS),
        )
        for ((operation, arguments, preRead) in cases) {
            github.received.clear()
            github.enqueue(preRead, Reply(503, headers = mapOf("Retry-After" to "1")))
            assertUnknown(operation, arguments, expectedRequests = 2)
        }
    }

    @Test
    fun aDirectoryIsUnsupportedContentAndNothingIsWritten() = runTest {
        val cases = listOf(
            ToolOperation.READ_FILE to READ,
            ToolOperation.WRITE_FILE to WRITE,
            ToolOperation.DELETE_FILE to DELETE,
        )
        for ((operation, arguments) in cases) {
            github.received.clear()
            github.enqueue(Reply(200, """[{"name":"a"}]"""))
            assertEquals(ErrorCode.UNSUPPORTED_CONTENT, fixture.failureOf(operation, arguments).code)
            assertEquals(listOf("GET"), github.received.map { it.method })
        }
    }

    @Test
    fun aTruncatedBranchListReportsMore() = runTest {
        var next = 0
        for (size in listOf(30, 30, 30, 20)) {
            github.enqueue(Reply(200, List(size) { """{"name":"b${next++}"}""" }.joinToString(",", "[", "]")))
        }

        val result = fixture.execute(ToolOperation.LIST_BRANCHES, ListBranchesArgs(REPO, perPage = 30))

        val list = result as ToolResult.BranchList
        assertEquals(100, list.branches.size)
        assertTrue(list.hasMore)
    }

    @Test
    fun cancellingDuringBackoffStopsFurtherRequests() = runTest {
        github.enqueue(limited())
        // The real wait is used here, so this runs in real time.
        val adapter = GitHubAdapter(
            GitHubHttpClient(FakeCredentials(), baseUrl = github.baseUrl),
        )
        withContext(Dispatchers.Default) {
            val now = System.currentTimeMillis()
            val call = async {
                adapter.execute(
                    RequestEnvelope(
                        contractVersion = ContractVersion.CURRENT,
                        requestId = "request-1",
                        issuedAtMillis = now,
                        expiresAtMillis = now + 300_000L,
                        principal = Principal("tester", TransportKind.LOCALHOST),
                        operation = ToolOperation.LIST_BRANCHES,
                        arguments = LIST,
                    ),
                )
            }
            withTimeout(5_000) { while (github.received.isEmpty()) delay(10) }
            delay(300)
            withTimeout(3_000) { call.cancelAndJoin() }
            assertTrue(call.isCancelled)
        }
        assertEquals(1, github.received.size)
    }

    // Rate limits and upstream errors (plan C2)

    @Test
    fun aLongRetryAfterIsCappedAtTheMaximumBackoff() = runTest {
        github.enqueue(Reply(403, headers = mapOf("Retry-After" to "3600")), Reply(200, "[]"))

        fixture.execute(ToolOperation.LIST_BRANCHES, LIST)

        assertEquals(listOf(60_000L), fixture.waits)
    }

    @Test
    fun noRetryIsSentAtTheDeadline() = runTest {
        github.enqueue(limited(), Reply(200, "[]"))

        val error = fixture.failureOf(ToolOperation.LIST_BRANCHES, LIST, lifetimeMillis = 7_000L)

        assertEquals(ErrorCode.RATE_LIMITED, error.code)
        assertEquals(1, github.received.size)
    }

    @Test
    fun noRetryIsSentWhenTheWaitOverrunsTheDeadline() = runTest {
        github.enqueue(EXISTING, limited(), EXISTING, COMMITTED)
        fixture.oversleepMillis = 60_000L

        val error = fixture.failureOf(ToolOperation.WRITE_FILE, WRITE, lifetimeMillis = 30_000L)

        assertEquals(ErrorCode.RATE_LIMITED, error.code)
        assertEquals(2, github.received.size)
    }

    @Test
    fun validationFailuresAndUnmappedStatusesAreSentOnce() = runTest {
        for ((status, code) in listOf(422 to ErrorCode.CONFLICT, 418 to ErrorCode.INTERNAL)) {
            github.received.clear()
            github.enqueue(EXISTING, Reply(status))
            assertEquals(code, fixture.failureOf(ToolOperation.WRITE_FILE, WRITE).code)
            assertEquals(2, github.received.size)
        }
        assertTrue(fixture.waits.isEmpty())
    }

    // Helpers

    private suspend fun assertConflict(operation: ToolOperation, arguments: ToolArguments) {
        val error = fixture.failureOf(operation, arguments)
        assertEquals(ErrorCode.CONFLICT, error.code)
        assertEquals(409, error.httpStatus)
        assertFalse(error.retryable)
        assertTrue(fixture.waits.isEmpty())
    }

    private suspend fun assertExhausted(
        operation: ToolOperation,
        arguments: ToolArguments,
        preRead: Reply? = null,
    ) {
        repeat(5) {
            if (preRead != null) github.enqueue(preRead)
            github.enqueue(limited())
        }
        val error = fixture.failureOf(operation, arguments)
        assertEquals(ErrorCode.RATE_LIMITED, error.code)
        assertEquals(429, error.httpStatus)
        assertTrue(error.retryable)
        assertEquals(List(4) { 7_000L }, fixture.waits)
        assertEquals(if (preRead == null) 5 else 10, github.received.size)
    }

    private suspend fun assertUnknown(
        operation: ToolOperation,
        arguments: ToolArguments,
        expectedRequests: Int,
    ) {
        val error = fixture.failureOf(operation, arguments)
        assertEquals(operation.wireName, ErrorCode.OUTCOME_UNKNOWN, error.code)
        assertEquals(ExecutionState.OUTCOME_UNKNOWN, error.executionState)
        assertFalse(error.retryable)
        assertEquals(operation.wireName, expectedRequests, github.received.size)
    }

    private fun assertRequests(vararg lines: String) =
        assertEquals(lines.toList(), github.received.map { it.line })

    private fun String.sortedPerPageFirst(): String =
        split('&').sortedByDescending { it.startsWith("per_page") }.joinToString("&")

    private fun limited() = Reply(429, headers = mapOf("Retry-After" to "7"))

    private companion object {
        const val REPO = "Example-Org/Sandbox"
        val LIST = ListBranchesArgs(REPO)
        val READ = ReadFileArgs(REPO, "docs/hello.md", "main")
        val BRANCH = CreateBranchArgs(REPO, base = "main", newBranch = "agent/t1")
        val WRITE = WriteFileArgs(REPO, "docs/hello.md", "hello", "agent/t1", "write")
        val DELETE = DeleteFileArgs(REPO, "docs/hello.md", "agent/t1", "delete")
        val PULL = CreatePullRequestArgs(REPO, head = "agent/t1", base = "main", title = "Title")

        val CONFLICT = Reply(409)
        val MISSING = Reply(404)
        val EXISTING = Reply(200, """{"type":"file","sha":"f1"}""")
        val COMMITTED = Reply(200, """{"commit":{"sha":"c2"}}""")
        val BASE_HEAD = Reply(200, """{"sha":"c1"}""")
        val BRANCH_CREATED = Reply(201, """{"ref":"refs/heads/agent/t1","object":{"sha":"c1"}}""")
        val NO_PULLS = Reply(200, "[]")
        val PULL_CREATED = Reply(201, """{"number":5,"html_url":"https://example.invalid/pull/5"}""")
    }
}
