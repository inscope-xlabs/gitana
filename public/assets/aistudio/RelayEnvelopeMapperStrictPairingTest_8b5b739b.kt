/**
 * E4 — Strict frame type/payload pairing.
 *
 * Plan reference: §9 "Deficiencies" item 5.
 * Primary source: bridge/relay/.../RelayEnvelopeMapper.kt
 *
 * Proves that the mapper cannot be tricked into accepting:
 *   - a nav_reply payload tagged with type = nav_command
 *   - a nav_command payload tagged with type = nav_reply
 *   - a session_hello payload tagged with a control frame type
 *   - an unsupported frame type (unknown discriminant)
 *   - any pairing that mismatches a field required by the type
 */
package com.inscope.gitana.bridge.relay

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayEnvelopeMapperStrictPairingTest {

    // TODO: shared with envelopeTestFixtures.kt
    private fun validCommandJson(): ByteArray = fail("TODO: validCommandJson fixture")
    private fun validReplyJson(): ByteArray = fail("TODO: validReplyJson fixture")
    private fun validHelloJson(): ByteArray = fail("TODO: validHelloJson fixture")

    private fun withTypeField(_json: ByteArray, _type: String): ByteArray =
        fail("TODO: withTypeField fixture mutator")

    @Test @Ignore("E4: scaffold")
    fun `nav_command payload with nav_reply type is refused`() {
        TODO("mutate valid command payload's type to nav_reply; assert mapper rejects")
    }

    @Test @Ignore("E4: scaffold")
    fun `nav_reply payload with nav_command type is refused`() {
        TODO("mutate valid reply payload's type to nav_command; assert mapper rejects")
    }

    @Test @Ignore("E4: scaffold")
    fun `session_hello payload with control type is refused`() {
        TODO("assert mapper enforces type ↔ payload schema match")
    }

    @Test @Ignore("E4: scaffold")
    fun `unsupported frame type discriminant is refused`() {
        TODO("type = 'unknown_frame_v9'; assert mapper rejects with typed error")
    }

    @Test @Ignore("E4: scaffold")
    fun `nav_command missing a required field is refused`() {
        TODO("drop a required field from valid command; assert mapper rejects")
    }

    @Test @Ignore("E4: scaffold")
    fun `nav_command with extra unexpected field is refused or tolerated per contract`() {
        TODO("add unexpected field; assert behaviour matches contract — confirm from schema")
    }

    @Test @Ignore("E4: scaffold")
    fun `privacy: mapper rejection error does not echo payload content`() {
        TODO("assert error message contains no field values from the payload")
    }
}