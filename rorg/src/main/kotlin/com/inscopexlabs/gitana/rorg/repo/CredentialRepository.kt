package com.inscopexlabs.gitana.rorg.repo

import com.inscopexlabs.gitana.rorg.model.CanonicalRepoId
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
import com.inscopexlabs.gitana.rorg.validator.PatFormatValidator
import com.inscopexlabs.gitana.rorg.validator.GitHubPatReadOnlyVerifier
import com.inscopexlabs.gitana.rorg.validator.PatReadOnlyVerifier
import com.inscopexlabs.gitana.rorg.validator.PatVerificationResult
import java.util.UUID

/**
 * Orchestrates validation, selection, rotation, revocation, and encrypted
 * persistence for the RORG Phase 2 Credential Vault.
 *
 * Single entry point for UI / ViewModel and future provisioning callers.
 * Enforces:
 *  - Fine-grained PATs only (`D-RORG-02`)
 *  - Immutable canonical repository bindings (`github:<owner>/<repo>`)
 *  - Non-destructive credential rotation (preserves old record metadata)
 *  - Strict fail-closed `RIR-006` transfer gate (`D-RORG-10`)
 *  - Unambiguous credential selection per repo (`P1.3` §5.3)
 *  - Local-only Cloudflare revoke semantics (`RIR-011`)
 */
