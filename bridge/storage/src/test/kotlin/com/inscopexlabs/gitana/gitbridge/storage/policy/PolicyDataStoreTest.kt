package com.inscopexlabs.gitana.gitbridge.storage.policy

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.policy.AllowListDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchProtectionLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRule
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRules
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPathRule
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPaths
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectionDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectionMode
import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class PolicyDataStoreTest {

    @Test
    fun `uninitialized store loads safe fail-closed default PolicyConfig`() = runTest(UnconfinedTestDispatcher()) {
        val store = PolicyDataStore()
        val loaded = store.load()
        assertTrue(loaded is PolicyConfigLoadResult.Ok)
        val config = (loaded as PolicyConfigLoadResult.Ok).config
        assertEquals(0L, config.version)
        assertTrue(config.repositoryAllowList.isEmpty())
        assertTrue(config.repositoryAllowList.evaluate("Example-Org/Sandbox") is AllowListDecision.Denied)
    }

    @Test
    fun `saved PolicyConfig survives store recreation with canonical allow list and rules intact`() = runTest(UnconfinedTestDispatcher()) {
        val backing = InMemoryPolicySnapshotStore()
        val writer = PolicyDataStore(backing)
        val initial = (writer.load() as PolicyConfigLoadResult.Ok).config
        val updated = initial.withChanges(
            repositoryAllowList = RepositoryAllowList(
                listOf(RepositoryAllowListEntry("Example-Org/Sandbox", note = "Primary sandbox")),
            ),
            protectedPaths = ProtectedPaths(
                rules = ProtectedPaths.DEFAULT_RULES + ProtectedPathRule("infra/**", "Infra lock", ProtectionMode.BLOCKED),
            ),
            branchRules = BranchRules(
                rules = BranchRules.DEFAULT_RULES + BranchRule("prod/*", BranchProtectionLevel.BLOCKED, "Prod frozen"),
            ),
            now = Instant.ofEpochMilli(1_700_000_000_000L),
        )

        val saveResult = writer.save(updated)
        assertTrue(saveResult is PolicyConfigLoadResult.Ok)

        // Recreate PolicyDataStore over the same backing store to verify round-trip decode.
        val reader = PolicyDataStore(backing)
        val reloadedResult = reader.load()
        assertTrue(reloadedResult is PolicyConfigLoadResult.Ok)
        val reloaded = (reloadedResult as PolicyConfigLoadResult.Ok).config

        assertEquals(1L, reloaded.version)
        assertEquals(Instant.ofEpochMilli(1_700_000_000_000L), reloaded.updatedAt)
        assertEquals(setOf("example-org/sandbox"), reloaded.repositoryAllowList.canonicalRepositories)
        assertEquals(AllowListDecision.Allowed, reloaded.repositoryAllowList.evaluate("Example-Org/Sandbox"))
        assertEquals(
            ProtectionMode.BLOCKED,
            (reloaded.protectedPaths.evaluate("infra/main.tf") as ProtectionDecision.Protected).rule.mode,
        )
        assertEquals(
            BranchProtectionLevel.BLOCKED,
            reloaded.branchRules.evaluate("prod/release").level,
        )
        assertEquals(initial.resourceLimits, reloaded.resourceLimits)
        assertEquals(2_097_152L, reloaded.resourceLimits.maxRequestBytes)
        assertEquals(4_194_304L, reloaded.resourceLimits.maxResponseBytes)
        assertEquals(1_048_576, reloaded.resourceLimits.maxFrameBytes)
        assertEquals(2, reloaded.resourceLimits.maxInFlightOperations)
        assertEquals(420_000L, reloaded.resourceLimits.relayEndToEndDeadlineMillis)
        assertEquals(720_000L, reloaded.resourceLimits.localEndToEndDeadlineMillis)
    }

    @Test
    fun `invalid config and version conflicts are rejected without mutating stored state`() = runTest(UnconfinedTestDispatcher()) {
        val store = PolicyDataStore()
        val v0 = (store.load() as PolicyConfigLoadResult.Ok).config

        val invalid = v0.withChanges(
            protectedPaths = ProtectedPaths(
                rules = listOf(ProtectedPathRule("/abs/secret", "Invalid leading slash", ProtectionMode.BLOCKED)),
            ),
        )
        val invalidSave = store.save(invalid)
        assertTrue(invalidSave is PolicyConfigLoadResult.Failed)
        assertEquals(ErrorCode.VALIDATION_FAILED, (invalidSave as PolicyConfigLoadResult.Failed).errorCode)

        val v1 = v0.withChanges(
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("Example-Org/Sandbox"))),
        )
        assertTrue(store.save(v1) is PolicyConfigLoadResult.Ok)

        val stale = v0.withChanges(
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("Other/Repo"))),
        )
        val conflict = store.save(stale)
        assertTrue(conflict is PolicyConfigLoadResult.Failed)
        assertEquals(ErrorCode.POLICY_DENIED, (conflict as PolicyConfigLoadResult.Failed).errorCode)

        val current = (store.load() as PolicyConfigLoadResult.Ok).config
        assertEquals(1L, current.version)
        assertEquals(AllowListDecision.Allowed, current.repositoryAllowList.evaluate("example-org/sandbox"))
    }

    @Test
    fun `corrupt persisted payload fails closed instead of silently falling back`() = runTest(UnconfinedTestDispatcher()) {
        val corruptBacking = InMemoryPolicySnapshotStore("schema=99\nversion=broken\n")
        val store = PolicyDataStore(corruptBacking)

        val loaded = store.load()
        assertTrue(loaded is PolicyConfigLoadResult.Failed)
        assertEquals(ErrorCode.VALIDATION_FAILED, (loaded as PolicyConfigLoadResult.Failed).errorCode)

        val corruptLimitsBacking = InMemoryPolicySnapshotStore("schema=2\nversion=1\nlimit.maxRequestBytes=0\n")
        val corruptLimitsLoaded = PolicyDataStore(corruptLimitsBacking).load()
        assertTrue(corruptLimitsLoaded is PolicyConfigLoadResult.Failed)
    }

    @Test
    fun `custom ResourceLimits across all 18 fields survive encode and decode round-trip`() = runTest(UnconfinedTestDispatcher()) {
        val backing = InMemoryPolicySnapshotStore()
        val writer = PolicyDataStore(backing)
        val initial = (writer.load() as PolicyConfigLoadResult.Ok).config
        val customLimits = DefaultResourceLimits(
            maxRequestBytes = 512_000L,
            maxResponseBytes = 1_024_000L,
            maxFrameBytes = 262_144,
            maxInFlightOperations = 4,
            maxLocalHttpConcurrency = 12,
            localRateLimitPerMinute = 45,
            connectTimeoutMillis = 10_000L,
            githubRequestTimeoutMillis = 30_000L,
            localRequestTimeoutMillis = 25_000L,
            relayApprovalWindowMillis = 180_000L,
            localApprovalWindowMillis = 480_000L,
            executionTimeoutMillis = 90_000L,
            relayEndToEndDeadlineMillis = 300_000L,
            localEndToEndDeadlineMillis = 600_000L,
            backoffInitialMillis = 500L,
            backoffMaxMillis = 20_000L,
            backoffMultiplier = 1.5,
            backoffMaxAttempts = 4,
        )
        val updated = initial.withChanges(resourceLimits = customLimits)
        assertTrue(writer.save(updated) is PolicyConfigLoadResult.Ok)

        val reloaded = (PolicyDataStore(backing).load() as PolicyConfigLoadResult.Ok).config
        assertEquals(customLimits, reloaded.resourceLimits)
    }
}

private val com.inscopexlabs.gitana.gitbridge.core.policy.BranchDecision.level: BranchProtectionLevel
    get() = when (this) {
        is com.inscopexlabs.gitana.gitbridge.core.policy.BranchDecision.Matched -> level
        is com.inscopexlabs.gitana.gitbridge.core.policy.BranchDecision.Default -> level
    }
