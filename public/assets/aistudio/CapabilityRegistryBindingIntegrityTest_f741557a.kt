/**
 * E8 — Binding tuple integrity + capability format/entropy/uniqueness.
 *
 * Plan reference: §13 "Deficiencies" item 3 (binding integrity);
 *                  §13 "Required tests" bullet 1 (format/entropy/uniqueness);
 *                  §13 "Required tests" bullet 2 (wrong binding refused).
 *
 * Two orthogonal concerns share this file:
 *   A. What IS a capability? (format, character set, entropy source, uniqueness)
 *   B. Does every binding member match, and is the digest immutable?
 *
 * The binding tuple is {session, grant digest, node, expected sequence,
 * permitted commands} per §13 current-evidence. "Permitted commands" may be
 * more than one value — record from D-E8-3.
 *
 * For each binding member:
 *   - Correct value accepted
 *   - Wrong value refused
 *   - Absent value refused
 *   - Digest alone does not substitute for full-tuple check
 *
 * Depends on D-E8-3 (surface), D-E8-9 (format/entropy).
 */
package com.inscope.gitana.bridge.core.session

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class CapabilityRegistryBindingIntegrityTest {

    private fun newRegistryUnderTest(): FakeCapabilityRegistry =
        fail("TODO: newRegistryUnderTest helper — see D-E8-3")

    // ---------------------------------------------------------------
    // Format — what is a capability?
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-9")
    fun `issued capability has cap_ prefix`() {
        TODO("assert prefix == 'cap_'")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-9")
    fun `issued capability has 22 base64url characters after prefix`() {
        TODO("assert length and character set")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-9")
    fun `issued capability contains no non-base64url characters`() {
        TODO("assert character set")
    }

    // ---------------------------------------------------------------
    // Entropy — SecureRandom and uniqueness
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-9")
    fun `issued capabilities use SecureRandom, not Random or Math random`() {
        TODO("bytecode inspect, constructor spy, or static-analysis assertion")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-9")
    fun `100 issued capabilities are unique`() {
        TODO("issue 100; assert set size == 100")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-9")
    fun `100 issued capabilities show no obvious sequential pattern`() {
        TODO("statistical sanity — no sequential values, no repeated payload fragments")
    }

    // ---------------------------------------------------------------
    // Binding — correct case
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-3")
    fun `correct binding is accepted and dispatches`() {
        TODO("present with correct session/grant/node/seq/commands; assert dispatch")
    }

    // ---------------------------------------------------------------
    // Binding — each member refused when wrong
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-3")
    fun `wrong session id is refused`() {
        TODO("present with mismatched session; assert refusal, zero dispatch")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-3")
    fun `wrong grant digest is refused`() {
        TODO("same for grant")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-3")
    fun `wrong node is refused`() {
        TODO("same for node")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-3")
    fun `wrong expected sequence is refused`() {
        TODO("same for sequence")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-3")
    fun `wrong permitted commands is refused`() {
        TODO("same for permitted commands")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-3")
    fun `missing binding member is refused`() {
        TODO("omit one; assert refusal")
    }

    // ---------------------------------------------------------------
    // Digest independence
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `bindingDigest cannot be substituted for full tuple check`() {
        TODO("construct entry with valid digest but wrong member; assert refusal")
    }

    @Test @Ignore("E8: scaffold")
    fun `altering one member without recomputing digest does not grant access`() {
        TODO("mutate tuple; assert refusal")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `binding refusal does not echo the capability value`() {
        TODO("assert error text excludes the capability string")
    }
}