class CredentialRepository(
    private val store: CredentialStore,
    private val gitHubProbe: GitHubRemoteProbe = GitHubRemoteProbe(),
    private val cloudflareProbe: CloudflareRemoteProbe = CloudflareRemoteProbe(),
    private val patReadOnlyVerifier: PatReadOnlyVerifier = GitHubPatReadOnlyVerifier(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun list(): List<CredentialMetadata> = store.listMetadata()

    suspend fun listByKind(kind: CredentialKind): List<CredentialMetadata> =
        store.listMetadata().filter { it.kind == kind }

    suspend fun listForRepo(repoId: String): List<CredentialMetadata> {
        val canonical = CanonicalRepoId.parse(repoId) ?: return emptyList()
        return store.listMetadata().filter {
            it.kind == CredentialKind.GITHUB_FINE_GRAINED_PAT &&
                it.canonicalRepoId == canonical.value
        }
    }

    suspend fun listActiveForRepo(
        repoId: String,
        nowEpochMs: Long = clock(),
    ): List<CredentialMetadata> = listForRepo(repoId).filter { it.isUsable(nowEpochMs) }

    /**
     * Resolve a credential for [repoId] following P1.3 §5.3 rules:
     * - Explicit [explicitCredentialId]: must exist, match [repoId], and be usable.
     * - Implicit inheritance (null ID): succeeds only when exactly one usable
     *   credential matches [repoId]; 2+ matches return [CredentialSelectionResult.Ambiguous].
     */
    suspend fun selectForRepo(
        repoId: String,
        explicitCredentialId: String? = null,
        nowEpochMs: Long = clock(),
    ): CredentialSelectionResult {
        val canonical = CanonicalRepoId.parse(repoId)
            ?: return CredentialSelectionResult.NoneFound(repoId)

        if (explicitCredentialId != null) {
            val meta = store.getMetadata(explicitCredentialId)
                ?: return CredentialSelectionResult.NoneFound(canonical.value)
            if (meta.kind != CredentialKind.GITHUB_FINE_GRAINED_PAT ||
                meta.canonicalRepoId != canonical.value
            ) {
                return CredentialSelectionResult.RepoMismatch(
                    requestedRepoId = canonical.value,
                    credentialRepoId = meta.canonicalRepoId,
                )
            }
            return if (meta.isUsable(nowEpochMs)) {
                CredentialSelectionResult.Selected(meta)
            } else {
                CredentialSelectionResult.NotActive(meta)
            }
        }

        val candidates = listActiveForRepo(canonical.value, nowEpochMs)
        return when (candidates.size) {
            0 -> CredentialSelectionResult.NoneFound(canonical.value)
            1 -> CredentialSelectionResult.Selected(candidates.first())
            else -> CredentialSelectionResult.Ambiguous(canonical.value, candidates)
        }
    }

    /** Return the current fail-closed transfer gate status (`D-RORG-10`, `RIR-006`). */
    suspend fun transferGateDecision(
        id: String,
        nowEpochMs: Long = clock(),
    ): TransferGateDecision? = store.getMetadata(id)?.transferGateDecision(nowEpochMs)

    /**
     * Save a GitHub fine-grained PAT bound to a canonical repository.
     *
     * Runs offline format checks, then Stages 2–3 remote checks. On success
     * the credential is stored with `probeStatus = PARTIAL`,
     * `rir006Accepted = false`, and `rir006ProbesVerified = false` so transfers
     * stay fail-closed until `RIR-006` closes.
     */
    suspend fun saveGitHubPat(
        rawToken: String,
        repoId: String,
        label: String = repoId,
        expiresAtEpochMs: Long? = null,
    ): SaveOutcome {
        val format = PatFormatValidator.validateGitHubPat(rawToken)
        if (format !is ValidationResult.Valid) {
            return SaveOutcome.Rejected(format)
        }
        val canonical = CanonicalRepoId.parse(repoId)
            ?: return SaveOutcome.Rejected(
                ValidationResult.FormatError(FormatErrorReason.REPO_ID_MALFORMED),
            )
        val labelCheck = PatFormatValidator.validateDisplayName(label)
        if (labelCheck !is ValidationResult.Valid) {
            return SaveOutcome.Rejected(labelCheck)
        }

        val probe = gitHubProbe.probe(rawToken, canonical.slug)
        val now = clock()
        val id = newCredentialId()
        val displayLabel = label.trim().ifEmpty { canonical.slug }

        val metadata = buildGitHubMetadata(
            id = id,
            canonical = canonical,
            label = displayLabel,
            probe = probe,
            nowEpochMs = now,
            userExpiryEpochMs = expiresAtEpochMs,
        )

        store.save(metadata, rawToken.trim())
        return SaveOutcome.Stored(metadata, probe)
    }

    /** Save a scoped Cloudflare API token (`D-RORG-06`). */
    suspend fun saveCloudflareToken(
        rawToken: String,
        label: String = "Cloudflare API token",
        expiresAtEpochMs: Long? = null,
    ): SaveOutcome {
        val format = PatFormatValidator.validateCloudflareToken(rawToken)
        if (format !is ValidationResult.Valid) {
            return SaveOutcome.Rejected(format)
        }
        val labelCheck = PatFormatValidator.validateDisplayName(label)
        if (labelCheck !is ValidationResult.Valid) {
            return SaveOutcome.Rejected(labelCheck)
        }

        val probe = cloudflareProbe.probe(rawToken)
        val now = clock()
        val id = newCredentialId()
        val displayLabel = label.trim().ifEmpty { "Cloudflare API token" }

        val metadata = buildCloudflareMetadata(
            id = id,
            label = displayLabel,
            probe = probe,
            nowEpochMs = now,
            userExpiryEpochMs = expiresAtEpochMs,
        )

        store.save(metadata, rawToken.trim())
        return SaveOutcome.Stored(metadata, probe)
    }

    /**
     * Rotate an existing GitHub PAT without losing the old record.
     *
     * If the new token fails format or remote validation, the existing record
     * remains untouched and active. Only when validation passes do we persist
     * the successor record and mark the old record `REPLACED` (`replacedById`).
     */
    suspend fun replaceGitHubPat(
        existingId: String,
        newRawToken: String,
        label: String? = null,
        expiresAtEpochMs: Long? = null,
    ): ReplaceOutcome {
        val existing = store.getMetadata(existingId)
            ?: return ReplaceOutcome.NotFound
        if (existing.kind != CredentialKind.GITHUB_FINE_GRAINED_PAT) {
            return ReplaceOutcome.ValidationFailed(
                ValidationResult.FormatError(FormatErrorReason.REPO_MISMATCH_IMMUTABLE),
            )
        }
        val canonical = CanonicalRepoId.parse(existing.canonicalRepoId ?: existing.repoId)
            ?: return ReplaceOutcome.ValidationFailed(
                ValidationResult.FormatError(FormatErrorReason.REPO_ID_MALFORMED),
            )
        val format = PatFormatValidator.validateGitHubPat(newRawToken)
        if (format !is ValidationResult.Valid) {
            return ReplaceOutcome.ValidationFailed(format)
        }
        val displayLabel = (label ?: existing.label).trim().ifEmpty { canonical.slug }
        val labelCheck = PatFormatValidator.validateDisplayName(displayLabel)
        if (labelCheck !is ValidationResult.Valid) {
            return ReplaceOutcome.ValidationFailed(labelCheck)
        }

        val probe = gitHubProbe.probe(newRawToken, canonical.slug)
        if (probe !is ValidationResult.Valid) {
            return ReplaceOutcome.ValidationFailed(probe)
        }

        val now = clock()
        val successor = buildGitHubMetadata(
            id = newCredentialId(),
            canonical = canonical,
            label = displayLabel,
            probe = probe,
            nowEpochMs = now,
            userExpiryEpochMs = expiresAtEpochMs,
            replacesId = existing.id,
        )
        val replaced = store.replace(existing.id, successor, newRawToken.trim())
            ?: return ReplaceOutcome.NotFound
        return ReplaceOutcome.Replaced(
            oldMetadata = replaced.first,
            newMetadata = replaced.second,
            validation = probe,
        )
    }

    /**
     * Rotate an existing Cloudflare API token while keeping the old record's
     * metadata history. Leaves the old token untouched if validation fails.
     */
    suspend fun replaceCloudflareToken(
        existingId: String,
        newRawToken: String,
        label: String? = null,
        expiresAtEpochMs: Long? = null,
    ): ReplaceOutcome {
        val existing = store.getMetadata(existingId)
            ?: return ReplaceOutcome.NotFound
        if (existing.kind != CredentialKind.CLOUDFLARE_API_TOKEN) {
            return ReplaceOutcome.ValidationFailed(
                ValidationResult.FormatError(FormatErrorReason.REPO_MISMATCH_IMMUTABLE),
            )
        }
        val format = PatFormatValidator.validateCloudflareToken(newRawToken)
        if (format !is ValidationResult.Valid) {
            return ReplaceOutcome.ValidationFailed(format)
        }
        val displayLabel = (label ?: existing.label).trim().ifEmpty { "Cloudflare API token" }
        val labelCheck = PatFormatValidator.validateDisplayName(displayLabel)
        if (labelCheck !is ValidationResult.Valid) {
            return ReplaceOutcome.ValidationFailed(labelCheck)
        }

        val probe = cloudflareProbe.probe(newRawToken)
        if (probe !is ValidationResult.Valid) {
            return ReplaceOutcome.ValidationFailed(probe)
        }

        val now = clock()
        val successor = buildCloudflareMetadata(
            id = newCredentialId(),
            label = displayLabel,
            probe = probe,
            nowEpochMs = now,
            userExpiryEpochMs = expiresAtEpochMs,
            replacesId = existing.id,
        )
        val replaced = store.replace(existing.id, successor, newRawToken.trim())
            ?: return ReplaceOutcome.NotFound
        return ReplaceOutcome.Replaced(
            oldMetadata = replaced.first,
            newMetadata = replaced.second,
            validation = probe,
        )
    }

    /** Re-run the remote probe for an existing non-revoked credential. */
    suspend fun revalidate(id: String): ValidationResult? {
        val meta = store.getMetadata(id) ?: return null
        if (meta.status == CredentialStatus.REVOKED_LOCAL ||
            meta.status == CredentialStatus.REVOKED_UPSTREAM ||
            meta.status == CredentialStatus.REPLACED
        ) {
            return null
        }
        val secret = store.readSecret(id) ?: return null

        val result = when (meta.kind) {
            CredentialKind.GITHUB_FINE_GRAINED_PAT -> {
                val targetRepo = CanonicalRepoId.parse(meta.canonicalRepoId ?: meta.repoId)?.slug
                    ?: return ValidationResult.FormatError(FormatErrorReason.REPO_ID_MALFORMED)
                gitHubProbe.probe(secret, targetRepo)
            }
            CredentialKind.CLOUDFLARE_API_TOKEN ->
                cloudflareProbe.probe(secret)
        }

        // A failed check that says nothing about the token leaves the record as it was.
        if (result is ValidationResult.RemoteError && result.isTransient()) return result

        val now = clock()
        val updated = when (result) {
            is ValidationResult.Valid -> meta.copy(
                status = computeActiveOrExpiring(result.expiresAtEpochMs ?: meta.expiresAtEpochMs, now),
                // A reachability check must not downgrade a completed read-only check.
                probeStatus = if (meta.rir006ProbesVerified) meta.probeStatus else result.probeStatus,
                lastValidatedEpochMs = now,
                githubAccountLogin = result.githubAccountLogin ?: meta.githubAccountLogin,
                expiresAtEpochMs = result.expiresAtEpochMs ?: meta.expiresAtEpochMs,
                permissionScope = result.detectedScopes.ifEmpty { meta.permissionScope },
            )
            else -> meta.copy(
                status = CredentialStatus.INVALID,
                probeStatus = ProbeStatus.FAILED,
                rir006ProbesVerified = false,
                lastValidatedEpochMs = now,
            )
        }
        store.updateMetadata(updated)
        return result
    }

    private fun ValidationResult.RemoteError.isTransient(): Boolean =
        kind == RemoteErrorKind.NETWORK ||
            kind == RemoteErrorKind.RATE_LIMITED ||
            (httpCode ?: 0) >= 500

    /**
     * Record owner attestation of the `RIR-006` read-only probe gap.
     * Note: `rir006ProbesVerified` stays `false` until real-token write probes
     * and repo-scope tests are verified, keeping transfer fail-closed (`D-RORG-10`).
     */
    suspend fun acceptRir006(id: String): CredentialMetadata? =
        store.acceptRir006Gap(id)

    /**
     * Runs the configured [PatReadOnlyVerifier] against a stored GitHub fine-grained PAT (`Issue 5`).
     *
     * Sets `rir006ProbesVerified = true` strictly when [patReadOnlyVerifier] returns
     * [PatVerificationResult.Verified]. The default is [GitHubPatReadOnlyVerifier].
     */
    suspend fun verifyReadOnlyScope(id: String): PatVerificationResult? {
        val meta = store.getMetadata(id) ?: return null
        if (meta.kind != CredentialKind.GITHUB_FINE_GRAINED_PAT) return null
        if (!meta.isUsable(clock())) return null
        val canonicalRepoId = meta.canonicalRepoId ?: return null
        val secret = store.readSecret(id) ?: return null

        val result = patReadOnlyVerifier.verify(secret, canonicalRepoId)
        val verified = result is PatVerificationResult.Verified
        val updated = meta.copy(
            probeStatus = result.toProbeStatus(),
            rir006ProbesVerified = verified,
            lastValidatedEpochMs = clock(),
        )
        store.updateMetadata(updated)
        return result
    }

    /**
     * `RIR-011`: revoke locally. Deletes the encrypted secret and marks the
     * record `REVOKED_LOCAL`. Does NOT revoke the token at the provider.
     */
    suspend fun revokeLocal(id: String): CredentialMetadata? =
        store.revokeLocal(id)

    /** Delete a credential record and its encrypted secret entirely. */
    suspend fun delete(id: String): Boolean = store.delete(id)

    private fun buildGitHubMetadata(
        id: String,
        canonical: CanonicalRepoId,
        label: String,
        probe: ValidationResult,
        nowEpochMs: Long,
        userExpiryEpochMs: Long?,
        replacesId: String? = null,
    ): CredentialMetadata = when (probe) {
        is ValidationResult.Valid -> {
            val resolvedExpiry = probe.expiresAtEpochMs ?: userExpiryEpochMs
            CredentialMetadata(
                id = id,
                kind = CredentialKind.GITHUB_FINE_GRAINED_PAT,
                label = label,
                repoId = canonical.slug,
                canonicalRepoId = canonical.value,
                status = computeActiveOrExpiring(resolvedExpiry, nowEpochMs),
                probeStatus = probe.probeStatus, // PARTIAL per RIR-006
                rir006Accepted = false,
                rir006ProbesVerified = false,
                createdAtEpochMs = nowEpochMs,
                lastValidatedEpochMs = nowEpochMs,
                githubAccountLogin = probe.githubAccountLogin,
                permissionScope = probe.detectedScopes.ifEmpty {
                    listOf(CredentialMetadata.SCOPE_CONTENTS_READ)
                },
                expiresAtEpochMs = resolvedExpiry,
                replacesId = replacesId,
            )
        }
        else -> CredentialMetadata(
            id = id,
            kind = CredentialKind.GITHUB_FINE_GRAINED_PAT,
            label = label,
            repoId = canonical.slug,
            canonicalRepoId = canonical.value,
            status = CredentialStatus.INVALID,
            probeStatus = ProbeStatus.FAILED,
            rir006Accepted = false,
            rir006ProbesVerified = false,
            createdAtEpochMs = nowEpochMs,
            lastValidatedEpochMs = nowEpochMs,
            expiresAtEpochMs = userExpiryEpochMs,
            replacesId = replacesId,
        )
    }

    private fun buildCloudflareMetadata(
        id: String,
        label: String,
        probe: ValidationResult,
        nowEpochMs: Long,
        userExpiryEpochMs: Long?,
        replacesId: String? = null,
    ): CredentialMetadata = when (probe) {
        is ValidationResult.Valid -> {
            val resolvedExpiry = probe.expiresAtEpochMs ?: userExpiryEpochMs
            CredentialMetadata(
                id = id,
                kind = CredentialKind.CLOUDFLARE_API_TOKEN,
                label = label,
                status = computeActiveOrExpiring(resolvedExpiry, nowEpochMs),
                probeStatus = probe.probeStatus, // PASSED
                rir006Accepted = true,
                rir006ProbesVerified = false,
                createdAtEpochMs = nowEpochMs,
                lastValidatedEpochMs = nowEpochMs,
                expiresAtEpochMs = resolvedExpiry,
                replacesId = replacesId,
            )
        }
        else -> CredentialMetadata(
            id = id,
            kind = CredentialKind.CLOUDFLARE_API_TOKEN,
            label = label,
            status = CredentialStatus.INVALID,
            probeStatus = ProbeStatus.FAILED,
            rir006Accepted = true,
            rir006ProbesVerified = false,
            createdAtEpochMs = nowEpochMs,
            lastValidatedEpochMs = nowEpochMs,
            expiresAtEpochMs = userExpiryEpochMs,
            replacesId = replacesId,
        )
    }

    private fun computeActiveOrExpiring(
        expiresAtEpochMs: Long?,
        nowEpochMs: Long,
    ): CredentialStatus {
        val expiry = expiresAtEpochMs ?: return CredentialStatus.ACTIVE
        return when {
            nowEpochMs >= expiry -> CredentialStatus.EXPIRED
            expiry - nowEpochMs <= CredentialMetadata.EXPIRING_SOON_WINDOW_MS ->
                CredentialStatus.EXPIRING_SOON
            else -> CredentialStatus.ACTIVE
        }
    }

    private fun newCredentialId(): String = "cred_${UUID.randomUUID()}"

    sealed class SaveOutcome {
        data class Stored(
            val metadata: CredentialMetadata,
            val validation: ValidationResult,
        ) : SaveOutcome()
        data class Rejected(val validation: ValidationResult) : SaveOutcome()
    }

    sealed class ReplaceOutcome {
        data class Replaced(
            val oldMetadata: CredentialMetadata,
            val newMetadata: CredentialMetadata,
            val validation: ValidationResult,
        ) : ReplaceOutcome()
        data class ValidationFailed(val validation: ValidationResult) : ReplaceOutcome()
        data object NotFound : ReplaceOutcome()
    }
}
