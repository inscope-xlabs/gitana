package com.inscopexlabs.gitana.gitbridge.github

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubFailure
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubHttpClient
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubMethod
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubRequest
import com.inscopexlabs.gitana.gitbridge.github.client.RateLimitHandler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GitHubResourceLimitsB10Test {
    private val github = MockGitHub()

    @After
    fun tearDown() = github.close()

    @Test
    fun `http client enforces 4 MiB response ceiling at exact limit and one byte above`() = runTest {
        val client = GitHubHttpClient(
            credentials = FakeCredentials(),
            resourceLimits = ResourceLimits.DEFAULT,
            baseUrl = github.baseUrl,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

        github.enqueue(
            Reply(200, "x".repeat(4_194_304)),
            Reply(200, "x".repeat(4_194_305)),
        )

        val exact = client.send(GitHubRequest(GitHubMethod.GET, "/repos/example-org/sandbox/branches"))
        assertEquals(4_194_304, exact.body.length)

        try {
            client.send(GitHubRequest(GitHubMethod.GET, "/repos/example-org/sandbox/branches"))
            fail("Expected GitHubFailure for response over 4 MiB")
        } catch (failure: GitHubFailure) {
            assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, failure.error.code)
        }
    }

    @Test
    fun `write file enforces 2 MiB request limit at exact boundary before HTTP call`() = runTest {
        val fixture = AdapterFixture(github)
        github.enqueue(
            Reply(200, """{"type":"file","sha":"f1"}"""),
            Reply(200, """{"commit":{"sha":"c2"}}"""),
        )

        val exact = fixture.execute(
            ToolOperation.WRITE_FILE,
            WriteFileArgs("Example-Org/Sandbox", "docs/exact.txt", "a".repeat(2_097_152), "agent/b10", "msg"),
        )
        assertTrue(exact is ToolResult.FileWritten)
        assertEquals(2, github.received.size)

        val error = fixture.failureOf(
            ToolOperation.WRITE_FILE,
            WriteFileArgs("Example-Org/Sandbox", "docs/over.txt", "a".repeat(2_097_153), "agent/b10", "msg"),
        )
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, error.code)
        assertEquals(2, github.received.size)
    }

    @Test
    fun `retry backoff respects pipeline execution deadlineMillis even when envelope expiry is distant`() = runTest {
        var now = 1_000_000L
        val waits = mutableListOf<Long>()
        val limits = DefaultResourceLimits(backoffMaxAttempts = 5, backoffInitialMillis = 1_000L, backoffMaxMillis = 60_000L)
        val adapter = GitHubAdapter(
            client = GitHubHttpClient(
                credentials = FakeCredentials(),
                resourceLimits = limits,
                baseUrl = github.baseUrl,
                ioDispatcher = UnconfinedTestDispatcher(),
            ),
            clock = { now },
            pause = { millis ->
                waits += millis
                now += millis
            },
            resourceLimits = limits,
        )

        github.enqueue(
            Reply(429, headers = mapOf("Retry-After" to "10")),
            Reply(200, "[]"),
        )

        val request = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "req-gh-deadline",
            issuedAtMillis = now,
            expiresAtMillis = now + 600_000L,
            principal = Principal("agent", TransportKind.LOCALHOST),
            operation = ToolOperation.LIST_BRANCHES,
            arguments = ListBranchesArgs("Example-Org/Sandbox"),
        )

        // Execution deadline is only 5s ahead, so 10s Retry-After cannot fit.
        try {
            adapter.execute(request, deadlineMillis = now + 5_000L)
            fail("Expected BridgeException when retry would exceed deadlineMillis")
        } catch (ex: BridgeException) {
            assertEquals(ErrorCode.RATE_LIMITED, ex.error.code)
        }
        assertTrue(waits.isEmpty())
        assertEquals(1, github.received.size)
    }

    @Test
    fun `rate limit handler factory preserves Appendix D backoff schedule`() {
        val handler = RateLimitHandler.from(ResourceLimits.DEFAULT) { 1.0 }
        assertEquals(1_000L, handler.delayMillis(1))
        assertEquals(2_000L, handler.delayMillis(2))
        assertEquals(4_000L, handler.delayMillis(3))
        assertEquals(8_000L, handler.delayMillis(4))
        assertTrue(handler.canRetry(attempt = 4, deadlineMillis = 10_000L, nowMillis = 0L))
        assertFalse(handler.canRetry(attempt = 5, deadlineMillis = 10_000L, nowMillis = 0L))
        assertEquals(60_000L, handler.delayMillis(attempt = 1, retryAfterSeconds = 120L))
    }

    @Test
    fun `rate limit handler fitsDeadline avoids signed Long overflow`() {
        val handler = RateLimitHandler.from(ResourceLimits.DEFAULT) { 1.0 }
        assertFalse(handler.fitsDeadline(delayMillis = 1_000L, deadlineMillis = Long.MAX_VALUE, nowMillis = Long.MAX_VALUE - 500L))
        assertTrue(handler.fitsDeadline(delayMillis = 499L, deadlineMillis = Long.MAX_VALUE, nowMillis = Long.MAX_VALUE - 500L))
        assertFalse(handler.fitsDeadline(delayMillis = 0L, deadlineMillis = 1_000L, nowMillis = 1_000L))
        assertTrue(handler.fitsDeadline(delayMillis = 0L, deadlineMillis = 1_000L, nowMillis = 999L))
    }

    @Test
    fun `read file rejects custom ResourceLimits response ceiling at limit plus one`() = runTest {
        val custom = DefaultResourceLimits(maxResponseBytes = 64L)
        val adapter = GitHubAdapter(
            client = GitHubHttpClient(
                credentials = FakeCredentials(),
                resourceLimits = ResourceLimits.DEFAULT,
                baseUrl = github.baseUrl,
                ioDispatcher = UnconfinedTestDispatcher(),
            ),
            resourceLimits = custom,
        )
        val sixtyFourBase64 = java.util.Base64.getEncoder().encodeToString("x".repeat(64).toByteArray())
        val sixtyFiveBase64 = java.util.Base64.getEncoder().encodeToString("x".repeat(65).toByteArray())
        github.enqueue(
            Reply(200, """{"type":"file","sha":"f1","encoding":"base64","content":"$sixtyFourBase64"}"""),
            Reply(200, """{"type":"file","sha":"f2","encoding":"base64","content":"$sixtyFiveBase64"}"""),
        )
        val envelope = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "req-read-custom",
            issuedAtMillis = 1_000L,
            expiresAtMillis = 300_000L,
            principal = Principal("agent", TransportKind.LOCALHOST),
            operation = ToolOperation.READ_FILE,
            arguments = ReadFileArgs("Example-Org/Sandbox", "a.txt", "main"),
        )

        val ok = adapter.execute(envelope)
        assertEquals(64, (ok as ToolResult.FileContent).content.length)

        try {
            adapter.execute(envelope)
            fail("Expected BridgeException for decoded file over 64 bytes")
        } catch (ex: BridgeException) {
            assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, ex.error.code)
        }
    }

    @Test
    fun `existing client, adapter, and rate limit handler observe live ResourceLimits updates`() = runTest {
        var currentLimits: ResourceLimits = ResourceLimits.DEFAULT
        val liveLimits = object : ResourceLimits {
            override val maxRequestBytes get() = currentLimits.maxRequestBytes
            override val maxResponseBytes get() = currentLimits.maxResponseBytes
            override val maxFrameBytes get() = currentLimits.maxFrameBytes
            override val maxInFlightOperations get() = currentLimits.maxInFlightOperations
            override val maxLocalHttpConcurrency get() = currentLimits.maxLocalHttpConcurrency
            override val localRateLimitPerMinute get() = currentLimits.localRateLimitPerMinute
            override val localRateLimitGlobalPerMinute get() = currentLimits.localRateLimitGlobalPerMinute
            override val localRateLimitHealthPerMinute get() = currentLimits.localRateLimitHealthPerMinute
            override val localRateLimitFailedAuthPerMinute get() = currentLimits.localRateLimitFailedAuthPerMinute
            override val localRateSessionBucketsMax get() = currentLimits.localRateSessionBucketsMax
            override val localRateSessionIdleMillis get() = currentLimits.localRateSessionIdleMillis
            override val connectTimeoutMillis get() = currentLimits.connectTimeoutMillis
            override val githubRequestTimeoutMillis get() = currentLimits.githubRequestTimeoutMillis
            override val localRequestTimeoutMillis get() = currentLimits.localRequestTimeoutMillis
            override val relayApprovalWindowMillis get() = currentLimits.relayApprovalWindowMillis
            override val localApprovalWindowMillis get() = currentLimits.localApprovalWindowMillis
            override val executionTimeoutMillis get() = currentLimits.executionTimeoutMillis
            override val relayEndToEndDeadlineMillis get() = currentLimits.relayEndToEndDeadlineMillis
            override val localEndToEndDeadlineMillis get() = currentLimits.localEndToEndDeadlineMillis
            override val backoffInitialMillis get() = currentLimits.backoffInitialMillis
            override val backoffMaxMillis get() = currentLimits.backoffMaxMillis
            override val backoffMultiplier get() = currentLimits.backoffMultiplier
            override val backoffMaxAttempts get() = currentLimits.backoffMaxAttempts
        }
        val client = GitHubHttpClient(
            credentials = FakeCredentials(),
            resourceLimits = liveLimits,
            baseUrl = github.baseUrl,
            ioDispatcher = UnconfinedTestDispatcher(),
        )
        val adapter = GitHubAdapter(client = client, resourceLimits = liveLimits)
        val handler = RateLimitHandler.from(liveLimits) { 1.0 }

        assertTrue(handler.canRetry(attempt = 3, deadlineMillis = 10_000L, nowMillis = 0L))

        currentLimits = DefaultResourceLimits(
            maxRequestBytes = 32L,
            maxResponseBytes = 128L,
            backoffInitialMillis = 500L,
            backoffMaxMillis = 1_000L,
            backoffMaxAttempts = 2,
        )

        assertFalse(handler.canRetry(attempt = 2, deadlineMillis = 10_000L, nowMillis = 0L))
        assertEquals(500L, handler.delayMillis(1))

        val writeReq = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "req-live-write",
            issuedAtMillis = 1_000L,
            expiresAtMillis = 60_000L,
            principal = Principal("agent", TransportKind.LOCALHOST),
            operation = ToolOperation.WRITE_FILE,
            arguments = WriteFileArgs("Example-Org/Sandbox", "a.txt", "z".repeat(33), "agent/b10", "msg"),
        )
        try {
            adapter.execute(writeReq)
            fail("Expected updated maxRequestBytes ceiling to reject 33-byte write")
        } catch (ex: BridgeException) {
            assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, ex.error.code)
        }

        github.enqueue(Reply(200, "y".repeat(129)))
        try {
            client.send(GitHubRequest(GitHubMethod.GET, "/repos/example-org/sandbox/branches"))
            fail("Expected updated maxResponseBytes ceiling to reject 129-byte HTTP response")
        } catch (failure: GitHubFailure) {
            assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, failure.error.code)
        }
    }
}
