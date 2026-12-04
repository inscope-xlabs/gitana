/**
 * E3 — Outbound WSS handshake and authenticated session_hello.
 *
 * Proves:
 *   - client opens an outbound WSS upgrade only (no inbound ServerSocket/listener)
 *   - upgrade carries relay-device credential and device nonce headers only
 *   - session_hello is verified using HKDF(credential, deviceNonce||relayNonce, deviceId, sessionId)
 *   - outbound frames are signed with the derived phone-to-relay key
 *   - reconnect generates a fresh device nonce and isolates session state
 *   - failures redact credentials, MAC keys, and nonces
 */
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelayClientTest {

    @Test
    fun `client opens outbound WSS only, no inbound listener bound`() = runTest {
        val clock = TestRelayClock()
        val harness = MockRelayHarness(clock = clock)
        val client = newClientUnderTest(harness = harness, clock = clock)

        val result = client.connect()
        assertTrue(result is RelayConnectResult.Connected)
        assertEquals(1, harness.upgrades.size)

        val upgrade = harness.upgrades.single()
        assertEquals("GET", upgrade.request.method)
        assertEquals("relay.example.invalid", upgrade.request.url.host)
        assertEquals("/gitana/device/v1/connect", upgrade.request.url.encodedPath)
        assertTrue(upgrade.request.isHttps)

        // RelayClient constructor accepts OkHttpClient / webSocketOpener and creates zero ServerSocket.
        val fields = RelayClient::class.java.declaredFields
        assertFalse(fields.any { it.type.name.contains("ServerSocket") })
    }

    @Test
    fun `session_hello is authenticated with device nonce + relay nonce + device id + session id`() = runTest {
        val clock = TestRelayClock()
        val deviceNonce = ByteArray(RelayClient.NONCE_BYTES) { (it + 3).toByte() }
        val relayNonce = ByteArray(RelayClient.NONCE_BYTES) { (it + 91).toByte() }
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                h.completeValidHandshake(
                    upgrade = upgrade,
                    sessionId = "ses_auth_e3",
                    relayNonce = relayNonce,
                )
            },
        )
        val client = newClientUnderTest(
            harness = harness,
            clock = clock,
            random = TestRelayRandom(nonceBytesProvider = { deviceNonce }),
        )

        val result = client.connect()
        assertTrue(result is RelayConnectResult.Connected)
        assertEquals("ses_auth_e3", (result as RelayConnectResult.Connected).sessionId)

        val upgrade = harness.upgrades.single()
        assertEquals(
            Base64.getUrlEncoder().withoutPadding().encodeToString(deviceNonce),
            upgrade.deviceNonceHeader,
        )

        // Outbound frame sent after handshake must verify under derived keys.toRelay.
        val expectedKeys = RelayMac.deriveKeys(
            credential = TestCredentialSource.defaultCredentialBytes(),
            deviceNonce = deviceNonce,
            relayNonce = relayNonce,
            deviceId = MockRelayHarness.DEFAULT_DEVICE_ID,
            sessionId = "ses_auth_e3",
        )
        val seq = client.nextOutboundSeq()
        val envelope = buildNavReplyJson(sessionId = "ses_auth_e3", seq = seq, issuedAtMillis = clock.nowMillis())
        val sent = client.send(envelope)
        assertTrue(sent is RelaySendResult.Sent)

        val wireFrame = upgrade.socket.sentTexts.single()
        val sep = wireFrame.indexOf(FrameLimits.MAC_SEPARATOR)
        assertEquals(FrameLimits.MAC_TAG_BASE64URL_LENGTH, sep)
        val tag = wireFrame.substring(0, sep)
        val body = wireFrame.substring(sep + 1)
        assertEquals(envelope, body)
        assertTrue(RelayMac.verify(expectedKeys.toRelay, body.toByteArray(StandardCharsets.UTF_8), tag))
    }

    @Test
    fun `upgrade includes relay-device credential header and never GitHub PAT`() = runTest {
        val clock = TestRelayClock()
        val harness = MockRelayHarness(clock = clock)
        val source = TestCredentialSource()
        val client = newClientUnderTest(harness = harness, credentialSource = source, clock = clock)

        val result = client.connect()
        assertTrue(result is RelayConnectResult.Connected)

        val upgrade = harness.upgrades.single()
        assertEquals(
            "Bearer ${TestCredentialSource.defaultCredentialBase64()}",
            upgrade.authorizationHeader,
        )
        assertFalse(upgrade.authorizationHeader!!.contains("ghp_"))
        assertEquals(null, upgrade.request.url.query)
        assertEquals("", upgrade.request.url.username)
        assertEquals("", upgrade.request.url.password)
        assertTrue(source.issuedBuffers.single().all { it == '\u0000' })
    }

    @Test
    fun `handshake completes within configured timeout and fails closed when hello times out`() = runTest {
        val clock = TestRelayClock()
        val fastHarness = MockRelayHarness(clock = clock)
        val fastClient = newClientUnderTest(harness = fastHarness, clock = clock)
        val fastResult = fastClient.connect()
        assertTrue(fastResult is RelayConnectResult.Connected)

        // Hanging relay that never sends session_hello must fail with Timeout after connect + deadPeerTimeout.
        val slowSocketReady = CompletableDeferred<FakeRelayWebSocket>()
        val hangingOpener: (OkHttpClient, Request, WebSocketListener) -> WebSocket = { _, req, listener ->
            FakeRelayWebSocket(req, listener).also {
                it.openFromServer()
                slowSocketReady.complete(it)
            }
        }
        val slowClient = RelayClient(
            httpClient = OkHttpClient(),
            configProvider = {
                fakeRelayConfig(
                    pingIntervalSeconds = 1,
                    deadPeerTimeoutSeconds = 2,
                    connectTimeoutSeconds = 1,
                )
            },
            credentialSource = TestCredentialSource(),
            clock = clock,
            random = TestRelayRandom(),
            webSocketOpener = hangingOpener,
        )

        val deferred = async { slowClient.connect() }
        runCurrent()
        val slowSocket = slowSocketReady.await()
        advanceTimeBy(3_500L)
        runCurrent()

        val outcome = deferred.await()
        assertTrue("Expected Failed(Timeout), got $outcome", outcome is RelayConnectResult.Failed)
        val failure = (outcome as RelayConnectResult.Failed).failure
        assertTrue(failure is RelayFailure.Timeout)
        assertEquals(ErrorCode.TIMEOUT, failure.error.code)
        assertEquals(1, slowSocket.cancelCount)
    }

    @Test
    fun `client exposes ready session only after session_hello is accepted`() = runTest {
        val clock = TestRelayClock()
        var pendingUpgrade: RecordedUpgrade? = null
        val upgradeOpened = CompletableDeferred<Unit>()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                pendingUpgrade = upgrade
                upgradeOpened.complete(Unit)
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)

        // Before connect(), send refuses with NotConnected.
        val beforeConnect = client.send(buildNavReplyJson(seq = 1L, issuedAtMillis = clock.nowMillis()))
        assertEquals(RelaySendResult.Failed(RelayFailure.NotConnected), beforeConnect)

        val collectedEvents = mutableListOf<RelayClientEvent>()
        val collectorJob = launch { client.events().take(1).toList(collectedEvents) }
        val connectDeferred = async { client.connect() }
        runCurrent()
        upgradeOpened.await()

        // Socket opened, but session_hello has not arrived yet -> not ready to send.
        assertFalse(connectDeferred.isCompleted)
        val midHandshake = client.send(buildNavReplyJson(seq = 1L, issuedAtMillis = clock.nowMillis()))
        assertEquals(RelaySendResult.Failed(RelayFailure.NotConnected), midHandshake)
        assertTrue(collectedEvents.isEmpty())

        // Now deliver valid signed session_hello.
        val upgrade = pendingUpgrade!!
        harness.completeValidHandshake(upgrade, sessionId = "ses_ready_now")
        runCurrent()

        val connected = connectDeferred.await() as RelayConnectResult.Connected
        assertEquals("ses_ready_now", connected.sessionId)
        collectorJob.join()
        assertEquals(listOf(RelayClientEvent.SessionEstablished("ses_ready_now")), collectedEvents)

        // Now send succeeds.
        val sent = client.send(buildNavReplyJson(sessionId = "ses_ready_now", seq = 1L, issuedAtMillis = clock.nowMillis()))
        assertTrue(sent is RelaySendResult.Sent)
    }

    @Test
    fun `client reconnects generate fresh device nonce and do not leak prior session state`() = runTest {
        val clock = TestRelayClock()
        val harness = MockRelayHarness(clock = clock)
        val client = newClientUnderTest(harness = harness, clock = clock)

        val first = client.connect() as RelayConnectResult.Connected
        assertEquals("ses_test_1", first.sessionId)
        // Advance outbound seq in session 1 to verify next session resets lastSentSeq/guard properly.
        val firstEnv = buildNavReplyJson(sessionId = "ses_test_1", seq = 10L, issuedAtMillis = clock.nowMillis())
        assertTrue(client.send(firstEnv) is RelaySendResult.Sent)

        // Simulate disconnect on session 1.
        harness.upgrades[0].socket.closeFromServer()
        assertNotNull(first.termination.await())

        // Reconnect for session 2 with an even smaller seq than session 1's 10 to prove ReplayGuard & lastSentSeq reset.
        val second = client.connect() as RelayConnectResult.Connected
        assertEquals("ses_test_2", second.sessionId)
        assertEquals(2, harness.upgrades.size)

        val nonce1 = harness.upgrades[0].deviceNonceBytes!!
        val nonce2 = harness.upgrades[1].deviceNonceBytes!!
        assertFalse("Reconnect must generate a fresh device nonce", nonce1.contentEquals(nonce2))

        val secondEnv = buildNavReplyJson(sessionId = "ses_test_2", seq = 2L, issuedAtMillis = clock.nowMillis())
        assertTrue(client.send(secondEnv) is RelaySendResult.Sent)
    }

    @Test
    fun `privacy - failures on handshake contain no credential, MAC key, or nonce`() = runTest {
        val clock = TestRelayClock()
        val credentialB64 = TestCredentialSource.defaultCredentialBase64()
        val deviceNonce = ByteArray(RelayClient.NONCE_BYTES) { 0x33 }
        val deviceNonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(deviceNonce)
        val relayNonce = ByteArray(RelayClient.NONCE_BYTES) { 0x44 }
        val relayNonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(relayNonce)

        val keys = RelayMac.deriveKeys(
            credential = TestCredentialSource.defaultCredentialBytes(),
            deviceNonce = deviceNonce,
            relayNonce = relayNonce,
            deviceId = MockRelayHarness.DEFAULT_DEVICE_ID,
            sessionId = "ses_priv",
        )
        val sendKeyB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(keys.toRelay)
        val recvKeyB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(keys.toPhone)

        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                upgrade.socket.failFromServer(IOException("TLS failed: $credentialB64 $deviceNonceB64"), httpStatusCode = 401)
            },
        )
        val client = newClientUnderTest(
            harness = harness,
            clock = clock,
            random = TestRelayRandom(nonceBytesProvider = { deviceNonce }),
        )

        val failed = client.connect() as RelayConnectResult.Failed
        val text = failed.failure.toString() + "|" + failed.failure.error.toString() + "|" + failed.failure.error.message
        assertNoSecretLeaks(text, listOf(credentialB64, deviceNonceB64, relayNonceB64, sendKeyB64, recvKeyB64))
    }
}
