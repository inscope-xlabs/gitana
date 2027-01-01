package com.inscopexlabs.gitana.bbranch.rorg

import com.inscopexlabs.gitana.bbranch.contract.ContractFixtures
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import com.inscopexlabs.gitana.bbranch.provision.TaskFileRenderer
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoffAccessTest {

    private val contract = ContractFixtures.valid()
    private val createdAt = Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()
    private val frozen = """{"contract":{"created_at":"2027-01-01T00:00:00Z"}}"""
    private val preferences = InMemoryAccessPreferenceStore()
    private val port = FakePort()

    private fun provider(elapsedSeconds: Long = 600) = HandoffAccessProvider(
        port = port,
        preferences = preferences,
        branchHead = { _, _ -> "2".repeat(40) },
        isPrivate = { false },
        clock = { createdAt + elapsedSeconds * 1000 },
    )

    private val task = ProvisionedTask(
        taskId = "task-abc123",
        executionId = "exec-def456",
        repository = "acme/widgets",
        branch = "bbranch/task-abc123",
        title = "Add a greeting",
        baseCommitSha = "1".repeat(40),
        templateRevision = "t",
        contractDigest = "d",
        writtenPaths = emptyList(),
        deliverables = emptyList(),
        prompt = "prompt",
        state = ProvisioningState.PROVISIONED,
    )

    @Test
    fun `the link ends with the task and reads the task paths`() = runTest {
        val result = provider().accessFor(task, contract, frozen) as HandoffAccessResult.Attached

        val config = port.configs.single()
        assertEquals("link", config.routeMode)
        assertEquals(contract.execution.maxDurationSeconds - 600, config.ttlSeconds)
        assertTrue(".bbranch/tasks/task-abc123" in port.paths)
        assertTrue("src" in port.paths)
        assertTrue("LINK: https://gate.example/v1/l/secret" in result.block)
        assertFalse(result.toString().contains("secret"))
    }

    @Test
    fun `no grant is made when access is off or the time is over`() = runTest {
        assertEquals(
            HandoffAccessResult.TimeOver,
            provider(elapsedSeconds = 100_000).accessFor(task, contract, frozen),
        )
        preferences.setEnabled(task.taskId, false)
        assertEquals(HandoffAccessResult.Off, provider().accessFor(task, contract, frozen))
        assertTrue(port.configs.isEmpty())
    }

    @Test
    fun `an older gateway gets a fifteen minute link`() = runTest {
        port.limit = 900

        val result = provider().accessFor(task, contract, frozen) as HandoffAccessResult.Attached

        assertTrue(result.shortened)
        assertEquals(900, port.configs.last().ttlSeconds)
    }

    @Test
    fun `the usage pages hold no link`() {
        val pages = TaskFileRenderer.renderAccessPages()

        assertEquals(setOf("rorg/README.md", "rorg/requests.md", "rorg/errors.md"), pages.keys)
        assertFalse(pages.values.any { "https://" in it })
    }

    private class FakePort : RepositoryAccessPort {
        var limit = 86_400
        var paths: List<String> = emptyList()
        val configs = mutableListOf<BbranchRorgConfig>()

        override suspend fun authorize(
            taskId: String,
            canonicalRepoId: String,
            baseSha: String,
            ref: String?,
            defaultPaths: List<String>,
            config: BbranchRorgConfig,
        ): BbranchAccessResult {
            configs += config
            paths = defaultPaths
            if ((config.ttlSeconds ?: 0) > limit) {
                return BbranchAccessResult.Unavailable("ttlSeconds must be between 1 and $limit.")
            }
            return BbranchAccessResult.Authorized(
                BbranchAccessInstructions(
                    grantId = "g",
                    gatewayId = "gw",
                    gatewayBaseUrl = "https://gate.example",
                    canonicalRepoId = canonicalRepoId,
                    repositoryUrl = "https://github.com/acme/widgets",
                    baseSha = baseSha,
                    allowedPaths = defaultPaths,
                    routeMode = config.routeMode,
                    expiresAtIso = "2027-01-01T02:00:00Z",
                    linkBaseUrl = "https://gate.example/v1/l/secret",
                    retrievalGuidance = "",
                    primaryEndpoints = emptyList(),
                ),
            )
        }
    }
}
