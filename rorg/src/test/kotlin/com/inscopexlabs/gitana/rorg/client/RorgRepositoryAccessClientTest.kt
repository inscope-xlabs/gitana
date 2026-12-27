package com.inscopexlabs.gitana.rorg.client

import com.inscopexlabs.gitana.rorg.auth.TaskAuthorizationService
import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import com.inscopexlabs.gitana.rorg.auth.model.GrantStatus
import com.inscopexlabs.gitana.rorg.auth.model.GrantVisibility
import com.inscopexlabs.gitana.rorg.auth.model.IssuedGrantSecret
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthError
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthErrorKind
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthOutcome
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantBatchResult
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRequest
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 7 unit tests for the shared repository-access client (`P7.5`). */
class RorgRepositoryAccessClientTest {

    private val baseSha = "a".repeat(40)

    @Test
    fun authorize_rejectsInvalidVisibility() = runBlocking {
        val client = RorgRepositoryAccessClient(FakeStore(), FakeAuth())
        val result = client.authorize(
            RepositoryAccessRequest(
                taskId = "task-1",
                canonicalRepoId = "github:owner/repo",
                visibility = "secret",
                baseSha = baseSha,
                allowedPaths = listOf("src/"),
            ),
        )
        assertTrue(result is RepositoryAccessOutcome.Unavailable)
        assertEquals(AccessFailureReason.INVALID_REQUEST, (result as RepositoryAccessOutcome.Unavailable).reason)
    }

    @Test
    fun authorize_rejectsEmptyPaths() = runBlocking {
        val client = RorgRepositoryAccessClient(FakeStore(), FakeAuth())
        val result = client.authorize(
            RepositoryAccessRequest(
                taskId = "task-1",
                canonicalRepoId = "github:owner/repo",
                visibility = "public",
                baseSha = baseSha,
                allowedPaths = emptyList(),
            ),
        )
        assertTrue(result is RepositoryAccessOutcome.Unavailable)
    }

    @Test
    fun authorize_rejectsBadSha() = runBlocking {
        val client = RorgRepositoryAccessClient(FakeStore(), FakeAuth())
        val result = client.authorize(
            RepositoryAccessRequest(
                taskId = "task-1",
                canonicalRepoId = "github:owner/repo",
                visibility = "public",
                baseSha = "not-a-sha",
                allowedPaths = listOf("src/"),
            ),
        )
        assertTrue(result is RepositoryAccessOutcome.Unavailable)
    }

    @Test
    fun authorize_successBuildsInstructionsWithoutLeakingInToString() = runBlocking {
        val secret = IssuedGrantSecret(
            record = sampleRecord(),
            grantToken = "grt_super_secret_token",
            linkBaseUrl = null,
        )
        val store = FakeStore(registration = sampleGateway())
        val auth = FakeAuth(authorizeResult = TaskAuthOutcome.Succeeded(secret))
        val client = RorgRepositoryAccessClient(store, auth)
        val result = client.authorize(
            RepositoryAccessRequest(
                taskId = "task-1",
                canonicalRepoId = "github:owner/repo",
                visibility = "public",
                baseSha = baseSha,
                allowedPaths = listOf(".bbranch/tasks/task-1/"),
                routeMode = "direct",
            ),
        )
        assertTrue(result is RepositoryAccessOutcome.Authorized)
        val instructions = (result as RepositoryAccessOutcome.Authorized).instructions
        assertEquals("grt_super_secret_token", instructions.grantToken)
        assertEquals("gw_test", instructions.gatewayId)
        assertTrue(instructions.primaryEndpoints.isNotEmpty())
        assertFalse(instructions.toString().contains("grt_super_secret_token"))
        assertTrue(instructions.retrievalGuidance.contains("Do not request or use any GitHub Personal Access Token"))
    }

    @Test
    fun authorize_mapsGatewayNotFound() = runBlocking {
        val auth = FakeAuth(
            authorizeResult = TaskAuthOutcome.Failed(
                TaskAuthError(TaskAuthErrorKind.GATEWAY_NOT_FOUND, "No gateway"),
            ),
        )
        val client = RorgRepositoryAccessClient(FakeStore(), auth)
        val result = client.authorize(
            RepositoryAccessRequest(
                taskId = "task-1",
                canonicalRepoId = "github:owner/repo",
                visibility = "public",
                baseSha = baseSha,
                allowedPaths = listOf("src/"),
            ),
        )
        assertTrue(result is RepositoryAccessOutcome.Unavailable)
        assertEquals(AccessFailureReason.NO_GATEWAY, (result as RepositoryAccessOutcome.Unavailable).reason)
    }

