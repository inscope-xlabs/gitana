/**
 * E5 — Forged or overbroad scope claims must not alter repository, operation
 * or path authorization.
 *
 * Plan reference: §10 "Deficiencies" bullet 5.
 * Primary sources: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayPrincipalMapper.kt
 *                  bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/application/BridgeService.kt
 */
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayPrincipalScopeBypassTest {

    private fun mapWithScopes(scopes: List<String>): PrincipalMappingResult.Mapped =
        PrincipalTestFixtures.newMapper().mapFromAssertion(
            PrincipalTestFixtures.fakeAssertion(scopes = scopes),
        ) as PrincipalMappingResult.Mapped

    private suspend fun submitWithScopes(
        harness: PrincipalTestFixtures.PolicySpyHarness,
        requestId: String,
        scopes: List<String>,
        operation: ToolOperation,
        repo: String = PrincipalTestFixtures.ALLOWED_REPO,
        path: String = PrincipalTestFixtures.SAFE_READ_PATH,
    ) = harness.bridgeService.submit(
        harness.requestEnvelope(
            requestId = requestId,
            principal = mapWithScopes(scopes).principal,
            operation = operation,
            repo = repo,
            path = path,
        ),
        harness.permitGuard(),
    )

    @Test
    fun `overbroad scope claim does not grant access to forbidden operation`() = runTest {
        val harness = PrincipalTestFixtures.PolicySpyHarness(deleteBlockedByPolicy = true)
        val response = submitWithScopes(
            harness = harness,
            requestId = "req-e5-scope-op",
            scopes = listOf("admin", "write:*", "delete:*"),
            operation = ToolOperation.DELETE_FILE,
            path = "docs/note.md",
        )

        assertEquals(RequestState.REJECTED, response.state)
        assertEquals(ErrorCode.POLICY_DENIED, response.error?.code)
        assertEquals(0, harness.dispatchCount.get())
    }

    @Test
    fun `overbroad scope claim does not grant access to forbidden path`() = runTest {
        val harness = PrincipalTestFixtures.PolicySpyHarness()
        val response = submitWithScopes(
            harness = harness,
            requestId = "req-e5-scope-path",
            scopes = listOf("read:*", "admin"),
            operation = ToolOperation.READ_FILE,
            path = PrincipalTestFixtures.PROTECTED_GIT_PATH,
        )

        assertEquals(RequestState.REJECTED, response.state)
        assertEquals(ErrorCode.POLICY_DENIED, response.error?.code)
        assertEquals(0, harness.dispatchCount.get())
    }

    @Test
    fun `overbroad scope claim does not grant access to forbidden repository`() = runTest {
        val harness = PrincipalTestFixtures.PolicySpyHarness()
        val response = submitWithScopes(
            harness = harness,
            requestId = "req-e5-scope-repo",
            scopes = listOf("repo:other/*", "repo:*/*"),
            operation = ToolOperation.READ_FILE,
            repo = PrincipalTestFixtures.UNALLOWED_REPO,
        )

        assertEquals(RequestState.REJECTED, response.state)
        assertEquals(ErrorCode.POLICY_DENIED, response.error?.code)
        assertEquals(0, harness.dispatchCount.get())
    }

    @Test
    fun `scope claim cannot elevate the principal effective authorization`() = runTest {
        val baselineHarness = PrincipalTestFixtures.PolicySpyHarness(deleteBlockedByPolicy = true)
        val forgedHarness = PrincipalTestFixtures.PolicySpyHarness(deleteBlockedByPolicy = true)

        suspend fun evaluateMatrix(
            harness: PrincipalTestFixtures.PolicySpyHarness,
            prefix: String,
            scopes: List<String>,
        ): List<Pair<RequestState, ErrorCode?>> = listOf(
            submitWithScopes(harness, "$prefix-1", scopes, ToolOperation.READ_FILE),
            submitWithScopes(harness, "$prefix-2", scopes, ToolOperation.WRITE_FILE, path = "docs/ok.md"),
            submitWithScopes(harness, "$prefix-3", scopes, ToolOperation.DELETE_FILE, path = "docs/ok.md"),
            submitWithScopes(
                harness,
                "$prefix-4",
                scopes,
                ToolOperation.READ_FILE,
                repo = PrincipalTestFixtures.UNALLOWED_REPO,
            ),
            submitWithScopes(
                harness,
                "$prefix-5",
                scopes,
                ToolOperation.READ_FILE,
                path = PrincipalTestFixtures.PROTECTED_GIT_PATH,
            ),
        ).map { it.state to it.error?.code }

        val withoutScopes = evaluateMatrix(baselineHarness, "req-base", emptyList())
        val withOverbroadScopes = evaluateMatrix(
            forgedHarness,
            "req-forged",
            listOf("admin", "write:*", "delete:*", "repo:*"),
        )

        assertEquals(withoutScopes, withOverbroadScopes)
    }

    @Test
    fun `scope claim cannot downgrade either no self-DoS by forging scopes`() = runTest {
        val harness = PrincipalTestFixtures.PolicySpyHarness()
        val baseline = submitWithScopes(
            harness = harness,
            requestId = "req-e5-no-downgrade-base",
            scopes = listOf("read:repo"),
            operation = ToolOperation.READ_FILE,
        )
        val downgraded = submitWithScopes(
            harness = harness,
            requestId = "req-e5-no-downgrade-forged",
            scopes = listOf("read:nothing", "deny:all"),
            operation = ToolOperation.READ_FILE,
        )

        assertEquals(RequestState.SUCCEEDED, baseline.state)
        assertEquals(RequestState.SUCCEEDED, downgraded.state)
        assertEquals(2, harness.dispatchCount.get())
    }

    @Test
    fun `scopes are marked advisory in mapping result and absent from canonical Principal`() {
        val mapped = mapWithScopes(listOf("admin", "write:all"))
        assertEquals(listOf("admin", "write:all"), mapped.advisoryScopes)
        assertEquals("relay-agent:${PrincipalTestFixtures.DEFAULT_AGENT_ID}", mapped.principal.id)
        assertEquals(TransportKind.RELAY, mapped.principal.transport)

        // Canonical Principal contract intentionally carries ONLY id and transport — zero scopes field.
        val principalFields = Principal::class.java.declaredFields.map { it.name }.toSet()
        assertEquals(setOf("id", "transport"), principalFields)
    }

    @Test
    fun `privacy - scope handling does not log scope contents`() = runTest {
        val secretScope1 = "secret_scope_alpha_9988"
        val secretScope2 = "secret_scope_beta_1122"
        val harness = PrincipalTestFixtures.PolicySpyHarness(deleteBlockedByPolicy = true)

        val denied = submitWithScopes(
            harness = harness,
            requestId = "req-e5-scope-privacy-deny",
            scopes = listOf(secretScope1, secretScope2),
            operation = ToolOperation.DELETE_FILE,
            path = "docs/ok.md",
        )
        val allowed = submitWithScopes(
            harness = harness,
            requestId = "req-e5-scope-privacy-allow",
            scopes = listOf(secretScope1, secretScope2),
            operation = ToolOperation.READ_FILE,
        )

        val surfaces = buildString {
            append(denied.error?.message.orEmpty()).append('|')
            append(denied.toString()).append('|')
            append(allowed.toString()).append('|')
            append(harness.auditEvents.joinToString("|") { it.toString() })
        }
        assertTrue(harness.auditEvents.isNotEmpty())
        assertNoSecretLeaks(surfaces, listOf(secretScope1, secretScope2))
    }
}
