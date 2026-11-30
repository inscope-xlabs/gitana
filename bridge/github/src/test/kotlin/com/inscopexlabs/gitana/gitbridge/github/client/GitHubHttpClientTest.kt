package com.inscopexlabs.gitana.gitbridge.github.client

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.github.FakeCredentials
import com.inscopexlabs.gitana.gitbridge.github.MockGitHub
import com.inscopexlabs.gitana.gitbridge.github.Reply
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GitHubHttpClientTest {

    @Test
    fun cancellingAnInFlightReadAbortsItPromptly() = assertCancelAborts(
        GitHubRequest(GitHubMethod.GET, "/slow"),
    )

    @Test
    fun cancellingAnInFlightWriteAbortsItPromptly() = assertCancelAborts(
        GitHubRequest(GitHubMethod.PUT, "/slow", body = "{}", mutating = true),
    )

    @Test
    fun cancellingWhileTheConnectionOpensSendsNothing() = runTest {
        MockGitHub().use { github ->
            val client = GitHubHttpClient(FakeCredentials(), baseUrl = github.baseUrl)
            val original = ProxySelector.getDefault()
            withContext(Dispatchers.Default) {
                lateinit var call: Deferred<GitHubResponse>
                var selected = false
                // The platform asks for a proxy while it opens the connection.
                ProxySelector.setDefault(object : ProxySelector() {
                    override fun select(uri: URI): List<Proxy> {
                        selected = true
                        call.cancel()
                        return listOf(Proxy.NO_PROXY)
                    }

                    override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) = Unit
                })
                try {
                    call = async(start = CoroutineStart.LAZY) {
                        client.send(
                            GitHubRequest(GitHubMethod.PUT, "/never", body = "{}", mutating = true),
                        )
                    }
                    call.start()
                    withTimeout(5_000) { call.join() }
                } finally {
                    ProxySelector.setDefault(original)
                }
                assertTrue(selected)
                assertTrue(call.isCancelled)
                // Allow a wrongly sent request time to arrive.
                delay(300)
                assertTrue(github.received.isEmpty())
            }
        }
    }

    @Test
    fun anUnauthorizedWriteStillReturnsItsStatus() = runTest {
        MockGitHub().use { github ->
            github.enqueue(Reply(401, "{}", mapOf("WWW-Authenticate" to "Bearer")))

            val response = client(github.baseUrl).send(
                GitHubRequest(GitHubMethod.POST, "/write", body = "{}", mutating = true),
            )

            assertEquals(401, response.status)
        }
    }

    @Test
    fun redirectsAreNotFollowed() = runTest {
        MockGitHub().use { github ->
            github.enqueue(Reply(301, headers = mapOf("Location" to "/elsewhere")))

            val response = client(github.baseUrl).send(GitHubRequest(GitHubMethod.GET, "/moved"))

            assertEquals(301, response.status)
            assertEquals(1, github.received.size)
        }
    }

    @Test
    fun anOversizedResponseIsRefused() = runTest {
        MockGitHub().use { github ->
            github.enqueue(Reply(200, "0123456789"))
            val client = GitHubHttpClient(
                FakeCredentials(),
                maxResponseBytes = 4,
                baseUrl = github.baseUrl,
                ioDispatcher = UnconfinedTestDispatcher(),
            )
            try {
                client.send(GitHubRequest(GitHubMethod.GET, "/big"))
                fail("Expected a failure")
            } catch (e: GitHubFailure) {
                assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, e.error.code)
            }
        }
    }

    @Test
    fun anUnreachableHostIsARetryableFailureThatWasNeverDispatched() = runTest {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        try {
            client("http://127.0.0.1:$port").send(
                GitHubRequest(GitHubMethod.POST, "/write", body = "{}", mutating = true),
            )
            fail("Expected a failure")
        } catch (e: GitHubFailure) {
            assertEquals(ErrorCode.UPSTREAM_UNAVAILABLE, e.error.code)
            assertTrue(e.error.retryable)
            assertTrue(!e.dispatched)
        }
    }

    @Test
    fun queryAndPathComponentsArePercentEncoded() {
        assertEquals("a%20b%26c", encodeQueryComponent("a b&c"))
        assertEquals("dir/a%20b/%23x", encodePathSegments("dir/a b/#x"))
    }

    @Test
    fun jsonAccessorsReturnNullForUnexpectedShapes() {
        assertEquals(null, GitHubJson.parseObject("[]"))
        assertEquals(null, GitHubJson.parseArray("{"))
        val source = GitHubJson.parseObject("""{"n":"x","s":1}""")!!
        assertEquals(null, GitHubJson.int(source, "n"))
        assertEquals(null, GitHubJson.string(source, "s"))
        assertEquals(null, GitHubJson.obj(source, "missing"))
    }

    private fun client(baseUrl: String) = GitHubHttpClient(
        FakeCredentials(),
        baseUrl = baseUrl,
        ioDispatcher = UnconfinedTestDispatcher(),
    )

    /** Uses a server that accepts the request and never answers, with a real IO dispatcher. */
    private fun assertCancelAborts(request: GitHubRequest) = runTest {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val received = CountDownLatch(1)
            val socket = AtomicReference<Socket?>()
            thread(isDaemon = true) {
                runCatching {
                    val accepted = server.accept()
                    socket.set(accepted)
                    accepted.getInputStream().read()
                    received.countDown()
                }
            }
            val client = GitHubHttpClient(
                FakeCredentials(),
                readTimeoutMillis = 30_000,
                baseUrl = "http://127.0.0.1:${server.localPort}",
            )
            try {
                // Real time: the point is that cancellation beats the read timeout.
                withContext(Dispatchers.Default) {
                    val call = async(Dispatchers.Default) { client.send(request) }
                    assertTrue(received.await(5, TimeUnit.SECONDS))
                    delay(200)
                    withTimeout(5_000) { call.cancelAndJoin() }
                    try {
                        call.await()
                        fail("Expected cancellation")
                    } catch (_: CancellationException) {
                        // Expected: not mapped to a transport failure.
                    }
                }
            } finally {
                socket.get()?.close()
            }
        }
    }
}