    @Test
    fun listGateways_filtersToRegistered() = runBlocking {
        val store = FakeStore(
            registrations = listOf(
                sampleGateway(id = "gw_ok", status = GatewayStatus.REGISTERED, verified = true),
                sampleGateway(id = "gw_pending", status = GatewayStatus.UNREACHABLE, verified = false),
            ),
        )
        val client = RorgRepositoryAccessClient(store, FakeAuth())
        val list = client.listGateways()
        assertEquals(1, list.size)
        assertEquals("gw_ok", list[0].gatewayId)
        assertTrue(list[0].ownershipVerified)
    }

    @Test
    fun revokeTaskGrants_delegates() = runBlocking {
        val auth = FakeAuth(
            revokeBatch = TaskGrantBatchResult(
                updated = listOf(sampleRecord()),
                pendingSync = emptyList(),
                errors = emptyList(),
            ),
        )
        val client = RorgRepositoryAccessClient(FakeStore(), auth)
        assertEquals(1, client.revokeTaskGrants("task-1"))
    }

    private fun sampleRecord() = TaskGrantRecord(
        grantId = "gr_1",
        gatewayId = "gw_test",
        taskId = "task-1",
        canonicalRepoId = "github:owner/repo",
        visibility = GrantVisibility.PUBLIC,
        baseSha = baseSha,
        allowedPaths = listOf(".bbranch/tasks/task-1/"),
        routeMode = GrantRouteMode.DIRECT,
        status = GrantStatus.ACTIVE,
        createdAtIso = "2026-12-26T00:00:00Z",
        expiresAtIso = "2026-12-26T01:00:00Z",
    )

    private fun sampleGateway(
        id: String = "gw_test",
        status: GatewayStatus = GatewayStatus.REGISTERED,
        verified: Boolean = true,
    ) = GatewayRegistration(
        gatewayId = id,
        displayName = "Test Gateway",
        baseUrl = "https://rorg.example.workers.dev",
        cloudflareAccountId = "acct",
        cloudflareAccountHash = "hash",
        cloudflareCredentialId = null,
        workerName = "rorg-gateway",
        d1DatabaseId = "d1",
        d1DatabaseName = "rorg-state",
        controlKeyId = "ck_1",
        gatewayVersion = "1.0.0",
        status = status,
        ownershipVerified = verified,
        snapshotsSupported = false,
        registeredAtEpochMs = 0L,
        lastVerifiedAtEpochMs = 0L,
    )

    private class FakeStore(
        private val registration: GatewayRegistration? = null,
        private val registrations: List<GatewayRegistration> = registration?.let { listOf(it) } ?: emptyList(),
    ) : GatewayRegistrationStore() {
        override suspend fun listRegistrations() = registrations
        override suspend fun getRegistration(gatewayId: String) =
            registrations.firstOrNull { it.gatewayId == gatewayId }
    }

    private class FakeAuth(
        private val authorizeResult: TaskAuthOutcome<IssuedGrantSecret> =
            TaskAuthOutcome.Failed(TaskAuthError(TaskAuthErrorKind.UNEXPECTED, "not configured")),
        private val revokeBatch: TaskGrantBatchResult =
            TaskGrantBatchResult(emptyList(), emptyList(), emptyList()),
    ) : TaskAuthorizationService(gatewayStore = object : GatewayRegistrationStore() {}) {
        override suspend fun authorizeTask(request: TaskGrantRequest): TaskAuthOutcome<IssuedGrantSecret> =
            authorizeResult
        override suspend fun revokeTaskGrants(taskId: String): TaskGrantBatchResult = revokeBatch
        override suspend fun suspendTaskGrants(taskId: String): TaskGrantBatchResult = revokeBatch
        override suspend fun resumeTaskGrants(taskId: String): TaskGrantBatchResult = revokeBatch
    }
}
