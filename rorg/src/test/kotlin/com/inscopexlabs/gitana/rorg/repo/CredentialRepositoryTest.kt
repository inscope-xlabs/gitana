package com.inscopexlabs.gitana.rorg.repo

import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialSelectionResult
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.FormatErrorReason
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.RemoteErrorKind
import com.inscopexlabs.gitana.rorg.model.TransferGateDecision
import com.inscopexlabs.gitana.rorg.model.ValidationResult
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import com.inscopexlabs.gitana.rorg.validator.CloudflareRemoteProbe
import com.inscopexlabs.gitana.rorg.validator.GitHubRemoteProbe
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Pure-JVM lifecycle tests for [CredentialRepository] covering storage,
 * rotation, immutability, selection ambiguity, expiry, `RIR-006` fail-closed
 * transfer gate, `RIR-011` local revoke, and zero secret exposure.
 */
class CredentialRepositoryTest {

    // --- Fakes ---------------------------------------------------------

    private class InMemoryCredentialStore : CredentialStore() {
        private val secrets = mutableMapOf<String, String>()
        private val metas = mutableMapOf<String, CredentialMetadata>()

        override suspend fun listMetadata(): List<CredentialMetadata> =
            metas.values.sortedByDescending { it.createdAtEpochMs }

        override suspend fun getMetadata(id: String): CredentialMetadata? = metas[id]

        override suspend fun save(
            metadata: CredentialMetadata,
            secret: String,
        ): CredentialMetadata {
            val existing = metas[metadata.id]
            if (existing != null) {
                require(existing.canonicalRepoId == metadata.canonicalRepoId)
                require(existing.kind == metadata.kind)
            }
            metas[metadata.id] = metadata
            secrets[metadata.id] = secret
            return metadata
        }

        override suspend fun replace(
            oldId: String,
            newMetadata: CredentialMetadata,
            newSecret: String,
        ): Pair<CredentialMetadata, CredentialMetadata>? {
            val old = metas[oldId] ?: return null
            require(old.kind == newMetadata.kind)
            if (old.kind == CredentialKind.GITHUB_FINE_GRAINED_PAT) {
                require(old.canonicalRepoId == newMetadata.canonicalRepoId)
            }
            val successor = newMetadata.copy(replacesId = old.id)
            val updatedOld = old.copy(status = CredentialStatus.REPLACED, replacedById = successor.id)
            metas[oldId] = updatedOld
            metas[successor.id] = successor
            secrets.remove(oldId)
            secrets[successor.id] = newSecret
            return updatedOld to successor
        }

        override suspend fun updateMetadata(metadata: CredentialMetadata): CredentialMetadata {
            val existing = metas[metadata.id]
            if (existing != null) {
                require(existing.canonicalRepoId == metadata.canonicalRepoId)
                require(existing.kind == metadata.kind)
            }
            metas[metadata.id] = metadata
            return metadata
        }

        override suspend fun readSecret(id: String): String? = secrets[id]

        override suspend fun revokeLocal(id: String): CredentialMetadata? {
            val m = metas[id] ?: return null
            val updated = m.copy(status = CredentialStatus.REVOKED_LOCAL)
            metas[id] = updated
            secrets.remove(id)
            return updated
        }

        override suspend fun delete(id: String): Boolean {
            secrets.remove(id)
            return metas.remove(id) != null
        }

        override suspend fun acceptRir006Gap(id: String): CredentialMetadata? {
            val m = metas[id] ?: return null
            val updated = m.copy(rir006Accepted = true, probeStatus = ProbeStatus.PARTIAL)
            metas[id] = updated
            return updated
        }
    }

    private class FakeGitHubProbe(
        var result: ValidationResult,
    ) : GitHubRemoteProbe() {
        override suspend fun probe(token: String, repoId: String) = result
    }

    private class FakeCloudflareProbe(
        var result: ValidationResult,
    ) : CloudflareRemoteProbe() {
        override suspend fun probe(token: String) = result
    }

    private val baseTime = 1_750_000_000_000L
    private val validPat1 = "github_pat_" + "A".repeat(40)
    private val validPat2 = "github_pat_" + "B".repeat(40)

