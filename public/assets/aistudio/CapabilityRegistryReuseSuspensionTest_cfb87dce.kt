/**
 * E8 — LINK_REUSE must actually suspend the session and alert the operator.
 *
 * Plan reference: §13 "Deficiencies" item 7;
 *                  §13 "Required tests" bullet 5.
 *
 * Plan warning (verbatim): *"`LINK_REUSE` must actually suspend the session
 * and alert the operator, not merely return a flag no caller handles."*
 *
 * This is a PROBABLE PRODUCTION DEFECT — the plan flags that the flag may be
 * returned but no caller acts on it. If item 6's tests fail against current
 * code, that is a production wiring fix (not a return-value fix), not a test
 * weakening.
 *
 * Two failure modes:
 *   A. The flag is returned but no caller inspects it (dead result).
 *   B. A caller inspects it but does not suspend the session or alert the
 *      operator (partial wiring).
 *
 * Both must be closed. This is the sharpest Standard 2-adjacent test in E8 —
 * if the flag is dead, the entire reuse-detection mechanism is theatre.
 *
 * Depends on D-E8-6 (LINK_REUSE trace).
 */
package com.inscope.gitana.bridge.core.session

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class CapabilityRegistryReuseSuspensionTest {

    private fun newGraphWithSessionSpy(): FakeSessionSpy =
        fail("TODO: newGraphWithSessionSpy helper — see D-E8-6")

    private fun newGraphWithAlertSpy(): FakeAlertSpy =
        fail("TODO: newGraphWithAlertSpy helper")

    // ---------------------------------------------------------------
    // Trigger LINK_REUSE
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-6")
    fun `second present with different fingerprint triggers LINK_REUSE`() = runTest {
        TODO("present; present different; assert result == LINK_REUSE")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-6")
    fun `retry outside 90-second window triggers LINK_REUSE`() = runTest {
        TODO("present; advance clock 91s; present identical; assert LINK_REUSE")
    }

    // ---------------------------------------------------------------
    // Session suspension is invoked
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — PROBABLE DEFECT: no caller may act on the flag")
    fun `LINK_REUSE invokes session suspend`() = runTest {
        TODO("trigger LINK_REUSE; assert sessionSpy.suspendCalled == 1")
    }

    @Test @Ignore("E8: scaffold — PROBABLE DEFECT")
    fun `LINK_REUSE does not merely return a flag with no caller action`() = runTest {
        TODO("assert side effect present; not just 'result == LINK_REUSE'")
    }

    @Test @Ignore("E8: scaffold — PROBABLE DEFECT")
    fun `LINK_REUSE on one session does not suspend unrelated sessions`() = runTest {
        TODO("trigger on session A; assert session B not suspended")
    }

    // ---------------------------------------------------------------
    // Operator alert is invoked
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — PROBABLE DEFECT: no caller may act on the flag")
    fun `LINK_REUSE emits operator alert`() = runTest {
        TODO("trigger; assert alertSpy.callCount == 1")
    }

    @Test @Ignore("E8: scaffold")
    fun `operator alert contains no capability value or reply bytes`() = runTest {
        TODO("assert alert text is generic")
    }

    // ---------------------------------------------------------------
    // Post-suspension state
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `after LINK_REUSE suspension, further presents refuse without dispatching`() = runTest {
        TODO("assert subsequent present refuses at session-level, not capability-level")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `suspension logs contain no capability, session id, or reply bytes`() = runTest {
        TODO("capture logger; assert redacted")
    }
}