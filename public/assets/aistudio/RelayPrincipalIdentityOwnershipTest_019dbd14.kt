/**
 * E5 — Principal / session / request ID / timestamps are phone-owned, never
 * copied from relay or agent navigation frames.
 *
 * Plan reference: §10 "Deficiencies" bullet 4.
 * Primary sources: bridge/relay/.../RelayPrincipalMapper.kt
 *                  phone session store
 *
 * The threat: an agent or relay payload supplies a fabricated sessionId,
 * requestId, or timestamp. The mapper must IGNORE those fields and use the
 * phone's session record instead. This is a trust-boundary property, not a
 * parsing property — a valid-looking assertion with a forged session ID must
 * still be mapped to the phone's real session.
 *
 * Depends on D-E5-6 (phone session state shape) being closed.
 */
package com.inscope.gitana.bridge.relay

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayPrincipalIdentityOwnershipTest {

    private fun mapWithSession(
        _phoneSession: FakeSession,
        _framePayload: Map<String, Any?>,
    ): Unit = fail("TODO: mapWithSession helper — see D-E5-6")

    // ---------------------------------------------------------------
    // Principal ID
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold — depends on D-E5-6")
    fun `mapped principal id uses relay-agent prefix and phone-owned agent id`() {
        TODO("assert id == 'relay-agent:<phone-session agent id>'")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-6")
    fun `principal id is not overwritten by a frame-supplied agent id`() {
        TODO("frame payload carries agent_id=attacker; mapped id uses phone's value")
    }

    // ---------------------------------------------------------------
    // Session ID
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold — depends on D-E5-6")
    fun `mapped session id is the phone session's id`() {
        TODO("assert mapped.session.id == phoneSession.id")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-6")
    fun `frame-supplied session id is ignored`() {
        TODO("frame carries sessionId=<attacker>; mapped session.id still == phoneSession.id")
    }

    // ---------------------------------------------------------------
    // Request ID
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold — depends on D-E5-6")
    fun `request id is phone-owned, not copied from frame`() {
        TODO("frame carries requestId=<forged>; mapped requestId != forged value")
    }

    // ---------------------------------------------------------------
    // Timestamps
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold — depends on D-E5-6")
    fun `mapped timestamps derive from phone clock, not frame payload`() {
        TODO("frame carries issuedAt=<far past>; mapped timestamp ~ phone now")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-6")
    fun `mapped timestamps do not echo any frame-supplied timestamp`() {
        TODO("assert no equality with any timestamp field in the frame")
    }

    // ---------------------------------------------------------------
    // Navigation-frame exception
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold")
    fun `navigation frame carrying an assertion is rejected, not mapped`() {
        TODO("per current-evidence claim; assert mapper rejects before producing a principal")
    }

    @Test @Ignore("E5: scaffold")
    fun `privacy: ownership rejection does not echo forged values`() {
        TODO("assert error text does not reveal frame-supplied agent_id, sessionId, requestId")
    }
}