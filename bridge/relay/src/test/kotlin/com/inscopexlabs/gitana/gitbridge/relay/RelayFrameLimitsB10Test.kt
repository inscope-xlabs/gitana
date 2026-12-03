package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayFrameLimitsB10Test {

    @Test
    fun `frame limits and relay config constants match Appendix D defaults`() {
        assertEquals(1_048_576, FrameLimits.MAX_FRAME_BYTES)
        assertEquals(300, FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS)
        assertEquals(15, RelayConfig.CONNECT_TIMEOUT_SECONDS)
        assertFalse(FrameLimits.isOversized(1_048_576))
        assertTrue(FrameLimits.isOversized(1_048_577))
    }

    @Test
    fun `RelayConnectionManager from ResourceLimits enforces Appendix D backoff schedule`() {
        val clock = FixedClock(1_000_000L)
        val credential = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 1 })
        val random = FixedRelayRandom(nextDoubleValue = 1.0)
        val client = RelayClient(
            httpClient = OkHttpClient(),
            config = RelayConfig(enabled = false),
            credentialSource = object : RelayCredentialSource {
                override fun readDeviceCredential(): CharArray = credential.toCharArray()
            },
            clock = clock,
            random = random,
            resourceLimits = ResourceLimits.DEFAULT,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val manager = RelayConnectionManager(
                client = client,
                scope = scope,
                clock = clock,
                random = random,
                resourceLimits = ResourceLimits.DEFAULT,
            )
            assertEquals(1_000L, manager.backoffDelayMillis(1))
            assertEquals(2_000L, manager.backoffDelayMillis(2))
            assertEquals(4_000L, manager.backoffDelayMillis(3))
            assertEquals(8_000L, manager.backoffDelayMillis(4))
            assertEquals(16_000L, manager.backoffDelayMillis(5))
            assertEquals(32_000L, manager.backoffDelayMillis(6))
            assertEquals(60_000L, manager.backoffDelayMillis(7))
            assertTrue(manager.canRetry(4))
            assertFalse(manager.canRetry(5))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `outbound send allows exact 1 MiB frame and rejects 1 byte over before JSON parsing`() = runBlocking {
        val fixture = connectRelaySession()
        val macOverhead = FrameLimits.MAC_TAG_BASE64URL_LENGTH + 1

        // Exact 1 MiB frame: payload = 1_048_576 - 44 = 1_048_532 bytes.
        val targetEnvelopeBytes = FrameLimits.MAX_FRAME_BYTES - macOverhead
        val exactEnvelope = paddedRelayEnvelopeJson(seq = 1L, targetByteLength = targetEnvelopeBytes)
        assertEquals(targetEnvelopeBytes, exactEnvelope.toByteArray(Charsets.UTF_8).size)

        val exactSent = fixture.client.send(exactEnvelope)
        assertTrue("Expected exact 1 MiB frame to send, got $exactSent", exactSent is RelaySendResult.Sent)
        assertEquals(FrameLimits.MAX_FRAME_BYTES, (exactSent as RelaySendResult.Sent).frameBytes)
        assertEquals(1, fixture.sentFrames.size)

        // One byte over (with malformed JSON) must fail with OversizedFrame BEFORE JSON parsing.
        val oversizedInvalidJson = "{not_json:" + "x".repeat(targetEnvelopeBytes + 1 - "{not_json:".length)
        assertEquals(targetEnvelopeBytes + 1, oversizedInvalidJson.toByteArray(Charsets.UTF_8).size)

        val rejected = fixture.client.send(oversizedInvalidJson)
        assertTrue("Expected OversizedFrame before parsing, got $rejected", rejected is RelaySendResult.Failed)
        val failure = (rejected as RelaySendResult.Failed).failure
        assertTrue("Expected OversizedFrame, got $failure", failure is RelayFailure.OversizedFrame)
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, failure.error.code)
        assertEquals(1, fixture.sentFrames.size)
    }

    @Test
    fun `inbound frame allows exact 1 MiB and closes with OversizedFrame on 1 byte over before MAC or parsing`() = runBlocking {
        val fixture = connectRelaySession()
        val macOverhead = FrameLimits.MAC_TAG_BASE64URL_LENGTH + 1

        // Exact 1 MiB inbound authenticated envelope.
        val maxEnvelopeBytes = FrameLimits.MAX_FRAME_BYTES - macOverhead
        val envelopeJson = paddedRelayEnvelopeJson(seq = 2L, targetByteLength = maxEnvelopeBytes)
        val tag = RelayMac.encodeTag(RelayMac.sign(fixture.receiveKey, envelopeJson.toByteArray(Charsets.UTF_8)))
        val exactWireFrame = "$tag${FrameLimits.MAC_SEPARATOR}$envelopeJson"
        assertEquals(FrameLimits.MAX_FRAME_BYTES, exactWireFrame.toByteArray(Charsets.UTF_8).size)

        fixture.listener.onMessage(fixture.socket, exactWireFrame)
        val received = withTimeout(2_000L) {
            fixture.client.events().first { it is RelayClientEvent.EnvelopeReceived }
        } as RelayClientEvent.EnvelopeReceived
        assertEquals(2L, received.envelope.seq)

        // 1_048_577 byte inbound frame with invalid MAC + invalid JSON must fail as OversizedFrame, not MalformedMac/MalformedFrame.
        val overWireFrame = "BAD_TAG_PADDING_" + "y".repeat(FrameLimits.MAX_FRAME_BYTES + 1 - "BAD_TAG_PADDING_".length)
        assertEquals(FrameLimits.MAX_FRAME_BYTES + 1, overWireFrame.toByteArray(Charsets.UTF_8).size)

        fixture.listener.onMessage(fixture.socket, overWireFrame)
        val disconnected = withTimeout(2_000L) {
            fixture.client.events().first { it is RelayClientEvent.Disconnected }
        } as RelayClientEvent.Disconnected
        assertTrue(
            "Expected OversizedFrame before MAC/JSON check, got ${disconnected.failure}",
            disconnected.failure is RelayFailure.OversizedFrame,
        )
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, disconnected.failure.error.code)
        assertEquals(RelayClient.CLOSE_MESSAGE_TOO_BIG, fixture.closedCode)
    }

    @Test
    fun `RelayClient enforces custom smaller ResourceLimits frame ceiling`() = runBlocking {
        val customLimits = DefaultResourceLimits(maxFrameBytes = 1_024)
        val fixture = connectRelaySession(resourceLimits = customLimits)
        val macOverhead = FrameLimits.MAC_TAG_BASE64URL_LENGTH + 1

        val okJson = paddedRelayEnvelopeJson(seq = 1L, targetByteLength = 1_024 - macOverhead)
        assertTrue(fixture.client.send(okJson) is RelaySendResult.Sent)

        val tooBigJson = "bad" + "z".repeat(1_024 - macOverhead + 1 - 3)
        val failed = fixture.client.send(tooBigJson) as RelaySendResult.Failed
        assertTrue(failed.failure is RelayFailure.OversizedFrame)
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, failed.failure.error.code)
    }

    @Test
    fun `RelayClient default ReplayGuard enforces custom relayApprovalWindowMillis`() = runBlocking {
        // Default connectRelaySession clock is 1_700_000_000_000L (2023-11-14T22:13:20Z).
        // Set max relay approval lifetime to 60s (< 300s default).
        val customLimits = DefaultResourceLimits(relayApprovalWindowMillis = 60_000L)
        val fixture = connectRelaySession(resourceLimits = customLimits)

        // Inbound frame claiming 120s lifetime (> 60s custom limit, < 300s Appendix D default) must be rejected.
        val overLifetimeJson = """
            {"relay_version":"1.0","type":"ack","device_id":"dev_test_b10","session_id":"ses_test_b10","seq":2,"issued_at":"2023-11-14T22:13:20Z","expires_at":"2023-11-14T22:15:20Z","correlation_id":"corr_lifetime","payload":{"ok":true}}
        """.trim()
        val tag = RelayMac.encodeTag(RelayMac.sign(fixture.receiveKey, overLifetimeJson.toByteArray(Charsets.UTF_8)))
        fixture.listener.onMessage(fixture.socket, "$tag${FrameLimits.MAC_SEPARATOR}$overLifetimeJson")

        val disconnected = withTimeout(2_000L) {
            fixture.client.events().first { it is RelayClientEvent.Disconnected }
        } as RelayClientEvent.Disconnected
        assertTrue(
            "Expected ReplayDetected for custom relayApprovalWindowMillis breach, got ${disconnected.failure}",
            disconnected.failure is RelayFailure.ReplayDetected,
        )
        assertEquals(ErrorCode.REPLAY_DETECTED, disconnected.failure.error.code)
    }

    private suspend fun connectRelaySession(
        resourceLimits: ResourceLimits = ResourceLimits.DEFAULT,
    ): ConnectedRelayFixture {
        val clock = FixedClock(1_700_000_000_000L)
        val rawCredential = ByteArray(32) { (it + 1).toByte() }
        val encodedCredential = Base64.getUrlEncoder().withoutPadding().encodeToString(rawCredential)
        val deviceNonce = ByteArray(32) { (it + 11).toByte() }
        val relayNonce = ByteArray(32) { (it + 43).toByte() }
        val deviceId = "dev_test_b10"
        val sessionId = "ses_test_b10"

        var capturedListener: WebSocketListener? = null
        val listenerReady = kotlinx.coroutines.CompletableDeferred<WebSocketListener>()
        val sentFrames = mutableListOf<String>()
        var closedCode: Int? = null
        val fakeSocket = object : WebSocket {
            override fun request(): Request = Request.Builder().url("https://relay.example.invalid/connect").build()
            override fun queueSize(): Long = 0L
            override fun send(text: String): Boolean {
                sentFrames += text
                return true
            }
            override fun send(bytes: ByteString): Boolean = false
            override fun close(code: Int, reason: String?): Boolean {
                closedCode = code
                return true
            }
            override fun cancel() = Unit
        }

        val client = RelayClient(
            httpClient = OkHttpClient(),
            configProvider = {
                RelayConfig(
                    enabled = true,
                    connectUrl = "wss://relay.example.invalid/connect",
                    deviceId = deviceId,
                )
            },
            credentialSource = object : RelayCredentialSource {
                override fun readDeviceCredential(): CharArray = encodedCredential.toCharArray()
            },
            clock = clock,
            random = FixedRelayRandom(fixedBytes = deviceNonce, nextDoubleValue = 0.5),
            resourceLimits = resourceLimits,
            webSocketOpener = { _, _, listener ->
                capturedListener = listener
                listenerReady.complete(listener)
                fakeSocket
            },
        )

        val connectDeferred = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined).async {
            client.connect()
        }
        val listener = withTimeout(2_000L) { listenerReady.await() }

        val keys = RelayMac.deriveKeys(
            credential = rawCredential,
            deviceNonce = deviceNonce,
            relayNonce = relayNonce,
            deviceId = deviceId,
            sessionId = sessionId,
        )
        val relayNonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(relayNonce)
        val helloLifetimeMillis = minOf(300_000L, resourceLimits.relayApprovalWindowMillis)
        val helloExpiresAt = java.time.Instant.ofEpochMilli(1_700_000_000_000L + helloLifetimeMillis).toString()
        val helloJson = """
            {"relay_version":"1.0","type":"session_hello","device_id":"$deviceId","session_id":"$sessionId","seq":1,"issued_at":"2023-11-14T22:13:20Z","expires_at":"$helloExpiresAt","payload":{"relay_nonce":"$relayNonceB64"}}
        """.trim()
        val helloTag = RelayMac.encodeTag(RelayMac.sign(keys.toPhone, helloJson.toByteArray(Charsets.UTF_8)))
        listener.onMessage(fakeSocket, "$helloTag${FrameLimits.MAC_SEPARATOR}$helloJson")

        val outcome = withTimeout(2_000L) { connectDeferred.await() }
        assertTrue("Expected Connected, got $outcome", outcome is RelayConnectResult.Connected)

        return ConnectedRelayFixture(
            client = client,
            listener = capturedListener!!,
            socket = fakeSocket,
            receiveKey = keys.toPhone,
            sentFrames = sentFrames,
            closedCodeProvider = { closedCode },
        )
    }

    private fun paddedRelayEnvelopeJson(seq: Long, targetByteLength: Int): String {
        val prefix = """{"relay_version":"1.0","type":"ack","device_id":"dev_test_b10","session_id":"ses_test_b10","seq":$seq,"issued_at":"2023-11-14T22:13:20Z","expires_at":"2023-11-14T22:18:20Z","correlation_id":"corr_b10","payload":{"pad":""""
        val suffix = """"}}"""
        val padLen = (targetByteLength - prefix.length - suffix.length).coerceAtLeast(0)
        return prefix + "a".repeat(padLen) + suffix
    }

    private class ConnectedRelayFixture(
        val client: RelayClient,
        val listener: WebSocketListener,
        val socket: WebSocket,
        val receiveKey: ByteArray,
        val sentFrames: MutableList<String>,
        private val closedCodeProvider: () -> Int?,
    ) {
        val closedCode: Int? get() = closedCodeProvider()
    }

    private class FixedClock(private val now: Long) : ClockPort {
        override fun nowMillis(): Long = now
    }

    private class FixedRelayRandom(
        private val fixedBytes: ByteArray = ByteArray(32) { 1 },
        private val nextDoubleValue: Double = 0.5,
    ) : RelayRandom {
        override fun nextBytes(size: Int): ByteArray = fixedBytes.copyOf(size)
        override fun nextDouble(): Double = nextDoubleValue
    }
}
