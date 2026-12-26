package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.ProbeStatus

/**
 * Port for independent real-token read-only PAT verification (`Issue 5`, `RIR-006`, `D-RORG-10`).
 *
 * Production builds MUST ship [FailClosedPatReadOnlyVerifier] until the real-token
 * non-mutating write probe and repo-scope checks are executed against a test repository
 * and accepted by the owner. Fake/passing verifiers belong strictly in test sources.
 */
interface PatReadOnlyVerifier {
    suspend fun verify(patValue: String, canonicalRepoId: String): PatVerificationResult
}

sealed class PatVerificationResult {
    data class Verified(val detail: String = "Read-only scope verified.") : PatVerificationResult()
    data class FailedWriteCapable(val reason: String) : PatVerificationResult()
    data class AmbiguousRefused(val reason: String) : PatVerificationResult()

    fun toProbeStatus(): ProbeStatus = when (this) {
        is Verified -> ProbeStatus.PASSED
        is FailedWriteCapable -> ProbeStatus.FAILED_WRITE_CAPABLE
        is AmbiguousRefused -> ProbeStatus.AMBIGUOUS_REFUSED
    }
}

/**
 * Default production verifier — ALWAYS refuses fail-closed so `rir006ProbesVerified`
 * never becomes `true` until real-token probes are implemented and accepted (`RIR-006`).
 */
class FailClosedPatReadOnlyVerifier : PatReadOnlyVerifier {
    override suspend fun verify(patValue: String, canonicalRepoId: String): PatVerificationResult =
        PatVerificationResult.AmbiguousRefused(
            "Real-token read-only verification is disabled fail-closed until RIR-006 closes.",
        )
}
