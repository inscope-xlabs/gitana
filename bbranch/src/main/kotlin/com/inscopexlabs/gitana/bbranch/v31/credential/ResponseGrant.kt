package com.inscopexlabs.gitana.bbranch.v31.credential

/**
 * The authorisation grant of one response.
 *
 * The grant is what an identity carries when it writes. It names the one branch that the
 * identity may update, the roots that it may write in, the moment until which it is
 * valid, and whether it has been revoked. The grant is the same on the device and in the
 * broker: the device checks it before it writes, and the broker checks it again before
 * it pushes (section 4.3 of the addendum).
 *
 * @property credentialId the identifier of the credential.
 * @property agentId the agent that the credential speaks for.
 * @property assignmentId the assignment that the credential carries out.
 * @property repository the repository in the owner/name form.
 * @property branch the only branch that the credential may update.
 * @property writeRoots the only roots that the credential may write in.
 * @property issuedAt when the credential was issued.
 * @property expiresAt when the credential expires.
 * @property revoked whether the credential has been revoked.
 */
data class ResponseGrant(
    val credentialId: String,
    val agentId: String,
    val assignmentId: String,
    val repository: String,
    val branch: String,
    val writeRoots: List<String>,
    val issuedAt: String,
    val expiresAt: String,
    val revoked: Boolean = false,
) {

    /**
     * Reports whether the credential is usable at the given moment.
     *
     * @param now the moment of the check, as an RFC 3339 timestamp in UTC.
     */
    fun isUsableAt(now: String): Boolean {
        if (revoked) {
            return false
        }
        return now < expiresAt
    }
}
