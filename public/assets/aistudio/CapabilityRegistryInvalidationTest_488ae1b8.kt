/**
 * E8 — Session end / revoke / grant change invalidates immediately.
 *
 * Plan reference: §13 "Deficiencies" item 9;
 *                  §13 "Required tests" bullet 7.
 *
 * Proves:
 *   - session end invalidates all capabilities bound to that session
 *   - session revoke invalidates all capabilities bound to that session
 *   - grant change invalidates capabilities bound to the affected grant
 *   - invalidation is IMMEDIATE — not eventual, not after a TTL
 *   - invalidation clears the retry cache too, not just the binding
 *   - capabilities on unrelated sessions/grants are unaffected
 *
 * Depends on D-E8-8 (lifecycle notification).
 */
package com.inscope.gitana.bridge.core.session

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class CapabilityRegistryInvalidationTest {

    private fun newRegistryUnderTest(): FakeCapabilityRegistry =
        fail("TODO: newRegistryUnderTest helper")

    private fun dispatchSpy(_registry: FakeCapabilityRegistry): DispatchSpy =
        fail("TODO: dispatchSpy helper")

    // ---------------------------------------------------------------
    // Session end
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-8")
    fun `session end invalidates capabilities on that session`() = runTest {
        TODO("issue; end session; present; assert refused")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-8")
    fun `session end is immediate — no window where capability still works`() = runTest {
        TODO("end session; present immediately; assert refused with zero dispatch")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-8")
    fun `session end does not affect other sessions`() = runTest {
        TODO("issue for A and B; end A; present B; assert B dispatches")
    }

    // ---------------------------------------------------------------
    // Session revoke
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-8")
    fun `session revoke invalidates capabilities on that session`() = runTest {
        TODO("issue; revoke; present; assert refused")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-8")
    fun `session revoke also clears the retry cache`() = runTest {
        TODO("present; cache populated; revoke; retry; assert cache miss")
    }

    // ---------------------------------------------------------------
    // Grant change
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-8")
    fun `grant change invalidates capabilities bound to the grant`() = runTest {
        TODO("issue with grant g1; change grant to g2; present; assert refused")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-8")
    fun `grant change does not affect capabilities on other grants`() = runTest {
        TODO("issue on g1 and g2; change g1; present g2; assert dispatches")
    }

    // ---------------------------------------------------------------
    // Cache clearing on invalidation
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-8")
    fun `session end clears the retry cache`() = runTest {
        TODO("present; end session; attempt retry; assert cache miss")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `invalidation logs contain no capability value or session id`() = runTest {
        TODO("capture logger; assert redacted")
    }
}