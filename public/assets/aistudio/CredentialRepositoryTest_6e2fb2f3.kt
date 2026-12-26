package com.inscopexlabs.gitana.rorg.repo

import android.content.Context
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.RemoteErrorKind
import com.inscopexlabs.gitana.rorg.model.ValidationResult
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import com.inscopexlabs.gitana.rorg.validator.CloudflareRemoteProbe
import com.inscopexlabs.gitana.rorg.validator.GitHubRemoteProbe
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Repository-level tests using in-memory fakes for the store and probes.
 *
 * These tests are pure JVM; they never touch the network and never touch the
 * Android Keystore. The real [CredentialStore] is replaced by
 * [InMemoryCredentialStore], and the probes by deterministic fakes.
 */
class CredentialRepositoryTest {

    // --- Fakes ---------------------------------------------------------

    private class InMemoryCredentialStore : CredentialStore(FakeContext()) {
        private val secrets = mutableMapOf<String, String>()
        private val metas = mutableMapOf<String, CredentialMetadata>()

        override suspend fun listMetadata(): List<CredentialMetadata> =
            metas.values.sortedByDescending { it.createdAtEpochMs }

        override suspend fun getMetadata(id: String): CredentialMetadata? = metas[id]

        override suspend fun save(
            metadata: CredentialMetadata,
            secret: String
        ): CredentialMetadata {
            metas[metadata.id] = metadata
            secrets[metadata.id] = secret
            return metadata
        }

        override suspend fun updateMetadata(metadata: CredentialMetadata): CredentialMetadata {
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

    private class FakeContext : Context() {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int) =
            throw UnsupportedOperationException("not used in tests")
    }

    private class FakeGitHubProbe(
        private val result: ValidationResult
    ) : GitHubRemoteProbe() {
        override suspend fun probe(token: String, repoId: String) = result
    }

    private class FakeCloudflareProbe(
        private val result: ValidationResult
    ) : CloudflareRemoteProbe() {
        override suspend fun probe(token: String) = result
    }

    // --- Tests ---------------------------------------------------------

    @Test
    fun `saving a valid github pat stores metadata as partial per RIR-006`() = runTest {
        val store = InMemoryCredentialStore()
        val probe = FakeGitHubProbe(
            ValidationResult.Valid(ProbeStatus.PARTIAL, rir006Gap = true)
        )
        val repo = CredentialRepository(store, probe, FakeCloudflareProbe(
            ValidationResult.Valid(ProbeStatus.PASSED)
        ))

        val token = "github_pat_" + "A".repeat(40)
        val outcome = repo.saveGitHubPat(token, "owner/repo")

        assertTrue(outcome is CredentialRepository.SaveOutcome.Stored)
        val stored = (outcome as CredentialRepository.SaveOutcome.Stored).metadata
        assertEquals(CredentialKind.GITHUB_FINE_GRAINED_PAT, stored.kind)
        assertEquals(ProbeStatus.PARTIAL, stored.probeStatus)
        assertEquals(false, stored.rir006Accepted)
        assertEquals(CredentialStatus.ACTIVE, stored.status)

        val listed = repo.list()
        assertEquals(1, listed.size)
        assertEquals(stored.id, listed.first().id)
    }

    @Test
    fun `accepting RIR-006 gap unblocks the credential`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(ValidationResult.Valid(ProbeStatus.PARTIAL, rir006Gap = true)),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED))
        )

        val token = "github_pat_" + "A".repeat(40)
        val stored = (repo.saveGitHubPat(token, "owner/repo")
                as CredentialRepository.SaveOutcome.Stored).metadata

        val accepted = repo.acceptRir006(stored.id)
        assertNotNull(accepted)
        assertTrue(accepted!!.rir006Accepted)
    }

    @Test
    fun `revoking locally removes the secret but keeps the record`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(ValidationResult.Valid(ProbeStatus.PARTIAL, rir006Gap = true)),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED))
        )

        val token = "github_pat_" + "A".repeat(40)
        val stored = (repo.saveGitHubPat(token, "owner/repo")
                as CredentialRepository.SaveOutcome.Stored).metadata

        val revoked = repo.revokeLocal(stored.id)
        assertNotNull(revoked)
        assertEquals(CredentialStatus.REVOKED_LOCAL, revoked!!.status)
        assertNull(store.readSecret(stored.id))
        assertEquals(1, repo.list().size)
    }

    @Test
    fun `deleting a credential removes both record and secret`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(ValidationResult.Valid(ProbeStatus.PARTIAL, rir006Gap = true)),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED))
        )

        val token = "github_pat_" + "A".repeat(40)
        val stored = (repo.saveGitHubPat(token, "owner/repo")
                as CredentialRepository.SaveOutcome.Stored).metadata

        val deleted = repo.delete(stored.id)
        assertTrue(deleted)
        assertNull(store.getMetadata(stored.id))
        assertNull(store.readSecret(stored.id))
    }

    @Test
    fun `saving a classic pat is rejected before any network call`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(ValidationResult.Valid(ProbeStatus.PARTIAL, rir006Gap = true)),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED))
        )

        val outcome = repo.saveGitHubPat("ghp_" + "x".repeat(36), "owner/repo")
        assertTrue(outcome is CredentialRepository.SaveOutcome.Rejected)
        assertEquals(0, repo.list().size)
    }

    @Test
    fun `saving a cloudflare token with successful probe stores as passed`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(ValidationResult.Valid(ProbeStatus.PARTIAL, rir006Gap = true)),
            FakeCloudflareProbe(ValidationResult.Valid(ProbeStatus.PASSED))
        )

        val outcome = repo.saveCloudflareToken("cf-token-abc-123")
        assertTrue(outcome is CredentialRepository.SaveOutcome.Stored)
        val stored = (outcome as CredentialRepository.SaveOutcome.Stored).metadata
        assertEquals(CredentialKind.CLOUDFLARE_API_TOKEN, stored.kind)
        assertEquals(ProbeStatus.PASSED, stored.probeStatus)
        assertEquals(CredentialStatus.ACTIVE, stored.status)
    }

    @Test
    fun `cloudflare probe network error marks credential invalid`() = runTest {
        val store = InMemoryCredentialStore()
        val repo = CredentialRepository(
            store,
            FakeGitHubProbe(ValidationResult.Valid(ProbeStatus.PARTIAL, rir006Gap = true)),
            FakeCloudflareProbe(
                ValidationResult.RemoteError(RemoteErrorKind.NETWORK, httpCode = null)
            )
        )

        val outcome = repo.saveCloudflareToken("cf-token-abc-123")
        assertTrue(outcome is CredentialRepository.SaveOutcome.Stored)
        val stored = (outcome as CredentialRepository.SaveOutcome.Stored).metadata
        assertEquals(CredentialStatus.INVALID, stored.status)
        assertEquals(ProbeStatus.FAILED, stored.probeStatus)
    }
}