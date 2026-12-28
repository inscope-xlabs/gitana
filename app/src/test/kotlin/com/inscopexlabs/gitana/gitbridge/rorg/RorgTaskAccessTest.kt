package com.inscopexlabs.gitana.gitbridge.rorg

import com.inscopexlabs.gitana.bbranch.rorg.BbranchAccessInstructions
import com.inscopexlabs.gitana.bbranch.rorg.BbranchAccessResult
import com.inscopexlabs.gitana.bbranch.rorg.BbranchRorgConfig
import com.inscopexlabs.gitana.bbranch.rorg.RepositoryAccessPort
import com.inscopexlabs.gitana.gitbridge.core.rorg.BridgeRorgReadRequest
import com.inscopexlabs.gitana.gitbridge.core.rorg.BridgeRorgReadResult
import com.inscopexlabs.gitana.gitbridge.core.rorg.RorgReadAccessPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RorgTaskAccessTest {
    private val head = "b".repeat(40)
    private val calls = mutableListOf<String>()
    private var grantedSha = ""

    private val taskPort = object : RepositoryAccessPort {
        override suspend fun authorize(
            taskId: String,
            canonicalRepoId: String,
            baseSha: String,
            ref: String?,
            defaultPaths: List<String>,
            config: BbranchRorgConfig,
        ): BbranchAccessResult {
            grantedSha = baseSha
            return BbranchAccessResult.Authorized(
                BbranchAccessInstructions(
                    grantId = "gr_1",
                    gatewayId = "gw_1",
                    gatewayBaseUrl = "https://rorg.example",
                    canonicalRepoId = canonicalRepoId,
                    repositoryUrl = "https://github.com/o/r",
                    baseSha = baseSha,
                    allowedPaths = defaultPaths,
                    routeMode = config.routeMode,
                    expiresAtIso = "2026-12-28T00:00:00Z",
                    grantToken = "grt_secret",
                    retrievalGuidance = "Read only.",
                    primaryEndpoints = emptyList(),
                ),
            )
        }

        override suspend fun revokeForTask(taskId: String) {
            calls += "revoke:$taskId"
        }
    }

    private val sessionPort = object : RorgReadAccessPort {
        override suspend fun authorizeRead(request: BridgeRorgReadRequest): BridgeRorgReadResult =
            BridgeRorgReadResult.NotAvailable

        override suspend fun revokeTask(taskId: String) {
            calls += "revokeSession:$taskId"
        }
    }

    private fun access(
        grants: List<LiveGrant> = emptyList(),
        state: TaskAccessState = TaskAccessState.ACTIVE,
    ) = RorgTaskAccess(
        taskPort = taskPort,
        sessionPort = sessionPort,
        gateways = { emptyList() },
        credentials = { _, _ -> emptyList() },
        branchHead = { _, _ -> head },
        bbranchTarget = { null },
        liveGrants = { grants },
        bbranchState = { state },
        suspendGrants = { calls += "suspend:$it" },
        resumeGrants = { calls += "resume:$it" },
        retryPending = {},
        pasteBundle = {
            calls += "paste:${it.files.joinToString()}"
            AccessIssue.Issued("files", null)
        },
    )

    private val target = AccessTarget("t1", "o/r", "bbranch/t1", listOf("tasks/t1/"))

    @Test
    fun grantPinsTheBranchHeadAndKeepsTheTokenOutOfTheInstructions() = runTest {
        val issue = access().grant(target, AccessForm("gw_1", "bbranch/t1")) as AccessIssue.Issued
        assertEquals(head, grantedSha)
        assertEquals("grt_secret", issue.token)
        assertFalse(issue.instructions.contains("grt_secret"))
    }

    @Test
    fun endedTaskIsRevokedAndPausedSessionIsSuspended() = runTest {
        access(listOf(LiveGrant("t1", false)), TaskAccessState.ENDED).reconcile { TaskAccessState.UNKNOWN }
        access(listOf(LiveGrant("gb.s1", false))).reconcile { TaskAccessState.PAUSED }
        access(listOf(LiveGrant("gb.s1", true))).reconcile { TaskAccessState.ACTIVE }
        assertEquals(listOf("revoke:t1", "suspend:gb.s1", "resume:gb.s1"), calls)
    }

    @Test
    fun pasteModeFetchesOnlyTheNamedFiles() = runTest {
        val form = AccessForm("gw_1", "bbranch/t1", extraPaths = "README.md", pasteMode = true)
        val issue = access().grant(target, form) as AccessIssue.Issued
        assertEquals(null, issue.token)
        assertEquals(listOf("paste:README.md"), calls)
        assertTrue(access().grant(target, form.copy(extraPaths = "")) is AccessIssue.Refused)
    }

    @Test
    fun sessionWithoutGatewayIsRefused() = runTest {
        val issue = access().grant(target.copy(bridgeSession = true), AccessForm(null, "main"))
        assertTrue(issue is AccessIssue.Refused)
    }
}
