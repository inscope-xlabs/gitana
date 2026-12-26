package com.inscopexlabs.gitana.rorg.repo

import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.ValidationResult
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import com.inscopexlabs.gitana.rorg.validator.CloudflareRemoteProbe
import com.inscopexlabs.gitana.rorg.validator.GitHubRemoteProbe
import com.inscopexlabs.gitana.rorg.validator.PatFormatValidator
import java.util.UUID

/**
 * Orchestrates validation + persistence for the RORG credential vault.
 *
 * This is the single entry point the UI / ViewModel should call. It is
 * deliberately thin: all format rules live in [PatFormatValidator], all
 * network I/O in the remote probes, and all encryption in [CredentialStore].
 */
class CredentialRepository(
    private val store: CredentialStore,
    private val gitHubProbe: GitHubRemoteProbe = GitHubRemoteProbe(),
    private val cloudflareProbe: CloudflareRemoteProbe = CloudflareRemoteProbe()
) {

    suspend fun list(): List<CredentialMetadata> = store.listMetadata()

    /**
     * Save a GitHub fine-grained PAT for a repository.
     *
     * Runs offline format checks, then a remote probe. On a 200 from GitHub the
     * probe returns PARTIAL (RIR-006) — the credential is saved with
     * probeStatus = PARTIAL and rir006Accepted = false, so transfers remain
     * blocked until the owner accepts the gap.
     */
    suspend fun saveGitHubPat(
        rawToken: String,
        repoId: String,
        label: String = repoId
    ): SaveOutcome {
        val format = PatFormatValidator.validateGitHubPat(rawToken)
        if (format !is ValidationResult.Valid) {
            return SaveOutcome.Rejected(format)
        }
        val repoCheck = PatFormatValidator.validateRepoId(repoId)
        if (repoCheck !is ValidationResult.Valid) {
            return SaveOutcome.Rejected(repoCheck)
        }

        val probe = gitHubProbe.probe(rawToken, repoId)
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()

        val metadata = when (probe) {
            is ValidationResult.Valid -> CredentialMetadata(
                id = id,
                kind = CredentialKind.GITHUB_FINE_GRAINED_PAT,
                label = label,
                repoId = repoId,
                status = CredentialStatus.ACTIVE,
                probeStatus = probe.probeStatus,   // PARTIAL per RIR-006
                rir006Accepted = false,
                createdAtEpochMs = now,
                lastValidatedEpochMs = now
            )
            else -> CredentialMetadata(
                id = id,
                kind = CredentialKind.GITHUB_FINE_GRAINED_PAT,
                label = label,
                repoId = repoId,
                status = CredentialStatus.INVALID,
                probeStatus = ProbeStatus.FAILED,
                rir006Accepted = false,
                createdAtEpochMs = now,
                lastValidatedEpochMs = now
            )
        }

        store.save(metadata, rawToken)
        return SaveOutcome.Stored(metadata, probe)
    }

    /** Save a Cloudflare API token. */
    suspend fun saveCloudflareToken(
        rawToken: String,
        label: String = "Cloudflare API token"
    ): SaveOutcome {
        val format = PatFormatValidator.validateCloudflareToken(rawToken)
        if (format !is ValidationResult.Valid) {
            return SaveOutcome.Rejected(format)
        }

        val probe = cloudflareProbe.probe(rawToken)
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()

        val metadata = when (probe) {
            is ValidationResult.Valid -> CredentialMetadata(
                id = id,
                kind = CredentialKind.CLOUDFLARE_API_TOKEN,
                label = label,
                status = CredentialStatus.ACTIVE,
                probeStatus = probe.probeStatus,   // PASSED
                rir006Accepted = true,
                createdAtEpochMs = now,
                lastValidatedEpochMs = now
            )
            else -> CredentialMetadata(
                id = id,
                kind = CredentialKind.CLOUDFLARE_API_TOKEN,
                label = label,
                status = CredentialStatus.INVALID,
                probeStatus = ProbeStatus.FAILED,
                rir006Accepted = true,
                createdAtEpochMs = now,
                lastValidatedEpochMs = now
            )
        }

        store.save(metadata, rawToken)
        return SaveOutcome.Stored(metadata, probe)
    }

    /** Re-run the remote probe for an existing credential. */
    suspend fun revalidate(id: String): ValidationResult? {
        val meta = store.getMetadata(id) ?: return null
        val secret = store.readSecret(id) ?: return null

        val result = when (meta.kind) {
            CredentialKind.GITHUB_FINE_GRAINED_PAT ->
                gitHubProbe.probe(secret, meta.repoId.orEmpty())
            CredentialKind.CLOUDFLARE_API_TOKEN ->
                cloudflareProbe.probe(secret)
        }

        val now = System.currentTimeMillis()
        val updated = when (result) {
            is ValidationResult.Valid -> meta.copy(
                status = CredentialStatus.ACTIVE,
                probeStatus = result.probeStatus,
                lastValidatedEpochMs = now
            )
            else -> meta.copy(
                status = CredentialStatus.INVALID,
                probeStatus = ProbeStatus.FAILED,
                lastValidatedEpochMs = now
            )
        }
        store.updateMetadata(updated)
        return result
    }

    /** Owner accepts the RIR-006 read-only probe gap, unblocking transfers. */
    suspend fun acceptRir006(id: String): CredentialMetadata? =
        store.acceptRir006Gap(id)

    /**
     * RIR-011: revoke locally. Deletes the encrypted secret and marks the
     * record REVOKED_LOCAL. Does NOT revoke the token at the provider.
     */
    suspend fun revokeLocal(id: String): CredentialMetadata? =
        store.revokeLocal(id)

    /** Delete a credential record entirely. */
    suspend fun delete(id: String): Boolean = store.delete(id)

    sealed class SaveOutcome {
        data class Stored(
            val metadata: CredentialMetadata,
            val validation: ValidationResult
        ) : SaveOutcome()
        data class Rejected(val validation: ValidationResult) : SaveOutcome()
    }
}