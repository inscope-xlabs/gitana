package com.inscopexlabs.gitana.bbranch.v31.credential

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseEvent
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseLifecycle
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState

/**
 * Audit outcome when a response credential is revoked mid-execution (`A24`, section 11.3).
 */
data class CredentialRevocationResult(
    val grant: ResponseGrant,
    val revocationRecordId: String,
    val lifecycleEvent: ResponseEvent,
    val stateRecordId: String,
)

/**
 * Registry holding live and revoked [ResponseGrant] credentials with non-secret audit logging in
 * [TrustedRecordStore] (`A24`, retention category `CREDENTIAL_AUDIT_RECORDS`).
 *
 * No secret material is ever stored in the audit log; active secret material is purged/invalidated
 * immediately on revocation.
 */
class CredentialRevocationRegistry(private val store: TrustedRecordStore) {

    private val grants = linkedMapOf<String, ResponseGrant>()

    /** Registers a newly issued grant and appends a non-secret grant issuance audit record. */
    fun register(grant: ResponseGrant): String {
        grants[grant.credentialId] = grant
        val stored = store.append(
            ISSUED_KIND,
            jsonObject(
                "credential_id" to JsonValue.Text(grant.credentialId),
                "agent_id" to JsonValue.Text(grant.agentId),
                "assignment_id" to JsonValue.Text(grant.assignmentId),
                "repository" to JsonValue.Text(grant.repository),
                "branch" to JsonValue.Text(grant.branch),
                "issued_at" to JsonValue.Text(grant.issuedAt),
                "expires_at" to JsonValue.Text(grant.expiresAt),
            ),
            grant.issuedAt,
        )
        return stored.id
    }

    /** Returns the current grant state for [credentialId], or null if unknown. */
    fun grantOf(credentialId: String): ResponseGrant? = grants[credentialId]

    /**
     * Revokes [credentialId], transitions the response to [ResponseState.REVOKED], and records both
     * events in [store].
     */
    fun revoke(
        credentialId: String,
        responseId: String,
        fromState: ResponseState,
        actor: String,
        at: String,
        reason: String,
    ): Result<CredentialRevocationResult> {
        val existing = grants[credentialId]
            ?: return Result.failure(IllegalArgumentException("Unknown credential $credentialId."))
        if (reason.isBlank()) {
            return Result.failure(IllegalArgumentException("Revocation requires a reason."))
        }
        val move = ResponseLifecycle.move(
            responseId = responseId,
            from = fromState,
            to = ResponseState.REVOKED,
            actor = actor,
            at = at,
            note = reason,
        )
        if (move.isFailure) {
            return Result.failure(move.exceptionOrNull()!!)
        }
        val revokedGrant = existing.copy(revoked = true)
        grants[credentialId] = revokedGrant

        val revocationRecord = store.append(
            REVOKED_KIND,
            jsonObject(
                "credential_id" to JsonValue.Text(credentialId),
                "response_id" to JsonValue.Text(responseId),
                "agent_id" to JsonValue.Text(existing.agentId),
                "actor" to JsonValue.Text(actor),
                "reason" to JsonValue.Text(reason),
                "revoked_at" to JsonValue.Text(at),
            ),
            at,
        )
        val event = move.getOrThrow()
        val stateRecord = store.append(
            RESPONSE_STATE_KIND,
            jsonObject(
                "response_id" to JsonValue.Text(event.responseId),
                "from" to JsonValue.Text(event.from.name),
                "to" to JsonValue.Text(event.to.name),
                "actor" to JsonValue.Text(event.actor),
                "at" to JsonValue.Text(event.at),
                "note" to (event.note?.let { JsonValue.Text(it) } ?: JsonValue.Null),
            ),
            at,
        )
        return Result.success(
            CredentialRevocationResult(
                grant = revokedGrant,
                revocationRecordId = revocationRecord.id,
                lifecycleEvent = event,
                stateRecordId = stateRecord.id,
            ),
        )
    }

    /** Evaluates [request] against the stored grant using [BrokerPolicy.decide]. */
    fun checkWrite(credentialId: String, request: WriteRequest, now: String): BrokerDecision {
        val grant = grants[credentialId]
            ?: return BrokerDecision.refuse("The credential is unknown to the registry.")
        return BrokerPolicy.decide(grant, request, now)
    }

    companion object {
        const val ISSUED_KIND: String = "credential-issued"
        const val REVOKED_KIND: String = "credential-revoked"
        const val RESPONSE_STATE_KIND: String = "response-state"
    }
}
