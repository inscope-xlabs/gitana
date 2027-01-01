package com.inscopexlabs.gitana.rorg.auth

import com.inscopexlabs.gitana.rorg.auth.client.GatewayGrantClient
import com.inscopexlabs.gitana.rorg.auth.client.GrantClientResult
import com.inscopexlabs.gitana.rorg.auth.client.GrantValidationResult
import com.inscopexlabs.gitana.rorg.auth.model.CredentialResolutionResult
import com.inscopexlabs.gitana.rorg.auth.model.CredentialSelection
import com.inscopexlabs.gitana.rorg.auth.model.GatewaySelectionResult
import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import com.inscopexlabs.gitana.rorg.auth.model.GrantStatus
import com.inscopexlabs.gitana.rorg.auth.model.GrantVisibility
import com.inscopexlabs.gitana.rorg.auth.model.IssuedGrantSecret
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthError
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthErrorKind
import com.inscopexlabs.gitana.rorg.auth.model.TaskAuthOutcome
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRequest
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialAssociation
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Comprehensive Phase 6 authorization tests (`P6.5`): gateway selection, credential
 * selection/inheritance & ambiguity, input/path/SHA/TTL/permission guards, grant
 * lifecycle, task-end bulk revoke, offline `revocationPendingSync` + retry, and
 * control-key zeroing.
 */
class TaskAuthorizationServiceTest {

    private val nowMs = 1_766_700_000_000L
    private val baseSha = "b".repeat(40)

    private suspend fun issue(service: TaskAuthorizationService, taskId: String): String =
        (
            service.authorizeTask(
                TaskGrantRequest(
                    taskId = taskId,
                    canonicalRepoId = "github:inscopexlabs/gitana",
                    visibility = GrantVisibility.PUBLIC,
                    baseSha = "a".repeat(40),
                    allowedPaths = listOf("README.md"),
                    routeMode = GrantRouteMode.DIRECT,
                ),
            ) as TaskAuthOutcome.Succeeded
            ).value.record.grantId

    @Test
    fun `queued revocation blocks suspend and resume`() = runTest {
        val store = FakeRegStore()
        seedGateway(store)
        val client = FakeGrantClient()
        val service = TaskAuthorizationService(store, client, clockEpochMs = { nowMs })
        val id = issue(service, "task-q")
        service.suspendGrant(id)
        client.failNetwork = true
        service.revokeGrant(id)
        client.failNetwork = false

        assertTrue(service.resumeGrant(id) is TaskAuthOutcome.Failed)
        assertTrue(store.grants[id]!!.revocationPendingSync)
        assertEquals(GrantStatus.REVOKED, store.grants[id]!!.status)
    }

    @Test
    fun `offline pause is queued and delivered by the retry`() = runTest {
        val store = FakeRegStore()
        seedGateway(store)
        val client = FakeGrantClient()
        val service = TaskAuthorizationService(store, client, clockEpochMs = { nowMs })
        val id = issue(service, "task-p")
        client.failNetwork = true
        assertTrue(service.suspendGrant(id) is TaskAuthOutcome.PendingOfflineSync)
        assertTrue(store.grants[id]!!.suspensionPendingSync)

        client.failNetwork = false
        service.retryPendingGrantRevocations()
        assertEquals(GrantStatus.SUSPENDED, client.remote[id]!!.status)
        assertEquals(false, store.grants[id]!!.suspensionPendingSync)
    }

    @Test
    fun `gateway grants that cannot be revoked are reported`() = runTest {
        val store = FakeRegStore()
        seedGateway(store)
        val client = FakeGrantClient()
        val service = TaskAuthorizationService(store, client, clockEpochMs = { nowMs })
        issue(service, "task-d")
        client.failNetwork = true
        assertEquals(1, service.revokeGatewayGrants("gw_1"))
        client.failNetwork = false
        assertEquals(0, service.revokeGatewayGrants("gw_1"))
    }

    private class FakeRegStore : GatewayRegistrationStore() {
        val regs = linkedMapOf<String, GatewayRegistration>()
        val keys = linkedMapOf<String, ByteArray>()
        val assocs = linkedMapOf<String, GatewayCredentialAssociation>()
        val grants = linkedMapOf<String, TaskGrantRecord>()
        var lastReadKeyCopy: ByteArray? = null

