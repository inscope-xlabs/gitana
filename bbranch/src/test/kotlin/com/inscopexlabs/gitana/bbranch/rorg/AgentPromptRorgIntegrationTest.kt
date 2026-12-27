package com.inscopexlabs.gitana.bbranch.rorg

import com.inscopexlabs.gitana.bbranch.model.BuildBranchLifecycle
import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.model.DeliveryState
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.model.RepositoryState
import com.inscopexlabs.gitana.bbranch.task.AgentPromptBuilder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 7: Agent handoff includes RORG access instructions when supplied. */
class AgentPromptRorgIntegrationTest {

    private val builder = AgentPromptBuilder()

    private fun sampleTask() = BuildBranchTask(
        taskId = "t1",
        executionId = "e1",
        repository = RepositoryRef("owner", "repo"),
        branch = "bbranch/t1",
        title = "Demo",
        objective = "Produce the deliverable.",
        outputFileName = "result.md",
        baseCommitSha = "a".repeat(40),
        lifecycle = BuildBranchLifecycle.READY_FOR_AGENT,
        repositoryState = RepositoryState.BRANCH_CREATED,
        deliveryState = DeliveryState.PENDING,
        contractDigest = "deadbeef",
        createdAtMillis = 0L,
    )

    @Test
    fun build_withoutRorg_matchesLegacyBehaviour() {
        val prompt = builder.build(sampleTask())
        assertFalse(prompt.contains("Repository read access (RORG)"))
        assertTrue(prompt.contains("Use your own GitHub credentials"))
        assertTrue(prompt.contains("Base commit SHA:"))
    }

    @Test
    fun build_withRorg_includesAccessSection() {
        val access = BbranchAccessInstructions(
            grantId = "gr_1",
            gatewayId = "gw_1",
            gatewayBaseUrl = "https://rorg.example.workers.dev",
            canonicalRepoId = "github:owner/repo",
            repositoryUrl = "https://github.com/owner/repo",
            baseSha = "a".repeat(40),
            allowedPaths = listOf(".bbranch/tasks/t1/"),
            routeMode = "direct",
            expiresAtIso = "2026-12-26T12:00:00Z",
            grantToken = "grt_secret_value",
            retrievalGuidance = "Use RORG for reads.\nDo not request a PAT.",
            primaryEndpoints = listOf("GET https://rorg.example.workers.dev/v1/repo/file?path={path}"),
        )
        val prompt = builder.build(sampleTask(), access)
        assertTrue(prompt.contains("Repository read access (RORG)"))
        assertFalse("A bearer token must never be in handoff text", prompt.contains("grt_secret_value"))
        assertTrue(prompt.contains("Use RORG for repository **reads**"))
        assertFalse(prompt.contains("Use your own GitHub credentials. Never ask for the credentials of the app."))
        assertTrue(prompt.contains("https://rorg.example.workers.dev"))
    }

    @Test
    fun noOpPort_returnsNotConfigured() = kotlinx.coroutines.runBlocking {
        val result = NoOpRepositoryAccessPort.authorize(
            taskId = "t1",
            canonicalRepoId = "github:owner/repo",
            baseSha = "a".repeat(40),
            ref = "main",
            defaultPaths = listOf(".bbranch/tasks/t1/"),
            config = BbranchRorgConfig(enabled = true),
        )
        assertTrue(result is BbranchAccessResult.NotConfigured)
    }
}
