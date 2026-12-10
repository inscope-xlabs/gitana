// bridge/github/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/github/client/GitHubHttpClient.kt
package com.inscopexlabs.gitana.gitbridge.github.client

import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialStorePort
import com.inscopexlabs.gitana.gitbridge.github.GitHubApiVersion
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** HTTP methods the GitHub adapter is permitted to use. */
enum class GitHubMethod { GET, POST, PUT, DELETE }

/**
 * A request the adapter is allowed to send.
 *
 * The host is fixed by the transport; only the path and the query vary, and
 * the path is always built from an approved owner/repository record
 * (RTB-15).
 */
data class GitHubRequest(
    val method: GitHubMethod,
    val path: String,
    val query: Map<String, String> = emptyMap(),
    val body: String? = null,
    /** True when the request can change repository state. */
    val mutating: Boolean = false,
)

/**
 * A bounded response from GitHub.
 *
 * [body] holds response content and must never be logged (spec 10). Header
 * names are lower-cased so lookups are case-insensitive.
 */
data class GitHubResponse(
    val status: Int,
    val headers: Map<String, String>,
    val body: String,
) {
    /** True when the status is a 2xx success. */
    val isSuccessful: Boolean get() = status in 200..299
}

/**
 * The data source the operations call.
 *
 * Implementations are fixed to the GitHub host and never accept a
 * caller-supplied URL, host or method (RTB-15).
 */
interface GitHubTransport {

    /**
     * Sends [request] with the GitHub credential and returns the response.
     *
     * Cancelling a mutating call does not establish that nothing was written:
     * the caller must treat its outcome as unknown and reconcile (RTB-43).
     */
    suspend fun send(request: GitHubRequest): GitHubResponse
}

/**
 * Standard 1 – Stage 1: GitHub REST calls are performed over TLS against the
 *                       fixed GitHub host.
 * Standard 1 – Stage 2: The credential is obtained through the injected
 *                       [CredentialStorePort] inside the scope that owns the
 *                       plaintext, so no token is ever held as a field of this
 *                       class or as a parameter of an operation.
 * Standard 1 – Stage 3: Connect and read timeouts, the response-size
 *                       ceiling, unfollowed redirects, pre-dispatch failures
 *                       and post-dispatch failures are all mapped to typed
 *                       errors. The response body and the credential are
 *                       never logged.
 * Standard 2 – Stage 4: Blocking I/O runs on the injected IO dispatcher inside the
 *                       caller's scope, and cancelling the caller disconnects
 *                       the in-flight connection instead of waiting for a
 *                       timeout. A cancelled call ends in cancellation, never
 *                       in a mapped transport failure. Request bodies use
 *                       fixed-length streaming so the platform cannot replay
 *                       a write on its own (RTB-43). No ViewModel, Flow or
 *                       WorkManager applies to this module.
 * Standard 2 – Stage 5: The credential port, limits, base URL and dispatcher
 *                       are constructor-injected, so the client runs against
 *                       a mocked endpoint under test.
 *
 * Spec 7.1, 9.4, 10, RTB-15, RTB-43, RTB-54, RTB-58, `DV-RTB-TIMEOUT-CONNECT-S`,
 * `DV-RTB-TIMEOUT-GITHUB-S`, `DV-RTB-RESPONSE-MAX-BYTES`.
 */