        override suspend fun listRegistrations() = regs.values.toList()
        override suspend fun getRegistration(gatewayId: String) = regs[gatewayId]
        override suspend fun readControlKey(gatewayId: String, controlKeyId: String): ByteArray? {
            val copy = keys["$gatewayId|$controlKeyId"]?.copyOf()
            lastReadKeyCopy = copy
            return copy
        }
        override suspend fun listAssociations(gatewayId: String?) =
            assocs.values.filter { gatewayId == null || it.gatewayId == gatewayId }
        override suspend fun listGrants(taskId: String?, gatewayId: String?) =
            grants.values.filter {
                (taskId == null || it.taskId == taskId) && (gatewayId == null || it.gatewayId == gatewayId)
            }
        override suspend fun getGrant(grantId: String) = grants[grantId]
        override suspend fun saveGrant(grant: TaskGrantRecord): TaskGrantRecord {
            grants[grant.grantId] = grant
            return grant
        }
        override suspend fun deleteGrant(grantId: String) = grants.remove(grantId) != null
        override suspend fun deleteGrantsForGateway(gatewayId: String): Int {
            val before = grants.size
            grants.entries.removeAll { it.value.gatewayId == gatewayId }
            return before - grants.size
        }
        override suspend fun revokeLocalGrantsForCredential(
            gatewayId: String,
            credentialId: String,
            onlyBelowVersion: Int?,
        ): Int {
            var count = 0
            for ((k, g) in grants) {
                val verMatch = onlyBelowVersion == null || (g.credentialVersion ?: 0) < onlyBelowVersion
                if (g.gatewayId == gatewayId && g.credentialId == credentialId && verMatch &&
                    (g.status == GrantStatus.ACTIVE || g.status == GrantStatus.SUSPENDED)
                ) {
                    grants[k] = g.copy(status = GrantStatus.REVOKED, revocationPendingSync = false)
                    count++
                }
            }
            return count
        }
    }

    private class FakeGrantClient : GatewayGrantClient() {
        var nextId = 1
        var createCalls = 0
        var lastCreateRequest: TaskGrantRequest? = null
        var failNetwork = false
        val remote = linkedMapOf<String, TaskGrantRecord>()

        override suspend fun createGrant(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            request: TaskGrantRequest,
        ): GrantClientResult<IssuedGrantSecret> {
            createCalls++
            lastCreateRequest = request
            if (failNetwork) {
                return GrantClientResult.Failure(
                    TaskAuthError(TaskAuthErrorKind.NETWORK_ERROR, "Offline", retryable = true),
                )
            }
            val id = "gr_${nextId++}"
            val credId = (request.credentialSelection as? CredentialSelection.Explicit)?.credentialId
            val record = TaskGrantRecord(
                grantId = id,
                gatewayId = request.gatewayId!!,
                taskId = request.taskId,
                canonicalRepoId = request.canonicalRepoId,
                visibility = request.visibility,
                credentialId = credId,
                credentialVersion = if (credId != null) 1 else null,
                ref = request.ref,
                baseSha = request.baseSha,
                allowedPaths = request.allowedPaths,
                permissions = listOf("read"),
                routeMode = request.routeMode,
                status = GrantStatus.ACTIVE,
                createdAtIso = "2026-12-26T12:00:00Z",
                expiresAtIso = "2026-12-26T13:00:00Z",
            )
            remote[id] = record
            val token = if (request.routeMode == GrantRouteMode.DIRECT) "rorg_g_tok_$id" else null
            val link = if (request.routeMode == GrantRouteMode.LINK) "$baseUrl/v1/l/rorg_l_tok_$id" else null
            return GrantClientResult.Success(IssuedGrantSecret(record, token, link))
        }

        override suspend fun listGrants(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            taskId: String?,
            status: GrantStatus?,
        ): GrantClientResult<List<TaskGrantRecord>> {
            if (failNetwork) {
                return GrantClientResult.Failure(
                    TaskAuthError(TaskAuthErrorKind.NETWORK_ERROR, "Offline", retryable = true),
                )
            }
            return GrantClientResult.Success(
                remote.values.filter { taskId == null || it.taskId == taskId },
            )
        }

        override suspend fun validateGrant(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            grantId: String,
        ): GrantClientResult<GrantValidationResult> {
            val g = remote[grantId]
                ?: return GrantClientResult.Failure(TaskAuthError(TaskAuthErrorKind.GRANT_NOT_FOUND, "Missing"))
            return GrantClientResult.Success(GrantValidationResult(g, valid = g.status == GrantStatus.ACTIVE))
        }

