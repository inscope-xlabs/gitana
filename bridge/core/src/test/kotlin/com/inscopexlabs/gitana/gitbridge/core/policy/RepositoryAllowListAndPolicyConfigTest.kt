package com.inscopexlabs.gitana.gitbridge.core.policy

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RepositoryAllowListAndPolicyConfigTest {

    @Test
    fun `case equivalent repository identifiers behave consistently`() {
        val canonical = RepositoryAllowList.canonicalize("Example-Org/Sandbox")
        assertTrue(canonical is RepoCanonicalizationResult.Canonical)
        assertEquals("example-org/sandbox", (canonical as RepoCanonicalizationResult.Canonical).canonicalName)
        assertEquals("example-org", canonical.owner)
        assertEquals("sandbox", canonical.name)

        val allowUpper = RepositoryAllowList(listOf(RepositoryAllowListEntry("Example-Org/Sandbox")))
        assertEquals(AllowListDecision.Allowed, allowUpper.evaluate("example-org/sandbox"))
        assertEquals(AllowListDecision.Allowed, allowUpper.evaluate("Example-Org/Sandbox"))
        assertEquals(AllowListDecision.Allowed, allowUpper.evaluate("EXAMPLE-ORG/SANDBOX"))

        val allowLower = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox")))
        assertEquals(AllowListDecision.Allowed, allowLower.evaluate("Example-Org/Sandbox"))

        val deduplicated = RepositoryAllowList(
            listOf(
                RepositoryAllowListEntry("Example-Org/Sandbox"),
                RepositoryAllowListEntry("example-org/sandbox"),
            ),
        )
        assertEquals(1, deduplicated.entries.size)
        assertEquals(setOf("example-org/sandbox"), deduplicated.canonicalRepositories)
    }

    @Test
    fun `wildcard and non canonical allow list entries are rejected at construction`() {
        val invalidPatterns = listOf(
            "*",
            "owner/*",
            "*/repo",
            "*/*",
            "-bad/repo",
            ".bad/repo",
            "_bad/repo",
            "owner/.",
            "owner/..",
            "owner/repo.git",
            "owner/repo?x=1",
            "owner/repo#frag",
            "owner/repo\\evil",
            "https://github.com/owner/repo",
            "owner/repo/extra",
            "owner only",
            "exаmple/repo", // Cyrillic 'а' homoglyph
            "a".repeat(40) + "/repo",
            "owner/" + "b".repeat(101),
        )
        for (pattern in invalidPatterns) {
            try {
                RepositoryAllowListEntry(pattern)
                fail("Expected IllegalArgumentException for invalid allow-list entry '$pattern'")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun `malformed or ambiguous repository identifiers fail closed with VALIDATION_FAILED`() {
        val allowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("Example-Org/Sandbox")))
        val malformedInputs = listOf(
            null,
            "",
            "   ",
            "Example-Org",
            "Example-Org/",
            "/Sandbox",
            "Example-Org/Sandbox/extra",
            "Example-Org /Sandbox",
            "Example-Org/Sandbox\n",
            "-Example-Org/Sandbox",
            ".Example-Org/Sandbox",
            "Example-Org/.",
            "Example-Org/..",
            "Example-Org/Sandbox.git",
            "Example-Org/Sandbox?branch=main",
            "Example-Org/Sandbox#frag",
            "Example-Org/Sandbox\\evil",
            "Example-Org/Sandbox%2Fsub",
            "https://github.com/Example-Org/Sandbox",
            "exаmple-org/sandbox", // Cyrillic homoglyph
            "a".repeat(40) + "/sandbox",
            "example-org/" + "b".repeat(101),
        )

        for (input in malformedInputs) {
            val decision = allowList.evaluate(input)
            assertTrue("Expected Denied for '$input'", decision is AllowListDecision.Denied)
            assertEquals(
                "Expected VALIDATION_FAILED for malformed repo '$input'",
                ErrorCode.VALIDATION_FAILED,
                (decision as AllowListDecision.Denied).errorCode,
            )
        }
    }

    @Test
    fun `empty allow list fails closed and unknown valid repo is denied with POLICY_DENIED`() {
        val emptyDecision = RepositoryAllowList.EMPTY.evaluate("Example-Org/Sandbox")
        assertTrue(emptyDecision is AllowListDecision.Denied)
        assertEquals(ErrorCode.POLICY_DENIED, (emptyDecision as AllowListDecision.Denied).errorCode)

        val configured = RepositoryAllowList(listOf(RepositoryAllowListEntry("Example-Org/Sandbox")))
        val unknownDecision = configured.evaluate("Other-Org/Other-Repo")
        assertTrue(unknownDecision is AllowListDecision.Denied)
        assertEquals(ErrorCode.POLICY_DENIED, (unknownDecision as AllowListDecision.Denied).errorCode)
    }

    @Test
    fun `default PolicyConfig is fail closed and protects RTB-D15 branches and paths`() {
        val defaultConfig = PolicyConfig.default()
        assertEquals(0L, defaultConfig.version)
        assertTrue(defaultConfig.validate() is PolicyConfigValidationResult.Valid)
        assertTrue(defaultConfig.repositoryAllowList.isEmpty())
        assertTrue(defaultConfig.repositoryAllowList.evaluate("example-org/sandbox") is AllowListDecision.Denied)
        assertFalse(defaultConfig.protectedPaths.evaluate(".github/workflows/ci.yml") is ProtectionDecision.NotProtected)
        assertEquals(
            BranchProtectionLevel.REQUIRES_APPROVAL,
            (defaultConfig.branchRules.evaluate("main") as BranchDecision.Matched).level,
        )
    }

    @Test
    fun `PolicyConfig validation rejects invalid rules and CAS rejects version conflicts`() = runTest(UnconfinedTestDispatcher()) {
        val source = InMemoryPolicyConfigSource()
        val loadedV0 = (source.load() as PolicyConfigLoadResult.Ok).config
        assertEquals(0L, loadedV0.version)

        // Cannot save unbumped version 0
        val unbumpedSave = source.save(loadedV0)
        assertTrue(unbumpedSave is PolicyConfigLoadResult.Failed)
        assertEquals(ErrorCode.VALIDATION_FAILED, (unbumpedSave as PolicyConfigLoadResult.Failed).errorCode)

        // Invalid protected path pattern cannot be validated or saved
        val invalidConfig = loadedV0.withChanges(
            protectedPaths = ProtectedPaths(
                rules = listOf(ProtectedPathRule("/etc/passwd", "Absolute invalid", ProtectionMode.BLOCKED)),
            ),
        )
        assertTrue(invalidConfig.validate() is PolicyConfigValidationResult.Invalid)
        val invalidSave = source.save(invalidConfig)
        assertTrue(invalidSave is PolicyConfigLoadResult.Failed)
        assertEquals(ErrorCode.VALIDATION_FAILED, (invalidSave as PolicyConfigLoadResult.Failed).errorCode)

        // Valid v1 update succeeds
        val v1 = loadedV0.withChanges(
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("Example-Org/Sandbox"))),
        )
        assertEquals(1L, v1.version)
        assertTrue(source.save(v1) is PolicyConfigLoadResult.Ok)

        // Concurrent stale v1 update from v0 fails with version conflict
        val staleV1 = loadedV0.withChanges(
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("Other-Org/Other"))),
        )
        val conflict = source.save(staleV1)
        assertTrue(conflict is PolicyConfigLoadResult.Failed)
        assertEquals(ErrorCode.POLICY_DENIED, (conflict as PolicyConfigLoadResult.Failed).errorCode)
        assertTrue(conflict.reason.contains("Version conflict", ignoreCase = true))

        // Stored config remains v1
        val current = (source.load() as PolicyConfigLoadResult.Ok).config
        assertEquals(1L, current.version)
        assertEquals(AllowListDecision.Allowed, current.repositoryAllowList.evaluate("example-org/sandbox"))
        assertTrue(current.repositoryAllowList.evaluate("other-org/other") is AllowListDecision.Denied)
    }
}
