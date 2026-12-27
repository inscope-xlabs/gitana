package com.inscopexlabs.gitana.rorg.auth.store

import com.inscopexlabs.gitana.rorg.auth.model.GrantRouteMode
import com.inscopexlabs.gitana.rorg.auth.model.GrantStatus
import com.inscopexlabs.gitana.rorg.auth.model.GrantVisibility
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationCodec
import com.inscopexlabs.gitana.rorg.provision.store.GatewayAssociationCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [TaskGrantCodec] (`P6.4`, `P6.5`): distinct AADs, round-trip fidelity,
 * zero secret fields serialized, and fail-closed unknown status handling.
 */
class TaskGrantCodecTest {

    private fun sampleGrant(
        id: String = "gr_01",
        status: GrantStatus = GrantStatus.ACTIVE,
        routeMode: GrantRouteMode = GrantRouteMode.DIRECT,
        pending: Boolean = false,
    ) = TaskGrantRecord(
        grantId = id,
        gatewayId = "gw_abc",
        taskId = "task_123",
        canonicalRepoId = "github:inscopexlabs/gitana",
        visibility = GrantVisibility.PRIVATE,
        credentialId = "cred_01",
        credentialVersion = 2,
        ref = "refs/heads/main",
        baseSha = "a".repeat(40),
        allowedPaths = listOf("modules/rorg", "docs/agent-classes-and-routes.md"),
        permissions = listOf("read"),
        routeMode = routeMode,
        status = status,
        createdAtIso = "2026-12-26T12:00:00Z",
        expiresAtIso = "2026-12-26T13:00:00Z",
        revocationPendingSync = pending,
        lastError = if (pending) "Offline" else null,
    )

    @Test
    fun `uses distinct AAD from registrations, attempts, and credential associations`() {
        val grantAad = String(TaskGrantCodec.aadForGrants())
        assertFalse(grantAad == String(GatewayRegistrationCodec.aadForRegistrations()))
        assertFalse(grantAad == String(GatewayRegistrationCodec.aadForAttempts()))
        assertFalse(grantAad == String(GatewayAssociationCodec.aadForAssociations()))
        assertFalse(grantAad == String(GatewayRegistrationCodec.aadForControlKey("gw_abc", "ck_1")))
    }

    @Test
    fun `round trips grant metadata and never encodes secret fields`() {
        val input = listOf(
            sampleGrant(id = "gr_1", status = GrantStatus.ACTIVE, routeMode = GrantRouteMode.DIRECT),
            sampleGrant(id = "gr_2", status = GrantStatus.REVOKED, routeMode = GrantRouteMode.LINK, pending = true),
        )
        val encoded = TaskGrantCodec.encodeGrants(input)
        for (forbidden in listOf("grantToken", "linkToken", "linkBaseUrl", "patValue", "wrappedDek", "kek", "controlKey")) {
            assertFalse("Forbidden field $forbidden found in encoded grants JSON", encoded.contains("\"$forbidden\""))
        }
        val decoded = TaskGrantCodec.decodeGrants(encoded)
        assertEquals(input, decoded)
    }

    @Test
    fun `unknown status fails closed to REVOKED`() {
        val encoded = TaskGrantCodec.encodeGrants(listOf(sampleGrant()))
            .replace("\"status\":\"active\"", "\"status\":\"unexpected_state\"")
        val decoded = TaskGrantCodec.decodeGrants(encoded)
        assertEquals(1, decoded.size)
        assertEquals(GrantStatus.REVOKED, decoded[0].status)
        assertTrue(decoded[0].permissions == listOf("read"))
    }
}