        override suspend fun suspendGrant(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            grantId: String,
        ): GrantClientResult<TaskGrantRecord> {
            if (failNetwork) {
                return GrantClientResult.Failure(
                    TaskAuthError(TaskAuthErrorKind.NETWORK_ERROR, "Offline", retryable = true),
                )
            }
            val g = remote[grantId]!!
            val updated = g.copy(status = GrantStatus.SUSPENDED)
            remote[grantId] = updated
            return GrantClientResult.Success(updated)
        }

        override suspend fun resumeGrant(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            grantId: String,
        ): GrantClientResult<TaskGrantRecord> {
            val g = remote[grantId]!!
            if (g.status != GrantStatus.SUSPENDED) {
                return GrantClientResult.Failure(TaskAuthError(TaskAuthErrorKind.GRANT_REVOKED, "Cannot resume"))
            }
            val updated = g.copy(status = GrantStatus.ACTIVE)
            remote[grantId] = updated
            return GrantClientResult.Success(updated)
        }

        override suspend fun revokeGrant(
            baseUrl: String,
            controlKeyId: String,
            controlKeyBytes: ByteArray,
            grantId: String,
        ): GrantClientResult<TaskGrantRecord> {
            if (failNetwork) {
                return GrantClientResult.Failure(
                    TaskAuthError(TaskAuthErrorKind.NETWORK_ERROR, "Offline", retryable = true),
                )
            }
            val g = remote[grantId]!!
            val updated = g.copy(status = GrantStatus.REVOKED)
            remote[grantId] = updated
            return GrantClientResult.Success(updated)
        }
    }

    private fun seedGateway(
        store: FakeRegStore,
        id: String = "gw_1",
        status: GatewayStatus = GatewayStatus.REGISTERED,
        ownershipVerified: Boolean = true,
    ) {
        store.regs[id] = GatewayRegistration(
            gatewayId = id,
            displayName = "Gateway $id",
            baseUrl = "https://$id.workers.dev",
            cloudflareAccountId = "acc_1",
            cloudflareAccountHash = "hash_1",
            cloudflareCredentialId = "cf_1",
            workerName = id,
            d1DatabaseId = "db_1",
            d1DatabaseName = "db_$id",
            controlKeyId = "ck_$id",
            gatewayVersion = "1.0.0",
            status = status,
            ownershipVerified = ownershipVerified,
            snapshotsSupported = false,
            registeredAtEpochMs = nowMs,
            lastVerifiedAtEpochMs = nowMs,
        )
        store.keys["$id|ck_$id"] = ByteArray(32) { 0x42 }
    }

    private fun seedAssoc(
        store: FakeRegStore,
        gatewayId: String = "gw_1",
        credId: String = "cred_1",
        repo: String = "github:inscopexlabs/gitana",
        status: GatewayCredentialStatus = GatewayCredentialStatus.ACTIVE,
        expiresAt: Long? = nowMs + 3_600_000L,
    ) {
        store.assocs["$gatewayId|$credId"] = GatewayCredentialAssociation(
            gatewayId = gatewayId,
            credentialId = credId,
            canonicalRepoId = repo,
            displayName = credId,
            transferId = "tx_$credId",
            status = status,
            createdAtEpochMs = nowMs,
            expiresAtEpochMs = expiresAt,
        )
    }

    @Test
    fun `selectGateway refuses ambiguity when multiple verified gateways exist`() = runTest {
        val store = FakeRegStore()
        seedGateway(store, "gw_1")
        seedGateway(store, "gw_2")
        val service = TaskAuthorizationService(store, FakeGrantClient(), clockEpochMs = { nowMs })

        val auto = service.selectGateway(null)
        assertEquals(TaskAuthErrorKind.GATEWAY_AMBIGUOUS, (auto as GatewaySelectionResult.Failed).error.kind)

        val explicit = service.selectGateway("gw_2")
        assertEquals("gw_2", (explicit as GatewaySelectionResult.Selected).registration.gatewayId)

        seedGateway(store, "gw_unv", status = GatewayStatus.REGISTERED, ownershipVerified = false)
        val unverified = service.selectGateway("gw_unv")
        assertEquals(TaskAuthErrorKind.GATEWAY_NOT_VERIFIED, (unverified as GatewaySelectionResult.Failed).error.kind)
    }

