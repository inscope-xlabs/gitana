package com.inscopexlabs.gitana.gitbridge.github

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolArguments
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubHttpClient
import com.inscopexlabs.gitana.gitbridge.github.client.RateLimitHandler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.fail

/** The real adapter and HTTP client wired to a [MockGitHub], with a recorded, instant backoff. */
internal class AdapterFixture(val github: MockGitHub) {
    val credentials = FakeCredentials()
    val waits = mutableListOf<Long>()
    var now = 1_000_000L

    /** Extra time a wait takes, as when the device sleeps through it. */
    var oversleepMillis = 0L

    private val adapter = GitHubAdapter(
        client = GitHubHttpClient(
            credentials = credentials,
            baseUrl = github.baseUrl,
            ioDispatcher = UnconfinedTestDispatcher(),
        ),
        rateLimitHandler = RateLimitHandler(random = { 0.5 }),
        clock = { now },
        pause = { millis ->
            waits += millis
            now += millis + oversleepMillis
        },
    )

    suspend fun execute(
        operation: ToolOperation,
        arguments: ToolArguments,
        lifetimeMillis: Long = 300_000L,
    ) = adapter.execute(
        RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "request-1",
            issuedAtMillis = now,
            expiresAtMillis = now + lifetimeMillis,
            principal = Principal("tester", TransportKind.LOCALHOST),
            operation = operation,
            arguments = arguments,
        ),
    )

    suspend fun failureOf(
        operation: ToolOperation,
        arguments: ToolArguments,
        lifetimeMillis: Long = 300_000L,
    ): BridgeError {
        try {
            execute(operation, arguments, lifetimeMillis)
        } catch (e: BridgeException) {
            return e.error
        }
        fail("Expected a BridgeException")
        error("unreachable")
    }
}
