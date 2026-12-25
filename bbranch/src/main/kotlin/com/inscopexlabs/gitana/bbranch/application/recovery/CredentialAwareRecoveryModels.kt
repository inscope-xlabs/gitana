package com.inscopexlabs.gitana.bbranch.application.recovery

import com.inscopexlabs.gitana.bbranch.model.RepositoryRef

/**
 * Credential readiness outcome evaluated before resuming authenticated operations (P4.2, CRD-1..3).
 */
enum class CredentialRecoveryState {
    /** Active token is loaded and verified for read/write access on target repository(ies). */
    READY,

    /** No active token is available (neither saved nor supplied in memory). */
    NO_TOKEN,

    /** Saved encrypted token exists but could not be decrypted or read from Keystore storage. */
    TOKEN_UNREADABLE,

    /** Provider rejected the active token (HTTP 401); preserved until replaced or removed. */
    TOKEN_REJECTED,

    /** Active token was accepted by GitHub but lacks read/write access to this task's repository. */
    MISSING_REPOSITORY_ACCESS,

    /** Provider could not be reached to check access; credential is NOT marked rejected. */
    OFFLINE,
}

/**
 * Record of a task whose authenticated operations stayed parked rather than running (CRD-2, CRD-3).
 */
data class ParkedTaskReport(
    val taskId: String,
    val repository: RepositoryRef?,
    val state: CredentialRecoveryState,
    val parkedOperationIds: List<String>,
    val attentionCode: String,
    val detail: String,
)

/**
 * Summary of a credential-aware recovery/resume attempt across eligible tasks (P4.2, CRD-1..3).
 */
data class CredentialResumeReport(
    val credentialState: CredentialRecoveryState,
    val parkedTasks: List<ParkedTaskReport>,
    val resumedRun: RecoveryRunReport?,
    val resumedTaskIds: List<String>,
)
