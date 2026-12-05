/**
 * E5 — Mapped principal passes through the SAME BridgeService policy gate
 * as a local-transport request.
 *
 * Plan reference: §10 "Deficiencies" bullet 3.
 * Primary source: bridge/core/.../BridgeService.kt (access gate / policy graph)
 *
 * Proves that a `relay-agent:*` principal goes through the same authorization
 * code path as a `LOCAL`-transport principal. The failure mode this test
 * catches: a relay path that bypasses policy because it "came from the
 * phone" or because transport-dispatch happens before policy check.
 *
 * Depends on D-E5-5 (policy gate entry point) and D-E5-8 (CREATE vs ENHANCE).
 *
 * If D-E5-8 finds existing BridgeService policy tests that parameterize over
 * principal origin, convert this file into an enhancement of that suite and
 * delete this scaffold.
 */
package com.inscope.gitana.bridge.core // adjust to BridgeService package

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayPrincipalPolicyGateTest {

    // TODO: instrument the gate — spy or observer on the policy entry point.
    private fun withPolicySpy(): Unit =
        fail("TODO: withPolicySpy helper — see D-E5-5")

    // TODO: submit a request with a given Principal, from a given transport.
    private fun submit(
        _principal: Any,
        _operation: String,
        _path: String,
    ): Unit = fail("TODO: submit helper")

    @Test @Ignore("E5: scaffold — depends on D-E5-5")
    fun `relay-mapped principal reaches the same policy entry point as local`() = runTest {
        TODO("submit relay-principal request; assert policy spy invoked")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-5")
    fun `policy denial for relay principal returns denial, not bypass`() = runTest {
        TODO("submit an operation the principal is not allowed; assert denial")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-5")
    fun `policy denial for relay principal is identical in shape to local denial`() = runTest {
        TODO("compare relay-denial vs local-denial response shape — must be equivalent")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-5")
    fun `local-transport and relay-transport paths converge at policy, not before`() = runTest {
        TODO("assert transport dispatch happens AFTER policy for both")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-5")
    fun `relay principal cannot use a transport-specific bypass`() = runTest {
        TODO("assert no code path keyed on transport==RELAY short-circuits policy")
    }

    @Test @Ignore("E5: scaffold")
    fun `privacy: policy denial message contains no principal secrets`() = runTest {
        TODO("assert denial text does not echo assertion, tokens, or agent_id")
    }
}