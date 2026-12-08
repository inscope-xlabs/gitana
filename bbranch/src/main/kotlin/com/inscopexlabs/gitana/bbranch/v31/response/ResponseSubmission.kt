package com.inscopexlabs.gitana.bbranch.v31.response

/**
 * The record of the submission of a response.
 *
 * A submission is immutable: it is identified by the exact commit that carries it, and
 * it is never changed. A correction or a retry is a new revision of the response, and it
 * names the submission that it replaces, so that the earlier submission and its result
 * stay auditable (section 5.1 of the addendum).
 *
 * @property taskId the task that the response belongs to.
 * @property responseId the identifier of the response.
 * @property revision the revision of the response, starting at one.
 * @property supersedesCommitSha the submission that this revision replaces.
 * @property commitSha the exact commit that carries the response.
 * @property contractSha the digest of the contract that the response was issued against.
 * @property dossierManifestSha the digest of the manifest of the frozen dossier.
 * @property issueBaseSha the revision that the response branch was created from.
 * @property transport the delivery mode that the response used.
 * @property agentVerified whether the identity of the agent was proven by the host.
 * @property submittedAt when the response was submitted.
 */
data class ResponseSubmission(
    val taskId: String,
    val responseId: String,
    val revision: Int,
    val supersedesCommitSha: String?,
    val commitSha: String,
    val contractSha: String,
    val dossierManifestSha: String,
    val issueBaseSha: String,
    val transport: String,
    val agentVerified: Boolean,
    val submittedAt: String,
) {

    /** Reports whether this submission replaces an earlier one. */
    val isCorrection: Boolean get() = supersedesCommitSha != null
}
