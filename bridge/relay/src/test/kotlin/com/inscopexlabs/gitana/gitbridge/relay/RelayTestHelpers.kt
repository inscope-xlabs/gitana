package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.net.InetAddress
import java.net.Socket
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertFalse

internal class TestRelayClock(initialMillis: Long = DEFAULT_NOW_MILLIS) : ClockPort {
    @Volatile
    var currentMillis: Long = initialMillis

    override fun nowMillis(): Long = currentMillis

    companion object {
        const val DEFAULT_NOW_MILLIS: Long = 1_700_000_000_000L
    }
}

internal class TestRelayRandom(
    private val nonceBytesProvider: (attemptIndex: Int) -> ByteArray = { index ->
        ByteArray(RelayClient.NONCE_BYTES) { offset -> ((index * 17 + offset + 1) and 0xFF).toByte() }
    },
    private val doubleValues: List<Double> = listOf(0.5),
) : RelayRandom {
    private val bytesCallCount = AtomicInteger(0)
    private val doubleCallCount = AtomicInteger(0)

    override fun nextBytes(size: Int): ByteArray {
        require(size >= 0) { "The random size must not be negative" }
        val index = bytesCallCount.getAndIncrement()
        val full = nonceBytesProvider(index)
        return if (full.size == size) full else full.copyOf(size)
    }

    override fun nextDouble(): Double {
        val index = doubleCallCount.getAndIncrement()
        return doubleValues[index % doubleValues.size]
    }
}

internal class TestCredentialSource(
    @Volatile var credentialText: String? = defaultCredentialBase64(),
    @Volatile var throwOnRead: RuntimeException? = null,
) : RelayCredentialSource {
    val readCount = AtomicInteger(0)
    val issuedBuffers = CopyOnWriteArrayList<CharArray>()

    override fun readDeviceCredential(): CharArray? {
        readCount.incrementAndGet()
        throwOnRead?.let { throw it }
        val text = credentialText ?: return null
        return text.toCharArray().also { issuedBuffers += it }
    }

    companion object {
        fun defaultCredentialBytes(): ByteArray = ByteArray(RelayClient.CREDENTIAL_BYTES) { (it + 1).toByte() }

        fun defaultCredentialBase64(): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(defaultCredentialBytes())
    }
}

internal class SpyNetworkEnvironment {
    val dnsQueries = CopyOnWriteArrayList<String>()
    val socketAttempts = AtomicInteger(0)

    val dns: Dns = Dns { hostname ->
        dnsQueries += hostname
        throw AssertionError("Unexpected DNS lookup in disabled/pre-network mode for $hostname")
    }

    val socketFactory: SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket {
            socketAttempts.incrementAndGet()
            throw AssertionError("Unexpected Socket creation in disabled/pre-network mode")
        }

        override fun createSocket(host: String?, port: Int): Socket = createSocket()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = createSocket()
        override fun createSocket(host: InetAddress?, port: Int): Socket = createSocket()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = createSocket()
    }

    fun newOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .dns(dns)
        .socketFactory(socketFactory)
        .build()
}

