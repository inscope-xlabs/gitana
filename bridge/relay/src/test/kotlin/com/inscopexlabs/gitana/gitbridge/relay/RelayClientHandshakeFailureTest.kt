/**
 * E3 — Handshake failure matrix: fail-closed on every malformed or invalid path.
 *
 * Proves the client fails closed on wrong MAC, malformed payload, invalid/tampered
 * session ID, wrong device ID, expired/over-lifetime hello, unexpected frame type,
 * binary frame, transport exceptions, and HTTP upgrade rejections; closes sockets
 * cleanly; ignores subsequent frames on failed sockets; and leaks no secrets.
 */
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Base64
import javax.net.ssl.SSLException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelayClientHandshakeFailureTest {

    @Test
    fun `wrong MAC on relay frame during handshake fails closed`() = runTest {
        val clock = TestRelayClock()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                val hello = buildSessionHelloJson(sessionId = "ses_bad_mac", issuedAtMillis = clock.nowMillis())
                val wrongTag = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 0x55 })
                upgrade.socket.sendFromServer("$wrongTag${FrameLimits.MAC_SEPARATOR}$hello")
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)

        val result = client.connect() as RelayConnectResult.Failed
        assertTrue(result.failure is RelayFailure.MalformedMac)
        assertEquals(ErrorCode.AUTH_FAILED, result.failure.error.code)
        assertEquals(RelayClient.CLOSE_UNAUTHORIZED, harness.upgrades.single().socket.closeCodes.single())
    }

    @Test
    fun `malformed handshake payload and binary frames fail closed`() = runTest {
        val payloads = listOf(
            "not json at all",
            "{invalid json",
            """{"relay_version":"1.0","type":"session_hello","device_id":"dev_test_e3","session_id":"ses_1","seq":1,"issued_at":"2023-11-14T22:13:20Z","expires_at":"2023-11-14T22:18:20Z"}""",
            """{"relay_version":"1.0","type":"session_hello","device_id":"dev_test_e3","session_id":"ses_1","seq":1,"issued_at":"2023-11-14T22:13:20Z","expires_at":"2023-11-14T22:18:20Z","payload":{"relay_nonce":"!invalid!"}}""",
            """{"relay_version":"1.0","type":"session_hello","device_id":"dev_test_e3","session_id":"ses_1","seq":1,"issued_at":"2023-11-14T22:13:20Z","expires_at":"2023-11-14T22:18:20Z","payload":{"relay_nonce":"AQID"}}""",
        )
        payloads.forEach { badEnvelope ->
            val clock = TestRelayClock()
            val harness = MockRelayHarness(
                clock = clock,
                onUpgrade = { upgrade, _ ->
                    upgrade.socket.openFromServer()
                    val dummyTag = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 1 })
                    upgrade.socket.sendFromServer("$dummyTag${FrameLimits.MAC_SEPARATOR}$badEnvelope")
                },
            )
            val client = newClientUnderTest(harness = harness, clock = clock)
            val result = client.connect() as RelayConnectResult.Failed
            assertTrue("Expected MalformedFrame for '$badEnvelope', got ${result.failure}", result.failure is RelayFailure.MalformedFrame)
            assertEquals(RelayClient.CLOSE_PROTOCOL_ERROR, harness.upgrades.single().socket.closeCodes.single())
        }

        // Binary frame during handshake is refused.
        val binaryHarness = MockRelayHarness(
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                upgrade.socket.sendBinaryFromServer("binary-hello".encodeUtf8())
            },
        )
        val binaryClient = newClientUnderTest(harness = binaryHarness)
        val binaryFailed = binaryClient.connect() as RelayConnectResult.Failed
        assertTrue(binaryFailed.failure is RelayFailure.MalformedFrame)
        assertEquals(RelayClient.CLOSE_PROTOCOL_ERROR, binaryHarness.upgrades.single().socket.closeCodes.single())
    }

    @Test
    fun `invalid or tampered session id during handshake fails closed`() = runTest {
        val clock = TestRelayClock()
        // Empty or >128 char session_id is rejected by contract validation.
        val invalidSessionIds = listOf("", "s".repeat(RelayEnvelopeMapper.MAX_SESSION_ID_LENGTH + 1))
        invalidSessionIds.forEach { badSessionId ->
            val harness = MockRelayHarness(
                clock = clock,
                onUpgrade = { upgrade, _ ->
                    upgrade.socket.openFromServer()
                    val hello = buildSessionHelloJson(sessionId = badSessionId, issuedAtMillis = clock.nowMillis())
                    val dummyTag = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 2 })
                    upgrade.socket.sendFromServer("$dummyTag${FrameLimits.MAC_SEPARATOR}$hello")
                },
            )
            val client = newClientUnderTest(harness = harness, clock = clock)
            val failed = client.connect() as RelayConnectResult.Failed
            assertTrue(failed.failure is RelayFailure.MalformedFrame)
            assertEquals(RelayClient.CLOSE_PROTOCOL_ERROR, harness.upgrades.single().socket.closeCodes.single())
        }

        // Session ID altered after MAC signing fails MAC verification because sessionId binds HKDF info.
        val tamperedHarness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                val relayNonce = ByteArray(32) { 9 }
                val keys = RelayMac.deriveKeys(
                    credential = TestCredentialSource.defaultCredentialBytes(),
                    deviceNonce = upgrade.deviceNonceBytes!!,
                    relayNonce = relayNonce,
                    deviceId = MockRelayHarness.DEFAULT_DEVICE_ID,
                    sessionId = "ses_original",
                )
                val tamperedHello = buildSessionHelloJson(
                    sessionId = "ses_swapped",
                    issuedAtMillis = clock.nowMillis(),
                    relayNonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(relayNonce),
                )
                upgrade.socket.sendFromServer(signWireFrame(keys.toPhone, tamperedHello))
            },
        )
        val tamperedClient = newClientUnderTest(harness = tamperedHarness, clock = clock)
        val tamperedResult = tamperedClient.connect() as RelayConnectResult.Failed
        assertTrue(tamperedResult.failure is RelayFailure.MalformedMac)
        assertEquals(RelayClient.CLOSE_UNAUTHORIZED, tamperedHarness.upgrades.single().socket.closeCodes.single())
    }

    @Test
    fun `wrong device id echo from relay fails closed`() = runTest {
        val clock = TestRelayClock()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                h.completeValidHandshake(upgrade = upgrade, frameDeviceId = "dev_wrong_device")
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)

        val result = client.connect() as RelayConnectResult.Failed
        assertEquals(RelayFailure.DeviceMismatch, result.failure)
        assertEquals(ErrorCode.AUTH_FAILED, result.failure.error.code)
        assertEquals(RelayClient.CLOSE_UNAUTHORIZED, harness.upgrades.single().socket.closeCodes.single())
    }

    @Test
    fun `expired or excessive lifetime frame during handshake fails closed`() = runTest {
        val clock = TestRelayClock()
        // Already expired session_hello.
        val expiredHarness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                h.completeValidHandshake(
                    upgrade = upgrade,
                    issuedAtMillis = clock.nowMillis() - 60_000L,
                    lifetimeSeconds = 30L,
                )
            },
        )
        val expiredClient = newClientUnderTest(harness = expiredHarness, clock = clock)
        val expiredResult = expiredClient.connect() as RelayConnectResult.Failed
        assertTrue(expiredResult.failure is RelayFailure.MalformedFrame)
        assertEquals(RelayClient.CLOSE_PROTOCOL_ERROR, expiredHarness.upgrades.single().socket.closeCodes.single())

        // Claimed lifetime exceeding 300s ceiling is refused as ReplayDetected.
        val overLifetimeHarness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, h ->
                h.completeValidHandshake(
                    upgrade = upgrade,
                    issuedAtMillis = clock.nowMillis(),
                    lifetimeSeconds = 600L,
                )
            },
        )
        val overClient = newClientUnderTest(harness = overLifetimeHarness, clock = clock)
        val overResult = overClient.connect() as RelayConnectResult.Failed
        assertTrue(overResult.failure is RelayFailure.ReplayDetected)
        assertEquals(ErrorCode.REPLAY_DETECTED, overResult.failure.error.code)
        assertEquals(RelayClient.CLOSE_UNAUTHORIZED, overLifetimeHarness.upgrades.single().socket.closeCodes.single())
    }

    @Test
    fun `unexpected frame type during handshake fails closed`() = runTest {
        val clock = TestRelayClock()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                val keys = RelayMac.deriveKeys(
                    credential = TestCredentialSource.defaultCredentialBytes(),
                    deviceNonce = upgrade.deviceNonceBytes!!,
                    relayNonce = ByteArray(32) { 12 },
                    deviceId = MockRelayHarness.DEFAULT_DEVICE_ID,
                    sessionId = "ses_unexpected",
                )
                val navReply = buildNavReplyJson(sessionId = "ses_unexpected", seq = 1L, issuedAtMillis = clock.nowMillis())
                upgrade.socket.sendFromServer(signWireFrame(keys.toPhone, navReply))
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)

        val result = client.connect() as RelayConnectResult.Failed
        assertTrue(result.failure is RelayFailure.MalformedFrame)
        assertEquals(RelayClient.CLOSE_PROTOCOL_ERROR, harness.upgrades.single().socket.closeCodes.single())
    }

    @Test
    fun `after handshake failure, socket is closed cleanly and subsequent frames are ignored`() = runTest {
        val clock = TestRelayClock()
        val harness = MockRelayHarness(
            clock = clock,
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                upgrade.socket.sendFromServer("corrupt_no_mac")
            },
        )
        val client = newClientUnderTest(harness = harness, clock = clock)
        val events = mutableListOf<RelayClientEvent>()
        val collector = launch { client.events().take(1).toList(events) }

        val failed = client.connect() as RelayConnectResult.Failed
        assertTrue(failed.failure is RelayFailure.MalformedFrame)
        collector.join()
        assertEquals(1, events.size)
        assertTrue(events.single() is RelayClientEvent.Disconnected)

        val failedSocket = harness.upgrades.single().socket
        assertTrue(failedSocket.closed)

        // Deliver a valid session_hello later on the dead socket: must be ignored completely.
        val keys = RelayMac.deriveKeys(
            credential = TestCredentialSource.defaultCredentialBytes(),
            deviceNonce = harness.upgrades.single().deviceNonceBytes!!,
            relayNonce = ByteArray(32) { 8 },
            deviceId = MockRelayHarness.DEFAULT_DEVICE_ID,
            sessionId = "ses_late",
        )
        failedSocket.sendFromServer(
            signWireFrame(keys.toPhone, buildSessionHelloJson(sessionId = "ses_late", issuedAtMillis = clock.nowMillis())),
        )
        runCurrent()
        assertEquals(RelaySendResult.Failed(RelayFailure.NotConnected), client.send(buildNavReplyJson()))
    }

    @Test
    fun `typed failure is surfaced for every transport and upgrade error, never raw exception`() = runTest {
        val cases: List<Pair<() -> Pair<Throwable, Int?>, (RelayFailure) -> Boolean>> = listOf(
            ({ SSLException("handshake bad") to null }) to { it is RelayFailure.TlsFailure },
            ({ ConnectException("refused") to null }) to { it is RelayFailure.ConnectionRefused },
            ({ UnknownHostException("nxdomain") to null }) to { it is RelayFailure.ConnectionRefused },
            ({ SocketTimeoutException("timed out") to null }) to { it is RelayFailure.Timeout },
            ({ IOException("upgrade 401") to 401 }) to { it == RelayFailure.UpgradeRejected(401) },
            ({ IOException("upgrade 403") to 403 }) to { it == RelayFailure.UpgradeRejected(403) },
            ({ IOException("upgrade 429") to 429 }) to { it == RelayFailure.UpgradeRejected(429) },
        )
        cases.forEach { (throwableProvider, predicate) ->
            val harness = MockRelayHarness(
                onUpgrade = { upgrade, _ ->
                    val (t, code) = throwableProvider()
                    upgrade.socket.failFromServer(t, code)
                },
            )
            val client = newClientUnderTest(harness = harness)
            val result = async { client.connect() }.await()
            assertTrue("Expected Failed, got $result", result is RelayConnectResult.Failed)
            val failure = (result as RelayConnectResult.Failed).failure
            assertTrue("Unexpected typed failure $failure", predicate(failure))
        }
    }

    @Test
    fun `privacy - every failure exception or state contains no credential, MAC key, or nonce`() = runTest {
        val secret = TestCredentialSource.defaultCredentialBase64()
        val deviceNonce = ByteArray(32) { 0x61 }
        val deviceNonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(deviceNonce)
        val relayNonce = ByteArray(32) { 0x62 }
        val relayNonceB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(relayNonce)

        val keys = RelayMac.deriveKeys(
            credential = TestCredentialSource.defaultCredentialBytes(),
            deviceNonce = deviceNonce,
            relayNonce = relayNonce,
            deviceId = MockRelayHarness.DEFAULT_DEVICE_ID,
            sessionId = "ses_leak_check",
        )
        val sendKeyB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(keys.toRelay)
        val recvKeyB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(keys.toPhone)
        val secrets = listOf(secret, deviceNonceB64, relayNonceB64, sendKeyB64, recvKeyB64)

        val harness = MockRelayHarness(
            onUpgrade = { upgrade, _ ->
                upgrade.socket.openFromServer()
                upgrade.socket.failFromServer(
                    SSLException("Pinned leak check $secret $deviceNonceB64 $relayNonceB64 $sendKeyB64 $recvKeyB64"),
                    httpStatusCode = 500,
                )
            },
        )
        val client = newClientUnderTest(
            harness = harness,
            random = TestRelayRandom(nonceBytesProvider = { deviceNonce }),
        )
        val failed = client.connect() as RelayConnectResult.Failed
        assertNoSecretLeaks(
            failed.failure.toString() + "|" + failed.failure.error.toString() + "|" + failed.failure.error.message,
            secrets,
        )
    }
}