class GitHubHttpClient private constructor(
    private val credentials: CredentialStorePort,
    private val connectTimeoutMillisProvider: () -> Int,
    private val readTimeoutMillisProvider: () -> Int,
    private val maxResponseBytesProvider: () -> Int,
    private val baseUrl: String,
    @Dispatcher(GitHubDispatcher.IO)
    private val ioDispatcher: CoroutineDispatcher,
) : GitHubTransport {

    constructor(
        credentials: CredentialStorePort,
        connectTimeoutMillis: Int = CONNECT_TIMEOUT_MILLIS,
        readTimeoutMillis: Int = READ_TIMEOUT_MILLIS,
        maxResponseBytes: Int = MAX_RESPONSE_BYTES,
        baseUrl: String = BASE_URL,
        @Dispatcher(GitHubDispatcher.IO)
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        credentials = credentials,
        connectTimeoutMillisProvider = { connectTimeoutMillis },
        readTimeoutMillisProvider = { readTimeoutMillis },
        maxResponseBytesProvider = { maxResponseBytes },
        baseUrl = baseUrl,
        ioDispatcher = ioDispatcher,
    )

    constructor(
        credentials: CredentialStorePort,
        resourceLimits: ResourceLimits,
        baseUrl: String = BASE_URL,
        @Dispatcher(GitHubDispatcher.IO)
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        credentials = credentials,
        connectTimeoutMillisProvider = {
            resourceLimits.connectTimeoutMillis
                .coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        },
        readTimeoutMillisProvider = {
            resourceLimits.githubRequestTimeoutMillis
                .coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        },
        maxResponseBytesProvider = {
            resourceLimits.maxResponseBytes
                .coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        },
        baseUrl = baseUrl,
        ioDispatcher = ioDispatcher,
    )

    override suspend fun send(request: GitHubRequest): GitHubResponse =
        withContext(ioDispatcher) {
            val call = coroutineContext.job
            val inFlight = AtomicReference<HttpURLConnection?>()
            // Blocking socket reads ignore coroutine cancellation, so this
            // child aborts the connection as soon as the call is cancelled.
            val canceller = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    inFlight.getAndSet(null)?.disconnect()
                }
            }
            try {
                credentials.withGitHubToken { token ->
                    try {
                        execute(request, token, call, inFlight)
                    } finally {
                        // The credential is only valid inside the vault's
                        // scope (CredentialStorePort), so the buffer is
                        // cleared as soon as the call returns (RTB-55).
                        token.fill('\u0000')
                    }
                }
            } finally {
                canceller.cancel()
            }
        }

    /**
     * Performs one request. Blocking by design: it runs on the IO
     * dispatcher, which is what lets the credential scope stay synchronous.
     */
    private fun execute(
        request: GitHubRequest,
        token: CharArray,
        call: Job,
        inFlight: AtomicReference<HttpURLConnection?>,
    ): GitHubResponse {
        val body = request.body?.toByteArray(StandardCharsets.UTF_8)
        val connection = openConnection(request, token, body?.size)
        inFlight.set(connection)
        var dispatched = false
        return try {
            // Nothing is sent for a call that is already cancelled.
            call.ensureActive()
            // A disconnect has no effect while the connection is still being
            // opened, so cancellation is checked again once it is open.
            connection.connect()
            call.ensureActive()
            if (body == null) {
                dispatched = true
            } else {
                connection.outputStream.use { stream ->
                    call.ensureActive()
                    // From the first body byte on, GitHub may have the
                    // request, so any later failure counts as dispatched.
                    dispatched = true
                    stream.write(body)
                }
            }
            val status = connection.responseCode
            val headers = readHeaders(connection)
            val responseBody = try {
                readBoundedBody(connection, status)
            } catch (tooLarge: GitHubFailure) {
                // An unread answer to a write that GitHub may have applied
                // leaves its outcome unknown (RTB-43).
                val mayHaveApplied =
                    status < HTTP_REDIRECT || status >= HTTP_SERVER_ERROR
                if (request.mutating && mayHaveApplied) throw unknownOutcome()
                throw tooLarge
            }
            GitHubResponse(status = status, headers = headers, body = responseBody)
        } catch (e: IOException) {
            // An abort caused by cancellation is not a transport failure.
            call.ensureActive()
            throw transportFailure(e, dispatched, request.mutating)
        } finally {
            connection.disconnect()
        }
    }

    /** Opens a connection that is pinned to the GitHub host. */
    private fun openConnection(
        request: GitHubRequest,
        token: CharArray,
        bodyLength: Int?,
    ): HttpURLConnection {
        val connection = URL(baseUrl + request.path + queryString(request.query))
            .openConnection() as HttpURLConnection
        connection.requestMethod = request.method.name
        connection.connectTimeout = connectTimeoutMillisProvider()
        connection.readTimeout = readTimeoutMillisProvider()
        // Renamed repositories must never be followed implicitly (spec 7.2).
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("X-GitHub-Api-Version", GitHubApiVersion.HEADER_VALUE)
        connection.setRequestProperty("User-Agent", USER_AGENT)
        // The JDK requires the header value to be a String, so the token is
        // copied into an immutable String here. It cannot be zeroized; the
        // copy is therefore never logged and never retained (RTB-54, RTB-55).
        connection.setRequestProperty("Authorization", "Bearer " + String(token))
        if (bodyLength != null) {
            connection.doOutput = true
            // Streaming mode stops the platform from silently re-sending.
            connection.setFixedLengthStreamingMode(bodyLength)
            connection.setRequestProperty("Content-Type", "application/json")
        }
        return connection
    }

    /** Reads the response headers with lower-cased names. */
    private fun readHeaders(connection: HttpURLConnection): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        for ((name, values) in connection.headerFields) {
            val key = name?.lowercase() ?: continue
            if (values.isNullOrEmpty()) continue
            headers[key] = values.joinToString(",")
        }
        return headers
    }

    /**
     * Reads the response body, refusing to buffer more than
     * [maxResponseBytesProvider] bytes (spec 10).
     */
    private fun readBoundedBody(connection: HttpURLConnection, status: Int): String {
        val stream: InputStream? =
            if (status >= HTTP_BAD_REQUEST) connection.errorStream else connection.inputStream
        if (stream == null) return ""

        val maxResponseBytes = maxResponseBytesProvider()
        val declared = connection.getHeaderField("Content-Length")?.trim()?.toLongOrNull()
        if (declared != null && declared > maxResponseBytes) {
            throw GitHubFailure.payloadTooLarge(
                "GitHub response exceeds the $maxResponseBytes byte ceiling",
            )
        }

        val buffer = ByteArrayOutputStream()
        stream.use { input ->
            val chunk = ByteArray(CHUNK_SIZE)
            var total = 0
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                total += read
                if (total > maxResponseBytes) {
                    throw GitHubFailure.payloadTooLarge(
                        "GitHub response exceeds the $maxResponseBytes byte ceiling",
                    )
                }
                buffer.write(chunk, 0, read)
            }
        }
        return buffer.toString(StandardCharsets.UTF_8.name())
    }

    /** The failure for a write whose effect cannot be established. */
    private fun unknownOutcome(): GitHubFailure = GitHubFailure(
        error = BridgeError(
            code = ErrorCode.OUTCOME_UNKNOWN,
            category = ErrorCategory.TRANSPORT,
            httpStatus = 504,
            retryable = false,
            executionState = ExecutionState.OUTCOME_UNKNOWN,
            message = "The write reached GitHub but no usable response was received; " +
                "reconcile the repository state before retrying",
        ),
        dispatched = true,
    )

    /**
     * Maps a transport failure to a typed error.
     *
     * A failure before the request was dispatched is always safe to retry.
     * A failure after dispatch leaves a write in an unknown state, so it is
     * reported as `OUTCOME_UNKNOWN` and must be reconciled rather than
     * replayed (RTB-43, RTB-44).
     */
    private fun transportFailure(
        cause: IOException,
        dispatched: Boolean,
        mutating: Boolean,
    ): GitHubFailure {
        val message = cause.message?.take(MAX_CAUSE_MESSAGE) ?: "no detail"
        if (dispatched && mutating) return unknownOutcome()
        return GitHubFailure(
            error = BridgeError(
                code = ErrorCode.UPSTREAM_UNAVAILABLE,
                category = ErrorCategory.PROVIDER,
                httpStatus = 503,
                retryable = true,
                executionState = ExecutionState.FAILED,
                message = "GitHub could not be reached: $message",
            ),
        )
    }

    /** Builds the query string for [query]. */
    private fun queryString(query: Map<String, String>): String {
        if (query.isEmpty()) return ""
        return query.entries.joinToString(prefix = "?", separator = "&") { (key, value) ->
            "${encodeQueryComponent(key)}=${encodeQueryComponent(value)}"
        }
    }

    companion object {
        /** The GitHub REST host. It is never configurable per request. */
        const val BASE_URL: String = "https://api.github.com"

        /** User agent sent with every request. */
        const val USER_AGENT: String = "GitanaToolBridge/0.1"

        /** Outbound connect timeout (`DV-RTB-TIMEOUT-CONNECT-S`). */
        const val CONNECT_TIMEOUT_MILLIS: Int = DefaultResourceLimits.DEFAULT_CONNECT_TIMEOUT_MILLIS.toInt()

        /** GitHub request timeout (`DV-RTB-TIMEOUT-GITHUB-S`). */
        const val READ_TIMEOUT_MILLIS: Int = DefaultResourceLimits.DEFAULT_GITHUB_REQUEST_TIMEOUT_MILLIS.toInt()

        /** Maximum buffered response size (`DV-RTB-RESPONSE-MAX-BYTES`). */
        const val MAX_RESPONSE_BYTES: Int = DefaultResourceLimits.DEFAULT_MAX_RESPONSE_BYTES.toInt()

        /** Size of the copy buffer used while reading a response. */
        private const val CHUNK_SIZE: Int = 8 * 1024

        /** Lowest redirect status. */
        private const val HTTP_REDIRECT: Int = 300

        /** Lowest server-error status. */
        private const val HTTP_SERVER_ERROR: Int = 500

        /** Lowest HTTP status that carries an error body. */
        private const val HTTP_BAD_REQUEST: Int = 400

        /** Longest transport detail copied into an error message. */
        private const val MAX_CAUSE_MESSAGE: Int = 120
    }
}

