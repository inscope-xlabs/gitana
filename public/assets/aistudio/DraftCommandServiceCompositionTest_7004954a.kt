/**
 * E7 — Fail-closed composition: agent-content default off in production,
 * E9 gate injected, session termination drops drafts, committed follows B
 * lifecycle, no command cancels a committed request.
 *
 * Plan reference: §12 "Deficiencies" bullets 8 and 9; §12 "Required tests"
 * bullets 11, 12, 13.
 *
 * Plan warning (verbatim): *"The constructor default is permissive (`{ true }`);
 * verify BridgeGraph always injects E9 qualification and no production path
 * uses the permissive default."*
 *
 * This is a PROBABLE PRODUCTION DEFECT — the permissive default exists; the
 * question is whether any production path uses it. If item 8's BridgeGraph
 * assertion fails against current code, that is a production fix, not a test
 * weakening.
 *
 * Proves:
 *   - production composition passes a real E9 gate, not the permissive default
 *   - no production call site uses the 1-arg constructor (which defaults to { true })
 *   - agent-written content refused unless E9 qualification is present AND tier C reached
 *   - session revocation drops uncommitted drafts
 *   - session expiry drops uncommitted drafts
 *   - committed requests survive session termination (follow B lifecycle)
 *   - no command cancels a committed request
 *
 * LOCATION: this file may live in `app/src/test/kotlin/.../` if it needs to
 * construct the real `BridgeGraph`. See D-E7-6. If it lives in
 * `bridge/core/src/test/`, use a partial-graph fixture that reproduces the
 * production wiring.
 *
 * Depends on D-E7-6 (BridgeGraph) and D-E7-8 (session termination).
 */
package com.inscope.gitana.app // adjust if living in app/src/test

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class DraftCommandServiceCompositionTest {

    // ---------------------------------------------------------------
    // E9 gate injection at production composition
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — PROBABLE DEFECT: fail against current code expected")
    fun `production BridgeGraph injects real E9 qualification, not permissive default`() = runTest {
        TODO("construct BridgeGraph; reflect/inspect DraftCommandService; assert E9 gate is real, not { true }")
    }

    @Test @Ignore("E7: scaffold — PROBABLE DEFECT")
    fun `no production call site constructs DraftCommandService with the 1-arg default`() {
        TODO("static scan of production sources; or reflection over BridgeGraph fields")
    }

    // ---------------------------------------------------------------
    // Agent-content gate fail-closed
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — depends on D-E7-6")
    fun `agent-written content is refused when E9 qualification is absent`() = runTest {
        TODO("construct with E9 gate refusing; attempt agent-content command; assert refusal")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-6")
    fun `agent-written content is refused when tier C is not reached`() = runTest {
        TODO("construct with E9 gate present but tier < C; assert refusal")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-6")
    fun `agent-written content is accepted only when E9 tier C is present`() = runTest {
        TODO("positive control — tier C reached; assert acceptance")
    }

    // ---------------------------------------------------------------
    // Session termination
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold — depends on D-E7-8")
    fun `session revocation drops uncommitted draft`() = runTest {
        TODO("create draft; revoke session; assert draft gone")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-8")
    fun `session expiry drops uncommitted draft`() = runTest {
        TODO("create draft; expire session; assert draft gone")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-8")
    fun `committed request survives session termination (B lifecycle)`() = runTest {
        TODO("commit; revoke session; assert committed request still tracked for reconciliation")
    }

    @Test @Ignore("E7: scaffold — depends on D-E7-8")
    fun `no command cancels a committed request`() = runTest {
        TODO("commit; attempt cancel; assert cancel refused, committed request untouched")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E7: scaffold")
    fun `E9 gate refusal does not leak draft content or qualification details`() = runTest {
        TODO("assert error text is generic; no draft bytes, no tier value, no probe IDs")
    }
}