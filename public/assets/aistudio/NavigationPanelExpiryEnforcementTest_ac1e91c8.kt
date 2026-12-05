/**
 * E6 — Every panel-construction call path checks expiry before building.
 *
 * Plan reference: §11 "Deficiencies" bullet 3: "NavigationPanelBuilder
 * delegates expiry checking to its caller; prove every call path checks
 * expiry before panel construction."
 *
 * This is the sharpest "delegation is fragile" test. The panel builder itself
 * doesn't check expiry — its callers do. If even one call path forgets, a
 * stale panel is shown and agent-facing data leaks into an expired session.
 *
 * Approach: enumerate every caller of NavigationPanelBuilder (or its factory
 * entry points), for each caller assert that an expired session produces
 * no panel (or a refusal state), never a panel with stale content.
 *
 * Depends on D-E6-3 (session record) and D-E6-8 (state machine).
 */
package com.inscope.gitana.bridge.core.session

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class NavigationPanelExpiryEnforcementTest {

    // TODO: enumerate callers via reflection, sealed dispatch, or a manually
    // maintained list. Manually maintained is acceptable if documented.
    private fun knownCallersOfPanelBuilder(): List<String> =
        fail("TODO: knownCallersOfPanelBuilder — see D-E6-8")

    private fun newExpiredSession(): FakeSession =
        fail("TODO: newExpiredSession helper")

    // ---------------------------------------------------------------
    // Per-caller enforcement
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `every caller rejects an expired session before building a panel`() {
        TODO("for each caller: invoke with expired session; assert no panel produced")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `every caller produces a valid panel for a live session`() {
        TODO("positive control — ensure the refusal assertion above is not vacuous")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `no caller delegates expiry checking to another caller`() {
        TODO("for each caller: invoke in isolation with expired session; assert it refuses on its own")
    }

    // ---------------------------------------------------------------
    // State-driven expiry vs clock-driven expiry
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `callers refuse when state is expired (state-driven)`() {
        TODO("construct session in expired state; assert refusal")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `callers refuse when clock past expiry but state still awaiting (clock-driven)`() {
        TODO("construct session whose TTL elapsed but state not yet transitioned; assert refusal")
    }

    // ---------------------------------------------------------------
    // Privacy on refusal
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold")
    fun `refusal response on expiry does not leak panel contents`() {
        TODO("assert refusal error contains no STATE/TASK/DRAFT/LAST/COMMANDS content")
    }
}