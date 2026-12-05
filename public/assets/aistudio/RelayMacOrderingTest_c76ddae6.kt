/**
 * E4 — MAC-before-parse ordering at the RelayClient boundary.
 *
 * Plan reference: §9 "Deficiencies" item 2.
 * Primary sources: bridge/relay/.../RelayClient.kt
 *                  bridge/relay/.../RelayEnvelopeMapper.kt
 *
 * Proves that when a payload arrives with an invalid MAC, the client:
 *   - rejects it before invoking RelayEnvelopeMapper.parse
 *   - rejects it before forwarding to the adapter/callback
 *   - does NOT surface the malformed-payload error path (which would leak
 *     that the payload was read at all)
 *
 * This is the sharpest ordering assertion in E4. Without it, a refactor could
 * accidentally parse-then-verify and no existing test would catch it.
 *
 * Depends on D-E4-3 (mapper testability) being closed.
 */
package com.inscope.gitana.bridge.relay // match RelayClient.kt package

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayMacOrderingTest {

    // TODO: after D-E4-3, install a spy/mock mapper that records parse() calls.
    // If the mapper is final and not injectable, this test cannot proceed —
    // escalate per D-E4-3 rather than weakening the assertion.
    private fun withSpyMapper(_onParse: () -> Unit = {}): Unit =
        fail("TODO: withSpyMapper helper not implemented — see D-E4-3")

    private fun sendFrameWithInvalidMac(_payload: ByteArray): Unit =
        fail("TODO: sendFrameWithInvalidMac helper not implemented")

    @Test @Ignore("E4: scaffold — depends on D-E4-3")
    fun `invalid MAC on valid payload is rejected before parse`() = runTest {
        TODO("send valid envelope with flipped MAC bit; assert mapper.parse calls == 0")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-3")
    fun `invalid MAC on malformed payload is rejected before parse`() = runTest {
        TODO("send non-JSON payload with invalid MAC; assert mapper.parse == 0 AND no JSON parse error surfaced")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-3")
    fun `invalid MAC does not reach adapter or emit callback`() = runTest {
        TODO("assert no emit/callback invoked after invalid-MAC rejection")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-3")
    fun `invalid MAC error does not reveal payload content`() = runTest {
        TODO("assert exception message does not include payload bytes, MAC key, or nonce")
    }

    @Test @Ignore("E4: scaffold — depends on D-E4-3")
    fun `valid MAC passes through to parse (positive control)`() = runTest {
        TODO("send valid frame; assert mapper.parse == 1; assert callback invoked")
    }

    @Test @Ignore("E4: scaffold")
    fun `privacy: MAC rejection exception contains no secret material`() = runTest {
        TODO("assert exception toString/message excludes MAC key, nonce, credential")
    }
}