internal class FakeRelayWebSocket(
    private val upgradeRequest: Request,
    val listener: WebSocketListener,
) : WebSocket {
    val sentTexts = CopyOnWriteArrayList<String>()
    val sentBinary = CopyOnWriteArrayList<ByteString>()
    val closeCodes = CopyOnWriteArrayList<Int>()
    val closeReasons = CopyOnWriteArrayList<String?>()
    @Volatile var cancelCount: Int = 0
        private set
    @Volatile var sendResult: Boolean = true
    @Volatile var closed: Boolean = false
        private set

    override fun request(): Request = upgradeRequest
    override fun queueSize(): Long = 0L

    override fun send(text: String): Boolean {
        if (closed || !sendResult) return false
        sentTexts += text
        return true
    }

    override fun send(bytes: ByteString): Boolean {
        if (closed || !sendResult) return false
        sentBinary += bytes
        return true
    }

    override fun close(code: Int, reason: String?): Boolean {
        closeCodes += code
        closeReasons += reason
        val wasOpen = !closed
        closed = true
        return wasOpen
    }

    override fun cancel() {
        cancelCount++
        closed = true
    }

    fun openFromServer(responseCode: Int = RelayClient.HTTP_SWITCHING_PROTOCOLS) {
        val response = Response.Builder()
            .request(upgradeRequest)
            .protocol(Protocol.HTTP_1_1)
            .code(responseCode)
            .message("Switching Protocols")
            .build()
        listener.onOpen(this, response)
    }

    fun sendFromServer(frameText: String) {
        listener.onMessage(this, frameText)
    }

    fun sendBinaryFromServer(bytes: ByteString) {
        listener.onMessage(this, bytes)
    }

    fun closeFromServer(code: Int = RelayClient.CLOSE_NORMAL, reason: String = "") {
        closed = true
        listener.onClosed(this, code, reason)
    }

    fun failFromServer(throwable: Throwable, httpStatusCode: Int? = null) {
        closed = true
        val response = httpStatusCode?.let { code ->
            Response.Builder()
                .request(upgradeRequest)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("HTTP $code")
                .build()
        }
        listener.onFailure(this, throwable, response)
    }
}

internal data class RecordedUpgrade(
    val attemptIndex: Int,
    val request: Request,
    val authorizationHeader: String?,
    val deviceNonceHeader: String?,
    val deviceNonceBytes: ByteArray?,
    val socket: FakeRelayWebSocket,
)

internal class MockRelayHarness(
    private val clock: TestRelayClock = TestRelayClock(),
    private val credentialBytes: ByteArray = TestCredentialSource.defaultCredentialBytes(),
    private val deviceId: String = DEFAULT_DEVICE_ID,
    var onUpgrade: (upgrade: RecordedUpgrade, harness: MockRelayHarness) -> Unit = { upgrade, harness ->
        harness.completeValidHandshake(upgrade, sessionId = "ses_test_${upgrade.attemptIndex}")
    },
) {
    val upgrades = CopyOnWriteArrayList<RecordedUpgrade>()
    val openerCalls = AtomicInteger(0)

    val webSocketOpener: (OkHttpClient, Request, WebSocketListener) -> WebSocket = { _, request, listener ->
        val index = openerCalls.incrementAndGet()
        val socket = FakeRelayWebSocket(request, listener)
        val deviceNonceHeader = request.header(RelayClient.HEADER_DEVICE_NONCE)
        val deviceNonceBytes = deviceNonceHeader?.let {
            runCatching { Base64.getUrlDecoder().decode(it) }.getOrNull()
        }
        val recorded = RecordedUpgrade(
            attemptIndex = index,
            request = request,
            authorizationHeader = request.header(RelayClient.HEADER_AUTHORIZATION),
            deviceNonceHeader = deviceNonceHeader,
            deviceNonceBytes = deviceNonceBytes,
            socket = socket,
        )
        upgrades += recorded
        onUpgrade(recorded, this)
        socket
    }

    fun completeValidHandshake(
        upgrade: RecordedUpgrade,
        sessionId: String = "ses_test_${upgrade.attemptIndex}",
        relayNonce: ByteArray = ByteArray(RelayClient.NONCE_BYTES) { (it + 50 + upgrade.attemptIndex).toByte() },
        frameDeviceId: String = deviceId,
        seq: Long = 1L,
        lifetimeSeconds: Long = FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS.toLong(),
        issuedAtMillis: Long = clock.nowMillis(),
    ): RelayMac.Keys {
        upgrade.socket.openFromServer()
        val deviceNonce = requireNotNull(upgrade.deviceNonceBytes) { "Missing device nonce header" }
        val keys = RelayMac.deriveKeys(
            credential = credentialBytes,
            deviceNonce = deviceNonce,
            relayNonce = relayNonce,
            deviceId = deviceId,
            sessionId = sessionId,
        )
        val relayNonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(relayNonce)
        val helloJson = buildSessionHelloJson(
            deviceId = frameDeviceId,
            sessionId = sessionId,
            seq = seq,
            issuedAtMillis = issuedAtMillis,
            expiresAtMillis = issuedAtMillis + lifetimeSeconds * 1_000L,
            relayNonceB64 = relayNonceB64,
        )
        upgrade.socket.sendFromServer(signWireFrame(keys.toPhone, helloJson))
        return keys
    }

    companion object {
        const val DEFAULT_DEVICE_ID = "dev_test_e3"
        const val DEFAULT_CONNECT_URL = "wss://relay.example.invalid/gitana/device/v1/connect"
    }
}

