package com.inscopexlabs.gitana.rorg.store

import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class CredentialIndexCodecTest {

    @Test
    fun `round-trips all Phase 2 metadata fields`() {
        val original = listOf(
            CredentialMetadata(
                id = "cred_1",
                kind = CredentialKind.GITHUB_FINE_GRAINED_PAT,
                label = "Primary Repo PAT",
                repoId = "inscopexlabs/gitana",
                canonicalRepoId = "github:inscopexlabs/gitana",
                status = CredentialStatus.ACTIVE,
                probeStatus = ProbeStatus.PARTIAL,
                rir006Accepted = true,
                rir006ProbesVerified = false,
                createdAtEpochMs = 1_700_000_000_000L,
                lastValidatedEpochMs = 1_700_000_010_000L,
                githubAccountLogin = "octocat",
                permissionScope = listOf("contents:read"),
                expiresAtEpochMs = 1_800_000_000_000L,
                replacesId = "cred_0",
                replacedById = "cred_2",
            ),
            CredentialMetadata(
                id = "cred_cf",
                kind = CredentialKind.CLOUDFLARE_API_TOKEN,
                label = "CF Deploy Token",
                status = CredentialStatus.REVOKED_LOCAL,
                probeStatus = ProbeStatus.PASSED,
                rir006Accepted = true,
                createdAtEpochMs = 1_700_000_005_000L,
            ),
        )

        val decoded = CredentialIndexCodec.decode(CredentialIndexCodec.encode(original))
        assertEquals(original, decoded)
    }

    @Test
    fun `corrupt JSON fails closed to empty list`() {
        assertTrue(CredentialIndexCodec.decode("{not-json").isEmpty())
    }

    @Test
    fun `AAD binds namespace, kind, id, and canonical repo id`() {
        val a = CredentialMetadata(
            id = "cred_1",
            kind = CredentialKind.GITHUB_FINE_GRAINED_PAT,
            label = "a",
            repoId = "owner/repo-a",
            createdAtEpochMs = 1L,
        )
        val bDifferentRepo = a.copy(
            repoId = "owner/repo-b",
            canonicalRepoId = "github:owner/repo-b",
        )
        val cDifferentId = a.copy(id = "cred_2")
        val dDifferentKind = a.copy(
            kind = CredentialKind.CLOUDFLARE_API_TOKEN,
            repoId = null,
            canonicalRepoId = null,
        )

        val aadA = String(CredentialIndexCodec.aadBytesForSecret(a), StandardCharsets.UTF_8)
        assertEquals("rorg_vault|GITHUB_FINE_GRAINED_PAT|cred_1|github:owner/repo-a", aadA)
        assertFalse(CredentialIndexCodec.aadBytesForSecret(a).contentEquals(CredentialIndexCodec.aadBytesForSecret(bDifferentRepo)))
        assertFalse(CredentialIndexCodec.aadBytesForSecret(a).contentEquals(CredentialIndexCodec.aadBytesForSecret(cDifferentId)))
        assertFalse(CredentialIndexCodec.aadBytesForSecret(a).contentEquals(CredentialIndexCodec.aadBytesForSecret(dDifferentKind)))
    }
}