    @Test
    fun `resolveCredentialSelection enforces explicit, inherit ambiguity, expiry, and repo isolation`() = runTest {
        val store = FakeRegStore()
        seedGateway(store, "gw_1")
        val service = TaskAuthorizationService(store, FakeGrantClient(), clockEpochMs = { nowMs })

        // Public repo requires mode = None
        assertTrue(
            service.resolveCredentialSelection("gw_1", "github:octocat/hello", GrantVisibility.PUBLIC, CredentialSelection.None)
                is CredentialResolutionResult.NonePublic,
        )
        assertEquals(
            TaskAuthErrorKind.INVALID_REQUEST,
            (service.resolveCredentialSelection("gw_1", "github:octocat/hello", GrantVisibility.PUBLIC, CredentialSelection.Inherit)
                as CredentialResolutionResult.Failed).error.kind,
        )

        // Private inherit with 0 active creds fails closed
        assertEquals(
            TaskAuthErrorKind.NO_ELIGIBLE_CREDENTIAL,
            (service.resolveCredentialSelection("gw_1", "github:inscopexlabs/gitana", GrantVisibility.PRIVATE, CredentialSelection.Inherit)
                as CredentialResolutionResult.Failed).error.kind,
        )

        // Single active cred inherits cleanly
        seedAssoc(store, credId = "cred_1")
        assertEquals(
            "cred_1",
            (service.resolveCredentialSelection("gw_1", "github:inscopexlabs/gitana", GrantVisibility.PRIVATE, CredentialSelection.Inherit)
                as CredentialResolutionResult.Resolved).credentialId,
        )

        // Two active creds -> CREDENTIAL_AMBIGUOUS
        seedAssoc(store, credId = "cred_2")
        assertEquals(
            TaskAuthErrorKind.CREDENTIAL_AMBIGUOUS,
            (service.resolveCredentialSelection("gw_1", "github:inscopexlabs/gitana", GrantVisibility.PRIVATE, CredentialSelection.Inherit)
                as CredentialResolutionResult.Failed).error.kind,
        )

        // Explicit expired cred rejected
        seedAssoc(store, credId = "cred_exp", expiresAt = nowMs - 1_000L)
        assertEquals(
            TaskAuthErrorKind.CREDENTIAL_EXPIRED,
            (service.resolveCredentialSelection("gw_1", "github:inscopexlabs/gitana", GrantVisibility.PRIVATE, CredentialSelection.Explicit("cred_exp"))
                as CredentialResolutionResult.Failed).error.kind,
        )

        // Explicit repo mismatch rejected
        seedAssoc(store, credId = "cred_other", repo = "github:other/repo")
        assertEquals(
            TaskAuthErrorKind.REPO_MISMATCH,
            (service.resolveCredentialSelection("gw_1", "github:inscopexlabs/gitana", GrantVisibility.PRIVATE, CredentialSelection.Explicit("cred_other"))
                as CredentialResolutionResult.Failed).error.kind,
        )
    }

    @Test
    fun `authorizeTask rejects write permissions, bad SHA, path traversal, and link TTL over 24h`() = runTest {
        val store = FakeRegStore()
        val client = FakeGrantClient()
        seedGateway(store)
        seedAssoc(store)
        val service = TaskAuthorizationService(store, client, clockEpochMs = { nowMs })

        val writeReq = TaskGrantRequest(
            taskId = "task_1",
            canonicalRepoId = "github:inscopexlabs/gitana",
            visibility = GrantVisibility.PRIVATE,
            baseSha = baseSha,
            allowedPaths = listOf("src"),
            routeMode = GrantRouteMode.DIRECT,
            permissions = listOf("write"),
        )
        assertEquals(TaskAuthErrorKind.WRITE_NOT_PERMITTED, (service.authorizeTask(writeReq) as TaskAuthOutcome.Failed).error.kind)

        val badSha = writeReq.copy(permissions = listOf("read"), baseSha = "not-a-sha")
        assertEquals(TaskAuthErrorKind.INVALID_REQUEST, (service.authorizeTask(badSha) as TaskAuthOutcome.Failed).error.kind)

        val badLink = writeReq.copy(permissions = listOf("read"), routeMode = GrantRouteMode.LINK, ttlSeconds = 86_401)
        assertEquals(TaskAuthErrorKind.INVALID_REQUEST, (service.authorizeTask(badLink) as TaskAuthOutcome.Failed).error.kind)

        for (p in listOf("../secret", "/abs/path", "src/%2e%2e/env", "*", "a\\b")) {
            val paths = if (p == "*") listOf("*", "src") else listOf(p)
            val res = service.authorizeTask(writeReq.copy(permissions = listOf("read"), allowedPaths = paths))
            assertEquals("Expected PATH_FORBIDDEN for $p", TaskAuthErrorKind.PATH_FORBIDDEN, (res as TaskAuthOutcome.Failed).error.kind)
        }
        assertEquals(0, client.createCalls)
    }

