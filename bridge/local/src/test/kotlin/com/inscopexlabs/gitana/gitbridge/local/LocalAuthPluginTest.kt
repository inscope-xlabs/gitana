package com.inscopexlabs.gitana.gitbridge.local

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalAuthPluginTest {
    private val validToken = "A".repeat(43) // 43 chars of [A-Za-z0-9_-]
    private val agents = FakeAgentAuthenticator(validToken)
    private val auth = LocalAuthPlugin(agents)

    @Test
    fun percentEncodedTokenParameterNameIsStillRefused() {
        listOf("%74oken=x", "a=1&access%5Ftoken=x", "%zz=1&token=x").forEach { query ->
            assertEquals(
                query,
                AuthDecision.TokenInQuery,
                auth.authenticate("/api/v1/capabilities", listOf("Bearer $validToken"), query),
            )
        }
        assertEquals(
            AuthDecision.Ok(agents.guard),
            auth.authenticate("/api/v1/capabilities", listOf("Bearer $validToken"), "page=%zz"),
        )
    }

    @Test
    fun happyPathAcceptsValidBearer() {
        assertEquals(
            AuthDecision.Ok(agents.guard),
            auth.authenticate("/api/v1/tools/read_file", listOf("Bearer $validToken"), null),
        )
    }

    @Test
    fun healthPathIsExemptWithoutHeader() {
        assertEquals(
            AuthDecision.Exempt,
            auth.authenticate("/api/v1/health", emptyList(), null),
        )
        assertEquals(
            AuthDecision.Exempt,
            auth.authenticate("/api/v1/health/", emptyList(), null),
        )
    }

    @Test
    fun missingAuthorizationIsUnauthorized() {
        assertEquals(
            AuthDecision.Unauthorized,
            auth.authenticate("/api/v1/capabilities", emptyList(), null),
        )
    }

    @Test
    fun multipleAuthorizationHeadersAreUnauthorized() {
        assertEquals(
            AuthDecision.Unauthorized,
            auth.authenticate(
                "/api/v1/capabilities",
                listOf("Bearer $validToken", "Bearer $validToken"),
                null,
            ),
        )
    }

    @Test
    fun wrongSchemeIsUnauthorized() {
        assertEquals(
            AuthDecision.Unauthorized,
            auth.authenticate("/api/v1/capabilities", listOf("Basic $validToken"), null),
        )
    }

    @Test
    fun wrongLengthIsUnauthorized() {
        assertEquals(
            AuthDecision.Unauthorized,
            auth.authenticate("/api/v1/capabilities", listOf("Bearer ${"A".repeat(42)}"), null),
        )
        assertEquals(
            AuthDecision.Unauthorized,
            auth.authenticate("/api/v1/capabilities", listOf("Bearer ${"A".repeat(44)}"), null),
        )
    }

    @Test
    fun nonMatchingTokenIsUnauthorized() {
        assertEquals(
            AuthDecision.Unauthorized,
            auth.authenticate("/api/v1/capabilities", listOf("Bearer ${"B".repeat(43)}"), null),
        )
    }

    @Test
    fun tokenInQueryIsRejectedEvenWithValidHeader() {
        assertEquals(
            AuthDecision.TokenInQuery,
            auth.authenticate(
                "/api/v1/capabilities",
                listOf("Bearer $validToken"),
                "token=$validToken",
            ),
        )
        assertEquals(
            AuthDecision.TokenInQuery,
            auth.authenticate(
                "/api/v1/capabilities",
                emptyList(),
                "access_token=secret",
            ),
        )
    }

    @Test
    fun invalidCharactersInTokenAreUnauthorized() {
        // '+' and '/' are standard base64, not base64url
        val bad = "A".repeat(42) + "+"
        assertEquals(
            AuthDecision.Unauthorized,
            auth.authenticate("/api/v1/capabilities", listOf("Bearer $bad"), null),
        )
    }
}
