package com.inscopexlabs.gitana.bbranch.v31.response

/**
 * The states of a response.
 *
 * The states are the ones of section 11.2 of the addendum. A response that is submitted
 * is never changed again: a correction is a new revision or a new response.
 */
enum class ResponseState {
    /** The response is issued and the agent may work on it. */
    ISSUED,

    /** The agent is working on the response. */
    IN_PROGRESS,

    /** The agent has submitted the response. */
    SUBMITTED,

    /** The response has passed the gate of the response. */
    VALIDATED,

    /** The response has been refused by the gate of the response. */
    REJECTED,

    /** An authenticated operator has signed the response off. */
    SIGNED_OFF,

    /** The response waits for the transfer. */
    QUEUED,

    /** The accepted work of the response is in the accepted work of the task. */
    TRANSFERRED,

    /** The transfer of the response met a conflict. */
    CONFLICT,

    /** The credential of the response has expired. */
    EXPIRED,

    /** The credential of the response has been revoked. */
    REVOKED,

    /** The response failed. */
    FAILED,

    /** A newer response replaced this one. */
    SUPERSEDED,

    /** The response was called off. */
    CANCELLED,

    /** The response was archived. */
    ARCHIVED,
}

/**
 * The record of the issuance of a response.
 *
 * The record is written by the trusted Execution Manager and it is the fact that every
 * later check refers to: the branch that the response may write to, the roots that it may
 * write in, the revision that it was based on, and the identity and the lifetime of the
 * credential that carries it (section 4.2 of the addendum).
 *
 * @property taskId the task that the response belongs to.
 * @property responseId the identifier of the response.
 * @property agentId the agent that works on the response.
 * @property assignmentId the assignment that the response carries out.
 * @property contractSha the digest of the contract of the task.
 * @property dossierManifestSha the digest of the manifest of the dossier.
 * @property taskIssueHeadSha the head of the task branch at the moment of the issuance.
 * @property issueBaseSha the revision that the response branch is created from.
 * @property permittedBranch the only branch that the credential may update.
 * @property permittedWriteRoots the only roots that the credential may write in.
 * @property credentialId the identifier of the credential.
 * @property issuedAt when the response was issued.
 * @property credentialExpiresAt when the credential of the response expires.
 * @property expectedDeliveryMode the delivery mode that the response is expected to use.
 */
data class ResponseIssuance(
    val taskId: String,
    val responseId: String,
    val agentId: String,
    val assignmentId: String,
    val contractSha: String,
    val dossierManifestSha: String,
    val taskIssueHeadSha: String,
    val issueBaseSha: String,
    val permittedBranch: String,
    val permittedWriteRoots: List<String>,
    val credentialId: String,
    val issuedAt: String,
    val credentialExpiresAt: String,
    val expectedDeliveryMode: String,
)

/**
 * One event of the lifecycle of a response.
 *
 * Every transition has an actor, a moment and a note, and the event is never changed.
 *
 * @property responseId the response that moved.
 * @property from the state that the response left.
 * @property to the state that the response entered.
 * @property actor who moved the response.
 * @property at when the response moved.
 * @property note why the response moved.
 */
data class ResponseEvent(
    val responseId: String,
    val from: ResponseState,
    val to: ResponseState,
    val actor: String,
    val at: String,
    val note: String?,
)

/**
 * The lifecycle of a response.
 *
 * The lifecycle is the state machine of section 11.2 of the addendum. A transition that
 * the machine does not allow is refused, and the refusal names the move that was asked
 * for.
 */
object ResponseLifecycle {

    /** The moves that the machine allows. */
    private val ALLOWED: Map<ResponseState, Set<ResponseState>> = mapOf(
        ResponseState.ISSUED to setOf(ResponseState.IN_PROGRESS, ResponseState.EXPIRED, ResponseState.REVOKED, ResponseState.CANCELLED, ResponseState.FAILED),
        ResponseState.IN_PROGRESS to setOf(ResponseState.SUBMITTED, ResponseState.EXPIRED, ResponseState.REVOKED, ResponseState.CANCELLED, ResponseState.FAILED),
        ResponseState.SUBMITTED to setOf(ResponseState.VALIDATED, ResponseState.REJECTED, ResponseState.EXPIRED, ResponseState.REVOKED),
        ResponseState.VALIDATED to setOf(ResponseState.SIGNED_OFF, ResponseState.REJECTED, ResponseState.SUPERSEDED),
        ResponseState.REJECTED to setOf(ResponseState.ARCHIVED, ResponseState.SUPERSEDED),
        ResponseState.SIGNED_OFF to setOf(ResponseState.QUEUED, ResponseState.CONFLICT, ResponseState.REJECTED),
        ResponseState.QUEUED to setOf(ResponseState.TRANSFERRED, ResponseState.CONFLICT, ResponseState.FAILED),
        ResponseState.TRANSFERRED to setOf(ResponseState.ARCHIVED),
        ResponseState.CONFLICT to setOf(ResponseState.REJECTED, ResponseState.QUEUED, ResponseState.ARCHIVED),
        ResponseState.EXPIRED to setOf(ResponseState.ARCHIVED),
        ResponseState.REVOKED to setOf(ResponseState.ARCHIVED),
        ResponseState.FAILED to setOf(ResponseState.ARCHIVED),
        ResponseState.SUPERSEDED to setOf(ResponseState.ARCHIVED),
        ResponseState.CANCELLED to setOf(ResponseState.ARCHIVED),
        ResponseState.ARCHIVED to emptySet(),
    )

    /**
     * Reports whether a move is allowed.
     *
     * @param from the state that the response leaves.
     * @param to the state that the response enters.
     */
    fun mayMove(from: ResponseState, to: ResponseState): Boolean =
        ALLOWED[from]?.contains(to) == true

    /**
     * Records a move of a response.
     *
     * @return the event of the move, or the reason why the move was refused.
     */
    fun move(
        responseId: String,
        from: ResponseState,
        to: ResponseState,
        actor: String,
        at: String,
        note: String? = null,
    ): Result<ResponseEvent> {
        if (actor.isBlank()) {
            return Result.failure(IllegalArgumentException("A transition needs an authorised actor."))
        }
        if (at.isBlank()) {
            return Result.failure(IllegalArgumentException("A transition needs a moment."))
        }
        if (!mayMove(from, to)) {
            return Result.failure(IllegalArgumentException("The move from " + from + " to " + to + " is not allowed."))
        }
        return Result.success(ResponseEvent(responseId, from, to, actor, at, note))
    }
}
