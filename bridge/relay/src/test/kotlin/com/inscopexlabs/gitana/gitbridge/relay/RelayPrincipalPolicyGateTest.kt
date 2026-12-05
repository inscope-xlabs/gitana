/**
 * E5 — Mapped principal passes through the SAME BridgeService / RequestPipeline
 * policy gate as a local-transport request.
 *
 * Plan reference: §10 "Deficiencies" bullet 3.
 * Primary sources: bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/application/BridgeService.kt
 *                  bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/application/RequestPipeline.kt
 *                  bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/PolicyEngine.kt
 */
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayPrincipalPolicyGateTest {

    private fun mappedRelayPrincipal(agentId: String = "agent_e5_policy"): Principal {
        val mapped = PrincipalTestFixtures.newMapper().mapFromAssertion(
            PrincipalTestFixtures.fakeAssertion(agentId = agentId),
        ) as PrincipalMappingResult.Mapped
        return mapped.principal
    }

    @Test
    fun `relay-mapped principal reaches the same policy entry point as local`() = runTest {
        val harness = PrincipalTestFixtures.PolicySpyHarness()
        val relayPrincipal = mappedRelayPrincipal()
        val localPrincipal = Principal("local-agent-e5", TransportKind.LOCALHOST)

        val relayResp = harness.bridgeService.submit(
            harness.requestEnvelope("req-e5-relay-allow", relayPrincipal, ToolOperation.READ_FILE),
            harness.permitGuard(),
        )
        val localResp = harness.bridgeService.submit(
            harness.requestEnvelope("req-e5-local-allow", localPrincipal, ToolOperation.READ_FILE),
            harness.permitGuard(),
        )

        assertEquals(RequestState.SUCCEEDED, relayResp.state)
        assertEquals(RequestState.SUCCEEDED, localResp.state)
        assertEquals(2, harness.policyCalls.size)
        assertEquals(relayPrincipal, harness.policyCalls[0].request.principal)
        assertEquals(localPrincipal, harness.policyCalls[1].request.principal)
        assertEquals(PrincipalTestFixtures.SAFE_READ_PATH, harness.policyCalls[0].canonicalPath)
        assertEquals(PrincipalTestFixtures.SAFE_READ_PATH, harness.policyCalls[1].canonicalPath)
        assertTrue(harness.policyCalls[0].sessionActive)
        assertTrue(harness.policyCalls[1].sessionActive)
    }

    @Test
    fun `policy denial for relay principal returns denial not bypass`() = runTest {
        val harness = PrincipalTestFixtures.PolicySpyHarness()
        val relayPrincipal = mappedRelayPrincipal()

        val response = harness.bridgeService.submit(
            harness.requestEnvelope(
                requestId = "req-e5-relay-denied-repo",
                principal = relayPrincipal,
                operation = ToolOperation.READ_FILE,
                repo = PrincipalTestFixtures.UNALLOWED_REPO,
            ),
            harness.permitGuard(),
        )

        assertEquals(RequestState.REJECTED, response.state)
        assertNull(response.result)
        assertEquals(ErrorCode.POLICY_DENIED, response.error?.code)
        assertEquals(0, harness.dispatchCount.get())
        assertEquals(1, harness.policyCalls.size)
    }

    @Test
    fun `policy denial for relay principal is identical in shape to local denial`() = runTest {
        val harness = PrincipalTestFixtures.PolicySpyHarness()
        val relayPrincipal = mappedRelayPrincipal()
        val localPrincipal = Principal("local-agent-e5", TransportKind.LOCALHOST)

        val relayDenial = harness.bridgeService.submit(
            harness.requestEnvelope(
                requestId = "req-e5-relay-shape",
                principal = relayPrincipal,
                operation = ToolOperation.WRITE_FILE,
                repo = PrincipalTestFixtures.ALLOWED_REPO,
                path = PrincipalTestFixtures.PROTECTED_GIT_PATH,
            ),
            harness.permitGuard(),
        )
        val localDenial = harness.bridgeService.submit(
            harness.requestEnvelope(
                requestId = "req-e5-local-shape",
                principal = localPrincipal,
                operation = ToolOperation.WRITE_FILE,
                repo = PrincipalTestFixtures.ALLOWED_REPO,
                path = PrincipalTestFixtures.PROTECTED_GIT_PATH,
            ),
            harness.permitGuard(),
        )

        assertEquals(localDenial.state, relayDenial.state)
        assertEquals(RequestState.REJECTED, relayDenial.state)
        assertNull(relayDenial.result)
        assertNotNull(relayDenial.error)
        assertEquals(localDenial.error?.code, relayDenial.error?.code)
        assertEquals(localDenial.error?.category, relayDenial.error?.category)
        assertEquals(localDenial.error?.httpStatus, relayDenial.error?.httpStatus)
        assertEquals(localDenial.error?.executionState, relayDenial.error?.executionState)
        assertEquals(localDenial.error?.retryable, relayDenial.error?.retryable)
        assertEquals(localDenial.error?.message, relayDenial.error?.message)
        assertEquals(0, harness.dispatchCount.get())
    }

    @Test
    fun `local-transport and relay-transport paths converge at policy not before`() = runTest {
        val relayHarness = PrincipalTestFixtures.PolicySpyHarness()
        relayHarness.bridgeService.submit(
            relayHarness.requestEnvelope("req-e5-order-relay", mappedRelayPrincipal(), ToolOperation.WRITE_FILE, path = "docs/a.md"),
            relayHarness.permitGuard(),
        )
        assertEquals(listOf("guard", "policy", "approval", "guard", "guard", "dispatch"), relayHarness.callSequence.toList())

        val localHarness = PrincipalTestFixtures.PolicySpyHarness()
        localHarness.bridgeService.submit(
            localHarness.requestEnvelope(
                "req-e5-order-local",
                Principal("local-agent-e5", TransportKind.LOCALHOST),
                ToolOperation.WRITE_FILE,
                path = "docs/a.md",
            ),
            localHarness.permitGuard(),
        )
        assertEquals(localHarness.callSequence.toList(), relayHarness.callSequence.toList())
        assertTrue(relayHarness.callSequence.indexOf("policy") < relayHarness.callSequence.indexOf("dispatch"))
    }

    @Test
    fun `relay principal cannot use a transport-specific bypass`() = runTest {
        val harness = PrincipalTestFixtures.PolicySpyHarness(deleteBlockedByPolicy = true)
        val relayPrincipal = mappedRelayPrincipal()

        val blockedOp = harness.bridgeService.submit(
            harness.requestEnvelope("req-e5-bypass-op", relayPrincipal, ToolOperation.DELETE_FILE, path = "docs/a.md"),
            harness.permitGuard(),
        )
        val blockedBranch = harness.bridgeService.submit(
            harness.requestEnvelope(
                requestId = "req-e5-bypass-branch",
                principal = relayPrincipal,
                operation = ToolOperation.WRITE_FILE,
                path = "docs/a.md",
                branch = "main",
            ),
            harness.permitGuard(),
        )
        // `delete_file` must be denied at policy without touching approval or GitHub.
        assertEquals(RequestState.REJECTED, blockedOp.state)
        assertEquals(ErrorCode.POLICY_DENIED, blockedOp.error?.code)
        // Writing to protected `main` branch must require approval via PolicyEngineImpl despite RELAY transport.
        assertEquals(RequestState.SUCCEEDED, blockedBranch.state)
        assertEquals(1, harness.approvalCount.get())
        assertEquals(1, harness.dispatchCount.get())
        assertEquals(2, harness.policyCalls.size)
    }

    @Test
    fun `privacy - policy denial message contains no principal secrets`() = runTest {
        val harness = PrincipalTestFixtures.PolicySpyHarness()
        val sensitiveAgentId = "agent_policy_secret_9876"
        val sensitiveScope = "secret_scope_token_xyz"
        val assertion = PrincipalTestFixtures.fakeAssertion(
            agentId = sensitiveAgentId,
            scopes = listOf(sensitiveScope),
        )
        val mapped = PrincipalTestFixtures.newMapper().mapFromAssertion(assertion) as PrincipalMappingResult.Mapped

        val denial = harness.bridgeService.submit(
            harness.requestEnvelope(
                requestId = "req-e5-privacy-deny",
                principal = mapped.principal,
                operation = ToolOperation.READ_FILE,
                repo = PrincipalTestFixtures.UNALLOWED_REPO,
            ),
            harness.permitGuard(),
        )

        assertEquals(RequestState.REJECTED, denial.state)
        val errorSurface = "${denial.error?.message}|${denial.error}"
        assertNoSecretLeaks(
            errorSurface,
            listOf(sensitiveAgentId, sensitiveScope, mapped.principal.id),
        )
    }
}