internal fun fakeRelayConfig(
    enabled: Boolean = true,
    connectUrl: String = MockRelayHarness.DEFAULT_CONNECT_URL,
    deviceId: String = MockRelayHarness.DEFAULT_DEVICE_ID,
    pingIntervalSeconds: Int = FrameLimits.RELAY_PING_SECONDS,
    deadPeerTimeoutSeconds: Int = FrameLimits.RELAY_DEAD_PEER_TIMEOUT_SECONDS,
    connectTimeoutSeconds: Int = RelayConfig.CONNECT_TIMEOUT_SECONDS,
): RelayConfig = RelayConfig(
    enabled = enabled,
    connectUrl = connectUrl,
    deviceId = deviceId,
    pingIntervalSeconds = pingIntervalSeconds,
    deadPeerTimeoutSeconds = deadPeerTimeoutSeconds,
    connectTimeoutSeconds = connectTimeoutSeconds,
)

internal fun newClientUnderTest(
    harness: MockRelayHarness,
    configProvider: () -> RelayConfig = { fakeRelayConfig() },
    credentialSource: RelayCredentialSource = TestCredentialSource(),
    clock: TestRelayClock = TestRelayClock(),
    random: RelayRandom = TestRelayRandom(),
    httpClient: OkHttpClient = OkHttpClient(),
): RelayClient = RelayClient(
    httpClient = httpClient,
    configProvider = configProvider,
    credentialSource = credentialSource,
    clock = clock,
    random = random,
    webSocketOpener = harness.webSocketOpener,
)

internal fun buildSessionHelloJson(
    deviceId: String = MockRelayHarness.DEFAULT_DEVICE_ID,
    sessionId: String = "ses_test_1",
    seq: Long = 1L,
    issuedAtMillis: Long = TestRelayClock.DEFAULT_NOW_MILLIS,
    expiresAtMillis: Long = issuedAtMillis + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L,
    relayNonceB64: String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(RelayClient.NONCE_BYTES) { 7 }),
): String = """
    {"relay_version":"1.0","type":"session_hello","device_id":"$deviceId","session_id":"$sessionId","seq":$seq,"issued_at":"${Instant.ofEpochMilli(issuedAtMillis)}","expires_at":"${Instant.ofEpochMilli(expiresAtMillis)}","payload":{"relay_nonce":"$relayNonceB64"}}
""".trim()

internal fun buildNavReplyJson(
    deviceId: String = MockRelayHarness.DEFAULT_DEVICE_ID,
    sessionId: String = "ses_test_1",
    seq: Long = 2L,
    correlationId: String = "corr_1",
    issuedAtMillis: Long = TestRelayClock.DEFAULT_NOW_MILLIS,
    expiresAtMillis: Long = issuedAtMillis + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L,
): String = """
    {"relay_version":"1.0","type":"nav_reply","device_id":"$deviceId","session_id":"$sessionId","seq":$seq,"correlation_id":"$correlationId","issued_at":"${Instant.ofEpochMilli(issuedAtMillis)}","expires_at":"${Instant.ofEpochMilli(expiresAtMillis)}","payload":{"http_status":200,"body":"STATE ok"}}
""".trim()

internal fun signWireFrame(key: ByteArray, envelopeJson: String): String {
    val tag = RelayMac.encodeTag(RelayMac.sign(key, envelopeJson.toByteArray(Charsets.UTF_8)))
    return "$tag${FrameLimits.MAC_SEPARATOR}$envelopeJson"
}

internal fun assertNoSecretLeaks(
    surface: String,
    secrets: List<String>,
) {
    secrets.filter { it.isNotEmpty() }.forEach { secret ->
        assertFalse(
            "Sensitive value leaked into surface: $surface",
            surface.contains(secret),
        )
    }
}