    @Test
    fun `authorizeTask resolves inherit, zeroes control key, persists metadata without token, and runs full lifecycle`() = runTest {
        val store = FakeRegStore()
        val client = FakeGrantClient()
        seedGateway(store)
        seedAssoc(store)
        val service = TaskAuthorizationService(store, client, clockEpochMs = { nowMs })

        val issued = service.authorizeTask(
            TaskGrantRequest(
                taskId = "task_life",
                canonicalRepoId = "github:inscopexlabs/gitana",
                visibility = GrantVisibility.PRIVATE,
                credentialSelection = CredentialSelection.Inherit,
                baseSha = baseSha,
                allowedPaths = listOf("modules/rorg"),
                routeMode = GrantRouteMode.DIRECT,
            ),
        ) as TaskAuthOutcome.Succeeded

        assertNotNull(issued.value.grantToken)
        assertNull(issued.value.linkBaseUrl)
        // Control key copy must be zeroed in finally.
        assertTrue(store.lastReadKeyCopy!!.all { it == 0.toByte() })
        // Persisted record exists with zero secret fields.
        val stored = store.getGrant(issued.value.record.grantId)!!
        assertEquals("cred_1", stored.credentialId)

        // Suspend -> validate(false) -> resume -> validate(true)
        assertEquals(GrantStatus.SUSPENDED, (service.suspendGrant(stored.grantId) as TaskAuthOutcome.Succeeded).value.status)
        assertFalse((service.validateGrant(stored.grantId) as TaskAuthOutcome.Succeeded).value.valid)
        assertEquals(GrantStatus.ACTIVE, (service.resumeGrant(stored.grantId) as TaskAuthOutcome.Succeeded).value.status)
        assertTrue((service.validateGrant(stored.grantId) as TaskAuthOutcome.Succeeded).value.valid)

        // Offline revoke marks revocationPendingSync = true; sync preserves flag; retry clears it.
        client.failNetwork = true
        val offlineRevoke = service.revokeGrant(stored.grantId) as TaskAuthOutcome.PendingOfflineSync
        assertEquals(GrantStatus.REVOKED, offlineRevoke.value.status)
        assertTrue(offlineRevoke.value.revocationPendingSync)

        client.failNetwork = false
        val synced = service.syncGrantsForGateway("gw_1") as TaskAuthOutcome.Succeeded
        assertTrue(synced.value.first().revocationPendingSync)

        val retried = service.retryPendingGrantRevocations("gw_1")
        assertEquals(1, retried.updated.size)
        assertEquals(0, retried.pendingSync.size)
        assertFalse(store.getGrant(stored.grantId)!!.revocationPendingSync)
        assertEquals(GrantStatus.REVOKED, client.remote[stored.grantId]!!.status)
    }

    @Test
    fun `revokeTaskGrants revokes all active and suspended grants for a task and isolates other tasks`() = runTest {
        val store = FakeRegStore()
        val client = FakeGrantClient()
        seedGateway(store)
        val service = TaskAuthorizationService(store, client, clockEpochMs = { nowMs })

        val g1 = (service.authorizeTask(
            TaskGrantRequest(
                taskId = "task_end",
                canonicalRepoId = "github:octocat/hello",
                visibility = GrantVisibility.PUBLIC,
                baseSha = baseSha,
                allowedPaths = listOf("README.md"),
                routeMode = GrantRouteMode.LINK,
                ttlSeconds = 900,
            ),
        ) as TaskAuthOutcome.Succeeded).value.record
        val g2 = (service.authorizeTask(
            TaskGrantRequest(
                taskId = "task_other",
                canonicalRepoId = "github:octocat/hello",
                visibility = GrantVisibility.PUBLIC,
                baseSha = baseSha,
                allowedPaths = listOf("README.md"),
                routeMode = GrantRouteMode.DIRECT,
            ),
        ) as TaskAuthOutcome.Succeeded).value.record

        val batch = service.revokeTaskGrants("task_end")
        assertEquals(1, batch.updated.size)
        assertEquals(GrantStatus.REVOKED, store.getGrant(g1.grantId)!!.status)
        assertEquals(GrantStatus.ACTIVE, store.getGrant(g2.grantId)!!.status)
    }
}