    private fun validGitHubResult(
        repo: String = "github:owner/repo",
        login: String? = "octocat",
        expiresAt: Long? = null,
    ) = ValidationResult.Valid(
        probeStatus = ProbeStatus.PARTIAL,
        rir006Gap = true,
        canonicalRepoId = repo,
        githubAccountLogin = login,
        expiresAtEpochMs = expiresAt,
        detectedScopes = listOf("contents:read"),
    )

    // --- Tests ---------------------------------------------------------

    @Test
    fun `saving a valid github pat stores metadata as partial per RIR-006`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store = store,
            gitHubProbe = FakeGitHubProbe(validGitHubResult()),
            cloudflareProbe = FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
            clock = { baseTime },
        )

        val outcome = repo.saveGitHubPat(validPat1, "Owner/Repo", label = "Main Repo PAT")

        assertTrue(outcome is CredentialRepository.SaveOutcome.Stored)
        val stored = (outcome as CredentialRepository.SaveOutcome.Stored).metadata
        assertEquals(CredentialKind.GITHUB_FINE_GRAINED_PAT, stored.kind)
        assertEquals("github:owner/repo", stored.canonicalRepoId)
        assertEquals("owner/repo", stored.repoId)
        assertEquals("Main Repo PAT", stored.label)
        assertEquals("octocat", stored.githubAccountLogin)
        assertEquals(ProbeStatus.PARTIAL, stored.probeStatus)
        assertFalse(stored.rir006Accepted)
        assertFalse(stored.rir006ProbesVerified)
        assertEquals(CredentialStatus.ACTIVE, stored.status)
        // Secret must never appear in metadata representation.
        assertFalse(stored.toString().contains(validPat1))
    }

    @Test
    fun `accepting RIR-006 gap records attestation but keeps live transfer blocked until probes verified`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store = store,
            gitHubProbe = FakeGitHubProbe(validGitHubResult()),
            cloudflareProbe = FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
            clock = { baseTime },
        )

        val stored = (repo.saveGitHubPat(validPat1, "owner/repo")
            as CredentialRepository.SaveOutcome.Stored).metadata

        val accepted = repo.acceptRir006(stored.id)
        assertNotNull(accepted)
        assertTrue(accepted!!.rir006Accepted)
        assertFalse(accepted.rir006ProbesVerified)
        assertEquals(
            TransferGateDecision.BLOCKED_RIR006_UNVERIFIED,
            repo.transferGateDecision(stored.id, baseTime),
        )
    }

    @Test
    fun `revoking locally removes the secret but keeps the record`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(validGitHubResult()),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
            clock = { baseTime },
        )

        val stored = (repo.saveGitHubPat(validPat1, "owner/repo")
            as CredentialRepository.SaveOutcome.Stored).metadata

        val revoked = repo.revokeLocal(stored.id)
        assertNotNull(revoked)
        assertEquals(CredentialStatus.REVOKED_LOCAL, revoked!!.status)
        assertNull(store.readSecret(stored.id))
        assertEquals(1, repo.list().size)
        // Revoked credentials cannot be revalidated.
        assertNull(repo.revalidate(stored.id))
    }

    @Test
    fun `deleting a credential removes both record and secret`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(validGitHubResult()),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
            clock = { baseTime },
        )

        val stored = (repo.saveGitHubPat(validPat1, "owner/repo")
            as CredentialRepository.SaveOutcome.Stored).metadata

        assertTrue(repo.delete(stored.id))
        assertNull(store.getMetadata(stored.id))
        assertNull(store.readSecret(stored.id))
    }

    @Test
    fun `saving a classic pat or overly long display name is rejected offline`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(validGitHubResult()),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
        )

        val classic = repo.saveGitHubPat("ghp_" + "x".repeat(36), "owner/repo")
        assertTrue(classic is CredentialRepository.SaveOutcome.Rejected)
        assertEquals(
            FormatErrorReason.CLASSIC_PAT_REJECTED,
            ((classic as CredentialRepository.SaveOutcome.Rejected).validation as ValidationResult.FormatError).reason,
        )

        val longLabel = repo.saveGitHubPat(validPat1, "owner/repo", label = "x".repeat(65))
        assertTrue(longLabel is CredentialRepository.SaveOutcome.Rejected)
        assertEquals(
            FormatErrorReason.DISPLAY_NAME_TOO_LONG,
            ((longLabel as CredentialRepository.SaveOutcome.Rejected).validation as ValidationResult.FormatError).reason,
        )
        assertEquals(0, repo.list().size)
    }

    @Test
    fun `replacing a github pat preserves history and deletes old secret only on success`() = runTest {
        val store = InMemoryCredentialStore()
        val ghProbe = FakeGitHubProbe(validGitHubResult())
        var now = baseTime
        val repo = CredentialRepository(
            store,
            ghProbe,
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
            clock = { now },
        )

        val first = (repo.saveGitHubPat(validPat1, "owner/repo", label = "PAT v1")
            as CredentialRepository.SaveOutcome.Stored).metadata

        // Failed replacement must leave the old credential active and its secret intact.
        ghProbe.result = ValidationResult.RemoteError(RemoteErrorKind.UNAUTHORIZED, 401)
        val failedReplace = repo.replaceGitHubPat(first.id, validPat2, label = "PAT v2")
        assertTrue(failedReplace is CredentialRepository.ReplaceOutcome.ValidationFailed)
        assertEquals(CredentialStatus.ACTIVE, store.getMetadata(first.id)!!.status)
        assertEquals(validPat1, store.readSecret(first.id))

        // Successful replacement preserves old metadata as REPLACED and removes old secret.
        now += 10_000L
        ghProbe.result = validGitHubResult()
        val replaced = repo.replaceGitHubPat(first.id, validPat2, label = "PAT v2")
        assertTrue(replaced is CredentialRepository.ReplaceOutcome.Replaced)
        val r = replaced as CredentialRepository.ReplaceOutcome.Replaced
        assertEquals(CredentialStatus.REPLACED, r.oldMetadata.status)
        assertEquals(r.newMetadata.id, r.oldMetadata.replacedById)
        assertEquals(r.oldMetadata.id, r.newMetadata.replacesId)
        assertEquals(first.canonicalRepoId, r.newMetadata.canonicalRepoId)
        assertNull(store.readSecret(first.id))
        assertEquals(validPat2, store.readSecret(r.newMetadata.id))
        assertEquals(2, repo.listForRepo("owner/repo").size)
        assertEquals(1, repo.listActiveForRepo("owner/repo", now).size)
    }

    @Test
    fun `selection enforces exact repo match and refuses ambiguity`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(validGitHubResult()),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
            clock = { baseTime },
        )

        val a1 = (repo.saveGitHubPat(validPat1, "owner/repo")
            as CredentialRepository.SaveOutcome.Stored).metadata
        val a2 = (repo.saveGitHubPat(validPat2, "owner/repo")
            as CredentialRepository.SaveOutcome.Stored).metadata

        // Two active creds for same repo -> Ambiguous on implicit inherit.
        val ambiguous = repo.selectForRepo("owner/repo", nowEpochMs = baseTime)
        assertTrue(ambiguous is CredentialSelectionResult.Ambiguous)

        // Explicit ID resolves cleanly.
        val explicit = repo.selectForRepo("owner/repo", explicitCredentialId = a1.id, nowEpochMs = baseTime)
        assertTrue(explicit is CredentialSelectionResult.Selected)
        assertEquals(a1.id, (explicit as CredentialSelectionResult.Selected).metadata.id)

        // Explicit ID for wrong repository fails with RepoMismatch.
        val mismatch = repo.selectForRepo("other/repo", explicitCredentialId = a2.id, nowEpochMs = baseTime)
        assertTrue(mismatch is CredentialSelectionResult.RepoMismatch)

        // Revoking one resolves ambiguity for implicit inherit.
        repo.revokeLocal(a1.id)
        val inherited = repo.selectForRepo("owner/repo", nowEpochMs = baseTime)
        assertTrue(inherited is CredentialSelectionResult.Selected)
        assertEquals(a2.id, (inherited as CredentialSelectionResult.Selected).metadata.id)
    }

    @Test
    fun `expiry window marks credential expiring soon and expired`() = runTest {
        val store = InMemoryCredentialStore()
        val expiry = baseTime + TimeUnit.DAYS.toMillis(5)
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(validGitHubResult(expiresAt = expiry)),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
            clock = { baseTime },
        )

        val stored = (repo.saveGitHubPat(validPat1, "owner/repo")
            as CredentialRepository.SaveOutcome.Stored).metadata
        assertEquals(CredentialStatus.EXPIRING_SOON, stored.status)
        assertTrue(stored.isUsable(baseTime))
        assertEquals(CredentialStatus.EXPIRED, stored.effectiveStatus(expiry + 1L))
        assertFalse(stored.isUsable(expiry + 1L))
    }

    @Test
    fun `saving a cloudflare token with successful probe stores as passed`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(validGitHubResult()),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
            clock = { baseTime },
        )

        val outcome = repo.saveCloudflareToken("cf-token-abc-123", label = "Deploy Token")
        assertTrue(outcome is CredentialRepository.SaveOutcome.Stored)
        val stored = (outcome as CredentialRepository.SaveOutcome.Stored).metadata
        assertEquals(CredentialKind.CLOUDFLARE_API_TOKEN, stored.kind)
        assertEquals("Deploy Token", stored.label)
        assertEquals(ProbeStatus.PASSED, stored.probeStatus)
        assertEquals(CredentialStatus.ACTIVE, stored.status)
    }

    @Test
    fun `cloudflare probe network error marks credential invalid`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(validGitHubResult()),
            FakeCloudflareProbe(
                ValidationResult.RemoteError(RemoteErrorKind.NETWORK, httpCode = null),
            ),
            clock = { baseTime },
        )

        val outcome = repo.saveCloudflareToken("cf-token-abc-123")
        assertTrue(outcome is CredentialRepository.SaveOutcome.Stored)
        val stored = (outcome as CredentialRepository.SaveOutcome.Stored).metadata
        assertEquals(CredentialStatus.INVALID, stored.status)
        assertEquals(ProbeStatus.FAILED, stored.probeStatus)
    }

    @Test
    fun `replacing a cloudflare token keeps history and wipes old secret`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(validGitHubResult()),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
            clock = { baseTime },
        )

        val first = (repo.saveCloudflareToken("cf-old-token", label = "CF v1")
            as CredentialRepository.SaveOutcome.Stored).metadata
        val outcome = repo.replaceCloudflareToken(first.id, "cf-new-token", label = "CF v2")
        assertTrue(outcome is CredentialRepository.ReplaceOutcome.Replaced)
        val replaced = outcome as CredentialRepository.ReplaceOutcome.Replaced
        assertEquals(CredentialStatus.REPLACED, replaced.oldMetadata.status)
        assertNull(store.readSecret(first.id))
        assertEquals("cf-new-token", store.readSecret(replaced.newMetadata.id))
    }

    @Test
    fun `transient revalidation failures leave the credential unchanged`() = runTest {
        val store = InMemoryCredentialStore()
        val ghProbe = FakeGitHubProbe(validGitHubResult())
        val repo = CredentialRepository(
            store,
            ghProbe,
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED)),
            clock = { baseTime },
        )
        val stored = (repo.saveGitHubPat(validPat1, "owner/repo")
            as CredentialRepository.SaveOutcome.Stored).metadata

        listOf(
            ValidationResult.RemoteError(RemoteErrorKind.NETWORK),
            ValidationResult.RemoteError(RemoteErrorKind.RATE_LIMITED, 429),
            ValidationResult.RemoteError(RemoteErrorKind.UNEXPECTED, 503),
        ).forEach { failure ->
            ghProbe.result = failure
            assertEquals(failure, repo.revalidate(stored.id))
            assertEquals(stored, store.getMetadata(stored.id))
        }

        ghProbe.result = ValidationResult.RemoteError(RemoteErrorKind.UNAUTHORIZED, 401)
        repo.revalidate(stored.id)
        assertEquals(CredentialStatus.INVALID, store.getMetadata(stored.id)!!.status)
    }
}
