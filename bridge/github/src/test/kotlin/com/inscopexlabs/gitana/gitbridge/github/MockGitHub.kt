package com.inscopexlabs.gitana.gitbridge.github

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialStorePort
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors

/** One scripted answer. A null [status] drops the connection without answering. */
internal data class Reply(
    val status: Int?,
    val body: String = "{}",
    val headers: Map<String, String> = emptyMap(),
)

/** A request the mock received. */
internal data class Received(
    val method: String,
    val path: String,
    val query: String?,
    val headers: Map<String, String>,
    val body: String,
) {
    val line: String get() = "$method $path"
}

/** A mocked GitHub REST endpoint on loopback that answers from a script, in order. */
internal class MockGitHub : AutoCloseable {
    private val replies = ConcurrentLinkedQueue<Reply>()
    val received: MutableList<Received> = Collections.synchronizedList(mutableListOf())

    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)

    val baseUrl: String

    init {
        server.executor = executor
        server.createContext("/") { exchange ->
            received += Received(
                method = exchange.requestMethod,
                path = exchange.requestURI.rawPath,
                query = exchange.requestURI.rawQuery,
                headers = exchange.requestHeaders.entries.associate {
                    it.key.lowercase() to it.value.joinToString(",")
                },
                body = exchange.requestBody.readBytes().toString(Charsets.UTF_8),
            )
            val reply = replies.poll() ?: Reply(599, "unscripted request")
            val status = reply.status
            if (status != null) {
                reply.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
                val bytes = reply.body.toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1L else bytes.size.toLong())
                if (bytes.isNotEmpty()) exchange.responseBody.write(bytes)
            }
            exchange.close()
        }
        server.start()
        val host = server.address.address.hostAddress.let { if (':' in it) "[$it]" else it }
        baseUrl = "http://$host:${server.address.port}"
    }

    fun enqueue(vararg scripted: Reply) {
        replies.addAll(scripted)
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }
}

/** Hands out a fake token and keeps the buffer so tests can check it was cleared. */
internal class FakeCredentials : CredentialStorePort {
    var lastBuffer: CharArray? = null

    override fun <T> withGitHubToken(block: (CharArray) -> T): T {
        val buffer = TOKEN.toCharArray()
        lastBuffer = buffer
        return block(buffer)
    }

    override fun verify(credentialClass: CredentialClass, presented: CharArray): Boolean = false

    override fun revoke(credentialClass: CredentialClass) = Unit

    companion object {
        const val TOKEN: String = "test-token-not-real"
    }
}
