/**
 * E5 — Missing/malformed assertion or session principal must reject; no
 * anonymous or default privileged principal; navigation-assertion rejection.
 *
 * Plan reference: §10 "Deficiencies" bullet 6, plus the current-evidence
 * claim: "Navigation frames carrying an assertion are rejected."
 * Primary source: bridge/relay/.../RelayPrincipalMapper.kt
 *
 * Proves the fail-closed baseline for E5:
 *   - null / missing assertion → reject
 *   - malformed assertion (JSON, missing fields, wrong types) → reject
 *   - missing session → reject
 *   - no anonymous principal fallback
 *   - no default privileged principal fallback
 *   - navigation frame carrying an assertion → reject (defensive test on
 *     current-evidence claim)
 */
package com.inscope.gitana.bridge.relay

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayPrincipalRejectionTest {

    private fun mapOrNull(_assertion: Any?): Unit =
        fail("TODO: mapOrNull helper")

    private fun mapWithNullSession(): Unit =
        fail("TODO: mapWithNullSession helper")

    // ---------------------------------------------------------------
    // Missing assertion
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold")
    fun `null assertion is rejected, not mapped to anonymous`() {
        TODO("pass null; assert rejected; assert no Principal with id containing 'anonymous'")
    }

    @Test @Ignore("E5: scaffold")
    fun `empty assertion object is rejected`() {
        TODO("pass {}; assert rejected with schema error")
    }

    // ---------------------------------------------------------------
    // Malformed assertion
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold")
    fun `non-JSON assertion payload is rejected`() {
        TODO("pass non-JSON bytes; assert rejected before any parse error surfaces")
    }

    @Test @Ignore("E5: scaffold")
    fun `assertion missing required field is rejected`() {
        TODO("drop agent_id; drop asserted_by; assert each rejected")
    }

    @Test @Ignore("E5: scaffold")
    fun `assertion with wrong field types is rejected`() {
        TODO("agent_id as number; scopes as string; assert each rejected")
    }

    // ---------------------------------------------------------------
    // Session principal
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold")
    fun `missing session principal is rejected`() {
        TODO("null/absent session; assert rejected")
    }

    @Test @Ignore("E5: scaffold")
    fun `malformed session principal is rejected`() {
        TODO("missing session id; assert rejected")
    }

    // ---------------------------------------------------------------
    // No default fallback
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold")
    fun `no anonymous principal is produced on any rejection path`() {
        TODO("capture every rejection; assert none produce a Principal")
    }

    @Test @Ignore("E5: scaffold")
    fun `no default privileged principal is produced on any rejection path`() {
        TODO("assert no Principal with elevated scopes / admin / system id")
    }

    // ---------------------------------------------------------------
    // Navigation-assertion rejection (current-evidence claim)
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold")
    fun `navigation frame carrying an assertion is rejected, not mapped`() {
        TODO("send nav_command with an embedded assertion; assert mapper rejects")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold")
    fun `privacy: rejection exceptions contain no assertion content or session id`() {
        TODO("assert error text does not echo agent_id, sessionId, requestId, tokens")
    }
}