/**
 * E6 — Six-digit-number non-disclosure: the no-op detection block must
 * become a real rejection.
 *
 * Plan reference: §11 "Deficiencies" bullet 4: "The source contains a
 * six-digit-number detection block with no rejection action. Enforce
 * challenge non-disclosure by construction and tests, not a no-op check."
 *
 * This is the only E6 item requiring a PRODUCTION FIX. The tests below
 * assert the FIXED behaviour. They will fail against current code. That is
 * the point. See index Prerequisites.
 *
 * The threat: any agent-facing surface (panel fields, lastOutcome,
 * draftSummary, error messages) must never contain a six-digit number that
 * could be interpreted as the pairing challenge. Random six-digit sequences
 * appearing in legitimate content (a commit SHA fragment, a phone number,
 * an error code) must be distinguished from the challenge itself.
 *
 * Two orthogonal assertions:
 *   1. The challenge value, if it appears anywhere in agent-facing output,
 *      must be rejected (refused / scrubbed), not passed through.
 *   2. The no-op detection block must be reachable from every surface that
 *      can carry the challenge.
 *
 * Depends on D-E6-7 (no-op block location) and D-E6-3 (session record).
 */
package com.inscope.gitana.bridge.core.session

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class NavigationPanelChallengeNonDisclosureTest {

    private fun newSessionAwaitingWithChallenge(_challenge: String): FakeSession =
        fail("TODO: newSessionAwaitingWithChallenge helper — see D-E6-3")

    private fun panelWithInjected(
        _field: String,
        _value: String,
    ): String = fail("TODO: panelWithInjected helper")

    // ---------------------------------------------------------------
    // The challenge value must be refused on every surface
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-7 (production fix required)")
    fun `challenge in lastOutcome is refused or scrubbed`() {
        TODO("inject challenge into lastOutcome; assert panel does not contain it")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-7 (production fix required)")
    fun `challenge in draftSummary is refused or scrubbed`() {
        TODO("same for draftSummary")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-7 (production fix required)")
    fun `challenge in COMMANDS block is refused or scrubbed`() {
        TODO("same for COMMANDS block parameters")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-7 (production fix required)")
    fun `challenge in error message is refused or scrubbed`() {
        TODO("force an error whose message includes the challenge; assert it is scrubbed")
    }

    // ---------------------------------------------------------------
    // Legitimate six-digit numbers must not be false-positived
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-7")
    fun `legitimate six-digit number in a non-challenge context is not scrubbed`() {
        TODO("inject a six-digit number while challenge is different; assert present")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-7")
    fun `six-digit number in commit SHA fragment is not scrubbed`() {
        TODO("inject '123abc' or similar; assert not treated as challenge")
    }

    // ---------------------------------------------------------------
    // Reachability from every surface
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-7")
    fun `detection runs on every surface that can carry the challenge`() {
        TODO("enumerate surfaces; assert each fails when challenge injected")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-7 (production fix required)")
    fun `no-op detection block has been replaced with a real rejection`() {
        TODO("assert that encountering the challenge raises a defined error/scrub, not silent pass-through")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold")
    fun `privacy: detection rejection does not echo the challenge value`() {
        TODO("assert error text is generic, not 'challenge 123456 leaked from lastOutcome'")
    }
}