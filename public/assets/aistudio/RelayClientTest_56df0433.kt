/**
 * E3 — Outbound WSS handshake and authenticated session_hello.
 *
 * Plan reference: §8 "Required tests" bullet 1.
 * Primary source: bridge/relay/src/main/kotlin/.../RelayClient.kt
 *
 * Proves:
 *   - the client opens an OUTBOUND WSS connection (no inbound listener)
 *   - it authenticates with the relay-device credential
 *   - it receives the relay nonce and replies with an authenticated
 *     session_hello carrying matching MAC
 *
 * Harness assumption: @cloudflare/vitest-pool-workers not used here.
 * Kotlin test uses MockWebServer for WSS simulation. Confirm the OkHttp 5.4.0
 * package for MockWebServer (mockwebserver3 vs okhttp3.mockwebserver) before
 * writing bodies — see index "Discovery tasks."
 */
package com.inscope.gitana.bridge.relay // <-- match RelayClient.kt exactly

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayClientTest {

    // TODO: helper — spin up a MockWebServer that accepts a WebSocket upgrade
    // and returns a programmable relay nonce. Used by every test in this file.
    private fun withMockRelay(_onUpgrade: (nonce: ByteArray) -> Unit): Unit =
        fail("TODO: withMockRelay helper not implemented")

    // TODO: helper — construct a RelayClient with a fake relay credential,
    // fake device credential, and the mock relay's URL.
    private fun newClientUnderTest(_url: String): Unit =
        fail("TODO: newClientUnderTest helper not implemented")

    @Test
    @Ignore("E3: scaffold — implement after discovery tasks complete")
    fun `client opens outbound WSS only, no inbound listener bound`() = runTest {
        TODO("assert no ServerSocket/InetAddress bind; assert MockWebServer received upgrade")
    }

    @Test
    @Ignore("E3: scaffold")
    fun `session_hello is authenticated with device nonce + relay nonce + session id`() = runTest {
        TODO("assert session_hello carries MAC computed over contract-specified fields")
    }

    @Test
    @Ignore("E3: scaffold")
    fun `session_hello includes relay-device credential, not GitHub PAT`() = runTest {
        TODO("assert upgrade header carries relay credential; assert no PAT substring present")
    }

    @Test
    @Ignore("E3: scaffold")
    fun `handshake completes within configured timeout under normal conditions`() = runTest {
        TODO("assert handshake done before RelayConfig.handshakeTimeout elapses")
    }

    @Test
    @Ignore("E3: scaffold")
    fun `client exposes ready state only after session_hello accepted`() = runTest {
        TODO("assert state transitions: Disconnected -> Handshaking -> Ready")
    }

    @Test
    @Ignore("E3: scaffold")
    fun `client reconnects do not leak previous session state into next handshake`() = runTest {
        TODO("assert fresh device nonce generated on reconnect")
    }

    // Privacy: assertions live here, not in a ninth file.
    @Test
    @Ignore("E3: scaffold")
    fun `privacy: exceptions on handshake failure contain no credential, MAC key, or nonce`() = runTest {
        TODO("trigger handshake failure; assert toString()/message of thrown does not contain secrets")
    }
}