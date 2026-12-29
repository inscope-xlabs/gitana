package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.repo.CredentialRepository
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the `PatReadOnlyVerifier` contract (`Issue 5`).
 * Passing fake verifiers exist strictly in test sources; production defaults to
 * [FailClosedPatReadOnlyVerifier].
 */
class PatReadOnlyVerifierTest {

    private class FakeStore : CredentialStore() {
        val metas = linkedMapOf<String, CredentialMetadata>()
        val secrets = linkedMapOf<String, String>()

        override suspend fun getMetadata(id: String): CredentialMetadata? = metas[id]
        override suspend fun listMetadata(): List<CredentialMetadata> = metas.values.toList()
        override suspend fun readSecret(id: String): String? = secrets[id]
        override suspend fun updateMetadata(metadata: CredentialMetadata): CredentialMetadata {
            require(metas.containsKey(metadata.id)) { "Unknown credential: ${metadata.id}" }
            metas[metadata.id] = metadata
            return metadata
        }
    }

    private fun seedPat(store: FakeStore): String {
        val id = "cred_pat_verify"
        store.metas[id] = CredentialMetadata(
            id = id,
            kind = CredentialKind.GITHUB_FINE_GRAINED_PAT,
            label = "Verify PAT",
            repoId = "acme/repo",
            canonicalRepoId = "github:acme/repo",
            status = CredentialStatus.ACTIVE,
            probeStatus = ProbeStatus.PARTIAL,
            rir006Accepted = false,
            rir006ProbesVerified = false,
            createdAtEpochMs = 1_766_700_000_000L,
        )
        store.secrets[id] = "github_pat_" + "A".repeat(40)
        return id
    }

    @Test
    fun `default FailClosedPatReadOnlyVerifier keeps rir006ProbesVerified false`() = runTest {
        val store = FakeStore()
        val id = seedPat(store)
        val repo = CredentialRepository(store = store, patReadOnlyVerifier = FailClosedPatReadOnlyVerifier())

        val result = repo.verifyReadOnlyScope(id)
        assertTrue(result is PatVerificationResult.AmbiguousRefused)
        assertFalse(store.metas[id]!!.rir006ProbesVerified)
        assertEquals(ProbeStatus.AMBIGUOUS_REFUSED, store.metas[id]!!.probeStatus)
    }

    @Test
    fun `test-only verifier toggles rir006ProbesVerified strictly on Verified outcome`() = runTest {
        val store = FakeStore()
        val id = seedPat(store)

        val writeCapableRepo = CredentialRepository(
            store = store,
            patReadOnlyVerifier = object : PatReadOnlyVerifier {
                override suspend fun verify(patValue: String, canonicalRepoId: String) =
                    PatVerificationResult.FailedWriteCapable("Token could create branch")
            },
        )
        assertTrue(writeCapableRepo.verifyReadOnlyScope(id) is PatVerificationResult.FailedWriteCapable)
        assertFalse(store.metas[id]!!.rir006ProbesVerified)
        assertEquals(ProbeStatus.FAILED_WRITE_CAPABLE, store.metas[id]!!.probeStatus)

        val verifiedRepo = CredentialRepository(
            store = store,
            patReadOnlyVerifier = object : PatReadOnlyVerifier {
                override suspend fun verify(patValue: String, canonicalRepoId: String) =
                    PatVerificationResult.Verified()
            },
        )
        assertTrue(verifiedRepo.verifyReadOnlyScope(id) is PatVerificationResult.Verified)
        assertTrue(store.metas[id]!!.rir006ProbesVerified)
        assertEquals(ProbeStatus.PASSED, store.metas[id]!!.probeStatus)
    }
}