/**
 * Percent-encodes a query component.
 *
 * `URLEncoder` targets form encoding, so a space is re-encoded as `%20`
 * rather than `+`.
 */
internal fun encodeQueryComponent(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

/**
 * Percent-encodes a repository-relative path, keeping the `/` separators
 * intact so nested paths and refs containing slashes stay addressable.
 */
internal fun encodePathSegments(path: String): String =
    path.split('/').joinToString("/") { segment -> encodeQueryComponent(segment) }

/**
 * Reads the small, well-known parts of GitHub JSON responses.
 *
 * Every accessor is total: a missing or mistyped field yields null instead
 * of an exception, so a changed upstream payload cannot crash the adapter.
 */
internal object GitHubJson {

    /** Lenient enough to ignore unknown fields, strict about JSON syntax. */
    private val JSON: Json = Json { ignoreUnknownKeys = true }

    /** Parses [body] as a JSON object, or null when it is not one. */
    fun parseObject(body: String): JsonObject? =
        runCatching { JSON.parseToJsonElement(body) as? JsonObject }.getOrNull()

    /** Parses [body] as a JSON array, or null when it is not one. */
    fun parseArray(body: String): JsonArray? =
        runCatching { JSON.parseToJsonElement(body) as? JsonArray }.getOrNull()

    /** The string value of [key], or null when absent or not a string. */
    fun string(source: JsonObject, key: String): String? =
        (source[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** The integer value of [key], or null when absent or not an integer. */
    fun int(source: JsonObject, key: String): Int? =
        (source[key] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()

    /** The nested object at [key], or null when absent. */
    fun obj(source: JsonObject, key: String): JsonObject? = source[key] as? JsonObject
}
