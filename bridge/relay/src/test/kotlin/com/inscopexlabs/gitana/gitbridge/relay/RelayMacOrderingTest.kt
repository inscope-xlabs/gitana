/**
 * E4 — MAC-before-parse ordering at the RelayClient boundary.
 *
 * Plan reference: §9 "Deficiencies" item 2.
 * Primary sources: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayClient.kt
 *                  bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayEnvelopeMapper.kt
 */
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelayMacOrderingTest {

    private class SpyRelayEnvelopeMapper(
        clock: ClockPort,
        expectedDeviceId: String = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
        private val onParse: (String) -> Unit = {},
    ) : RelayEnvelopeMapper(clock = clock, expectedDeviceId = expectedDeviceId) {
        val parseCalls = AtomicInteger(0)
        val parsedTexts = CopyOnWriteArrayList<String>()

        override fun parse(text: String): RelayFrameResult {
            parseCalls.incrementAndGet()
            parsedTexts += text
            onParse(text)
            return super.parse(text)
        }
    }

    private fun corruptMacTag(signedWireFrame: String): String {
        val sep = signedWireFrame.indexOf(FrameLimits.MAC_SEPARATOR)
        require(sep == FrameLimits.MAC_TAG_BASE64URL_LENGTH) { "Expected signed frame" }
        val tag = signedWireFrame.substring(0, sep)
        val rest = signedWireFrame.substring(sep)
        val flippedFirst = if (tag[0] == 'A') 'B' else 'A'
        return flippedFirst + tag.substring(1) + rest
    }

    private fun bogusTagPrefix(): String = "A".repeat(FrameLimits.MAC_TAG_BASE64URL_LENGTH)

    @Test
    fun `invalid MAC on valid payload is rejected before parse`() = runTest {
        val clock = TestRelayClock()
        val spyMapper = SpyRelayEnvelopeMapper(clock = clock)
        lateinit var receiveKey: ByteArray
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                receiveKey = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID).toPhone
            },
        )
        val client = RelayClient(
            httpClient = okhttp3.OkHttpClient(),
            configProvider = { fakeRelayConfig() },
            credentialSource = TestCredentialSource(),
            clock = clock,
            random = TestRelayRandom(),
            mapper = spyMapper,
            webSocketOpener = harness.webSocketOpener,
        )

        val connected = client.connect() as RelayConnectResult.Connected
        assertEquals(1, spyMapper.parseCalls.get())
        spyMapper.parseCalls.set(0)

        val validEnvelope = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            issuedAtMillis = clock.nowMillis(),
        )
        val tampered = corruptMacTag(signWireFrame(receiveKey, validEnvelope))
        harness.upgrades.single().socket.sendFromServer(tampered)
        runCurrent()

        assertEquals(0, spyMapper.parseCalls.get())
        val termination = connected.termination.await()
        assertTrue("Expected MalformedMac, got $termination", termination is RelayFailure.MalformedMac)
        assertEquals(listOf(RelayClient.CLOSE_UNAUTHORIZED), harness.upgrades.single().socket.closeCodes)
    }

    @Test
    fun `invalid MAC on malformed payload is rejected before parse`() = runTest {
        val clock = TestRelayClock()
        val spyMapper = SpyRelayEnvelopeMapper(clock = clock)
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID)
            },
        )
        val client = RelayClient(
            httpClient = okhttp3.OkHttpClient(),
            configProvider = { fakeRelayConfig() },
            credentialSource = TestCredentialSource(),
            clock = clock,
            random = TestRelayRandom(),
            mapper = spyMapper,
            webSocketOpener = harness.webSocketOpener,
        )

        val connected = client.connect() as RelayConnectResult.Connected
        spyMapper.parseCalls.set(0)

        // Malformed non-JSON payload with a syntactically well-formed but invalid MAC tag.
        val garbageWireFrame = "${bogusTagPrefix()}${FrameLimits.MAC_SEPARATOR}{not_valid_json!!!"
        harness.upgrades.single().socket.sendFromServer(garbageWireFrame)
        runCurrent()

        assertEquals(0, spyMapper.parseCalls.get())
        val termination = connected.termination.await()
        assertTrue(
            "Expected MalformedMac (not MalformedFrame), got $termination",
            termination is RelayFailure.MalformedMac,
        )
        assertFalse(termination is RelayFailure.MalformedFrame)
    }

    @Test
    fun `invalid MAC does not reach adapter or emit callback`() = runTest {
        val clock = TestRelayClock()
        val spyMapper = SpyRelayEnvelopeMapper(clock = clock)
        lateinit var receiveKey: ByteArray
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                receiveKey = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID).toPhone
            },
        )
        val client = RelayClient(
            httpClient = okhttp3.OkHttpClient(),
            configProvider = { fakeRelayConfig() },
            credentialSource = TestCredentialSource(),
            clock = clock,
            random = TestRelayRandom(),
            mapper = spyMapper,
            webSocketOpener = harness.webSocketOpener,
        )
        val events = CopyOnWriteArrayList<RelayClientEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        spyMapper.parseCalls.set(0)

        val validEnvelope = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            issuedAtMillis = clock.nowMillis(),
        )
        harness.upgrades.single().socket.sendFromServer(corruptMacTag(signWireFrame(receiveKey, validEnvelope)))
        runCurrent()

        assertTrue(connected.termination.await() is RelayFailure.MalformedMac)
        assertEquals(0, spyMapper.parseCalls.get())
        assertTrue(events.none { it is RelayClientEvent.EnvelopeReceived })
        assertTrue(events.none { it is RelayClientEvent.FrameDropped })
        assertTrue(events.any { it is RelayClientEvent.Disconnected && it.failure is RelayFailure.MalformedMac })

        collector.cancel()
    }

    @Test
    fun `invalid MAC error does not reveal payload content`() = runTest {
        val clock = TestRelayClock()
        val spyMapper = SpyRelayEnvelopeMapper(clock = clock)
        val secretPayloadMarker = "SECRET_PAYLOAD_CONTENT_SHOULD_NOT_LEAK_E4"
        val secretCapability = "cap_AbCdEfGhIjKlMnOpQrStUv"
        lateinit var receiveKeys: RelayMac.Keys
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                receiveKeys = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID)
            },
        )
        val client = RelayClient(
            httpClient = okhttp3.OkHttpClient(),
            configProvider = { fakeRelayConfig() },
            credentialSource = TestCredentialSource(),
            clock = clock,
            random = TestRelayRandom(),
            mapper = spyMapper,
            webSocketOpener = harness.webSocketOpener,
        )
        val events = CopyOnWriteArrayList<RelayClientEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        val envelope = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            capability = secretCapability,
            paramsJson = """[{"name":"body","value":"$secretPayloadMarker"}]""",
            issuedAtMillis = clock.nowMillis(),
        )
        harness.upgrades.single().socket.sendFromServer(corruptMacTag(signWireFrame(receiveKeys.toPhone, envelope)))
        runCurrent()

        val failure = connected.termination.await()
        val keyB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(receiveKeys.toPhone)
        val nonceB64 = harness.upgrades.single().deviceNonceHeader.orEmpty()
        val surface = buildString {
            append(failure.toString())
            append('|')
            append(failure.error.message)
            append('|')
            append(events.joinToString("|") { it.toString() })
            append('|')
            append(harness.upgrades.single().socket.closeReasons.joinToString("|"))
        }

        assertNoSecretLeaks(
            surface,
            listOf(
                secretPayloadMarker,
                secretCapability,
                keyB64,
                nonceB64,
                TestCredentialSource.defaultCredentialBase64(),
            ),
        )
        collector.cancel()
    }

    @Test
    fun `valid MAC passes through to parse as positive control`() = runTest {
        val clock = TestRelayClock()
        val spyMapper = SpyRelayEnvelopeMapper(clock = clock)
        lateinit var receiveKey: ByteArray
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                receiveKey = h.completeValidHandshake(upgrade, sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID).toPhone
            },
        )
        val client = RelayClient(
            httpClient = okhttp3.OkHttpClient(),
            configProvider = { fakeRelayConfig() },
            credentialSource = TestCredentialSource(),
            clock = clock,
            random = TestRelayRandom(),
            mapper = spyMapper,
            webSocketOpener = harness.webSocketOpener,
        )
        val events = CopyOnWriteArrayList<RelayClientEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events().toList(events)
        }

        val connected = client.connect() as RelayConnectResult.Connected
        spyMapper.parseCalls.set(0)

        val validEnvelope = EnvelopeTestFixtures.validCommandJson(
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
            seq = 2L,
            issuedAtMillis = clock.nowMillis(),
        )
        harness.upgrades.single().socket.sendFromServer(signWireFrame(receiveKey, validEnvelope))
        runCurrent()

        assertEquals(1, spyMapper.parseCalls.get())
        val received = events.filterIsInstance<RelayClientEvent.EnvelopeReceived>().single()
        assertEquals(2L, received.envelope.seq)
        assertFalse(connected.termination.isCompleted)

        client.close()
        collector.cancel()
    }

    @Test
    fun `privacy - MAC rejection surface contains no secret material`() = runTest {
        val clock = TestRelayClock()
        val credentialText = TestCredentialSource.defaultCredentialBase64()
        val relayNonce = ByteArray(RelayClient.NONCE_BYTES) { (it + 71).toByte() }
        val deviceNonce = ByteArray(RelayClient.NONCE_BYTES) { (it + 19).toByte() }
        val relayNonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(relayNonce)
        val deviceNonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(deviceNonce)

        val derivedKeys = RelayMac.deriveKeys(
            credential = TestCredentialSource.defaultCredentialBytes(),
            deviceNonce = deviceNonce,
            relayNonce = relayNonce,
            deviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
            sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
        )
        val toRelayB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(derivedKeys.toRelay)
        val toPhoneB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(derivedKeys.toPhone)

        // Fail handshake MAC verification itself by flipping a bit on the session_hello MAC tag.
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                val helloJson = EnvelopeTestFixtures.validHelloJson(
                    sessionId = EnvelopeTestFixtures.DEFAULT_SESSION_ID,
                    relayNonceB64 = relayNonceB64,
                    issuedAtMillis = clock.nowMillis(),
                )
                val badTag = corruptMacTag(signWireFrame(derivedKeys.toPhone, helloJson))
                upgrade.socket.sendFromServer(badTag)
            },
        )
        val client = newClientUnderTest(
            harness = harness,
            clock = clock,
            random = TestRelayRandom(nonceBytesProvider = { deviceNonce }),
        )

        val result = client.connect() as RelayConnectResult.Failed
        assertTrue(result.failure is RelayFailure.MalformedMac)
        val rawToPhoneUtf8 = String(derivedKeys.toPhone, StandardCharsets.ISO_8859_1)

        assertNoSecretLeaks(
            result.failure.toString() + "|" + result.failure.error.message,
            listOf(credentialText, toRelayB64, toPhoneB64, relayNonceB64, deviceNonceB64, rawToPhoneUtf8),
        )
    }
}
