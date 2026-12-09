package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord

/**
 * The decision of a sign-off.
 */
enum class SignOffDecision {

    /** The response is accepted. */
    ACCEPT,

    /** The response is rejected. */
    REJECT;

    /** The word that the record carries. */
    val wire: String get() = name.lowercase()
}

/**
 * The record of a sign-off.
 *
 * The record is the authorisation of section 6.1 of the addendum. It binds the decision
 * of an operator to the exact commit that carries the response, so that a decision about
 * one response can never be read as a decision about another one. It names the trusted
 * record that proved the identity of the operator and the trusted record that holds the
 * result of the gate, so that the decision rests on facts and not on a name in a trailer.
 *
 * @property taskId the task that the response belongs to.
 * @property responseId the identifier of the response.
 * @property operatorSubject the authenticated subject of the operator.
 * @property decision the decision of the operator.
 * @property timestamp when the operator decided.
 * @property responseCommitSha the exact commit that the decision is about.
 * @property contractSha the digest of the contract of the task.
 * @property dossierManifestSha the digest of the manifest of the frozen dossier.
 * @property validationRecordId the trusted record that holds the result of the gate.
 * @property reason why the operator decided; it is required for a rejection.
 * @property operatorIdentityRecordId the trusted record that proved the operator.
 * @property recordId the identifier of the record in the trusted store.
 */
data class SignOffRecord(
    val taskId: String,
    val responseId: String,
    val operatorSubject: String,
    val decision: SignOffDecision,
    val timestamp: String,
    val responseCommitSha: String,
    val contractSha: String,
    val dossierManifestSha: String,
    val validationRecordId: String,
    val reason: String?,
    val operatorIdentityRecordId: String,
    val recordId: String = "",
) {

    /** The canonical form of the record. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "record_version" to JsonValue.Text("1"),
        "task_id" to JsonValue.Text(taskId),
        "response_id" to JsonValue.Text(responseId),
        "operator_subject" to JsonValue.Text(operatorSubject),
        "decision" to JsonValue.Text(decision.wire),
        "timestamp" to JsonValue.Text(timestamp),
        "response_commit_sha" to JsonValue.Text(responseCommitSha),
        "contract_sha" to JsonValue.Text(contractSha),
        "dossier_manifest_sha" to JsonValue.Text(dossierManifestSha),
        "validation_record_id" to JsonValue.Text(validationRecordId),
        "reason" to (reason?.let { text -> JsonValue.Text(text) } ?: JsonValue.Null),
        "operator_identity_record_id" to JsonValue.Text(operatorIdentityRecordId),
    )

    companion object {

        /** The kind of the record in the trusted store. */
        const val KIND: String = "sign-off"

        /** The kind of the record that proves the identity of an operator. */
        const val IDENTITY_KIND: String = "operator-identity"

        /** Reads a record from its stored form. */
        fun fromJson(value: JsonValue.Obj): SignOffRecord = SignOffRecord(
            taskId = value.string("task_id") ?: "",
            responseId = value.string("response_id") ?: "",
            operatorSubject = value.string("operator_subject") ?: "",
            decision = if (value.string("decision") == SignOffDecision.REJECT.wire) {
                SignOffDecision.REJECT
            } else {
                SignOffDecision.ACCEPT
            },
            timestamp = value.string("timestamp") ?: "",
            responseCommitSha = value.string("response_commit_sha") ?: "",
            contractSha = value.string("contract_sha") ?: "",
            dossierManifestSha = value.string("dossier_manifest_sha") ?: "",
            validationRecordId = value.string("validation_record_id") ?: "",
            reason = value.string("reason"),
            operatorIdentityRecordId = value.string("operator_identity_record_id") ?: "",
        )
    }
}

/**
 * The authority that signs responses off.
 *
 * The authority is the only place where a sign-off is created. It authenticates the
 * operator, checks that the operator may decide, and binds the decision to the exact
 * commit that carries the response. Every refusal is returned as a failure, and nothing
 * is written to the trusted store when the decision may not be taken.
 *
 * @property store the trusted store that keeps the records.
 * @property directory the operators that may decide.
 * @property verifier the verifier of the identity of an operator.
 */
class SignOffAuthority(
    private val store: TrustedRecordStore,
    private val directory: OperatorDirectory,
    private val verifier: OperatorIdentityVerifier,
) {

    /**
     * Signs a response off.
     *
     * @param taskId the task that the response belongs to.
     * @param responseId the identifier of the response.
     * @param responseCommitSha the exact commit that carries the response.
     * @param contractSha the digest of the contract of the task.
     * @param dossierManifestSha the digest of the manifest of the frozen dossier.
     * @param validation the trusted record that holds the result of the gate.
     * @param token the credential of the operator.
     * @param decision the decision of the operator.
     * @param at when the operator decided.
     * @param reason why the operator decided.
     * @return the record of the decision, or the reason why it was refused.
     */
    suspend fun signOff(
        taskId: String,
        responseId: String,
        responseCommitSha: String,
        contractSha: String,
        dossierManifestSha: String,
        validation: ValidationRecord,
        token: String,
        decision: SignOffDecision,
        at: String,
        reason: String? = null,
    ): Result<SignOffRecord> {
        if (taskId.isBlank() || responseId.isBlank() || responseCommitSha.isBlank()) {
            return Result.failure(
                IllegalArgumentException("A sign-off needs the task, the response and the exact response commit."),
            )
        }
        if (at.isBlank()) {
            return Result.failure(IllegalArgumentException("A sign-off needs a moment."))
        }
        if (decision == SignOffDecision.REJECT && (reason == null || reason.isBlank())) {
            return Result.failure(IllegalArgumentException("A rejection needs a reason."))
        }
        val identity = verifier.verify(token).getOrElse { error ->
            return Result.failure(
                IllegalArgumentException("The identity of the operator could not be verified: " + error.message),
            )
        }
        if (!identity.verified) {
            return Result.failure(IllegalArgumentException("The identity of the operator is not verified."))
        }
        val maySignOff = runCatching { directory.maySignOff(identity.subject) }.getOrElse { failure ->
            return Result.failure(
                IllegalArgumentException(
                    "The operator directory could not be read: " +
                        (failure.message ?: failure::class.java.simpleName),
                ),
            )
        }
        if (!maySignOff) {
            return Result.failure(
                IllegalArgumentException("The operator " + identity.subject + " may not sign off for this repository."),
            )
        }
        if (validation.taskId != taskId || validation.responseId != responseId) {
            return Result.failure(
                IllegalArgumentException("The validation record belongs to another task or to another response."),
            )
        }
        if (validation.responseCommitSha != responseCommitSha) {
            return Result.failure(
                IllegalArgumentException("The sign-off does not bind to the exact submitted response."),
            )
        }
        if (validation.contractSha != contractSha || validation.dossierManifestSha != dossierManifestSha) {
            return Result.failure(IllegalArgumentException("The sign-off names another contract or another dossier."))
        }
        if (decision == SignOffDecision.ACCEPT && !validation.accepted) {
            return Result.failure(
                IllegalArgumentException("The response did not pass the gate, so it cannot be signed off as accepted."),
            )
        }
        val identityRecord = store.append(
            SignOffRecord.IDENTITY_KIND,
            jsonObject(
                "subject" to JsonValue.Text(identity.subject),
                "provider" to JsonValue.Text(identity.provider),
                "authenticated_at" to JsonValue.Text(identity.authenticatedAt),
                "assurance" to JsonValue.Text(identity.assurance),
                "task_id" to JsonValue.Text(taskId),
                "response_id" to JsonValue.Text(responseId),
            ),
            at,
        )
        val record = SignOffRecord(
            taskId = taskId,
            responseId = responseId,
            operatorSubject = identity.subject,
            decision = decision,
            timestamp = at,
            responseCommitSha = responseCommitSha,
            contractSha = contractSha,
            dossierManifestSha = dossierManifestSha,
            validationRecordId = validation.recordId,
            reason = reason,
            operatorIdentityRecordId = identityRecord.id,
        )
        val stored = store.append(SignOffRecord.KIND, record.toJson(), at)
        return Result.success(record.copy(recordId = stored.id))
    }
}

/**
 * The reader of the sign-offs of the responses.
 *
 * The reader reads the trusted store, so that the sign-offs that the authority wrote are
 * the sign-offs that the rest of the system sees.
 *
 * @property store the trusted store that keeps the records.
 */
class SignOffStore(private val store: TrustedRecordStore) {

    /** Every sign-off of the response, in the order in which they were written. */
    fun signOffs(responseId: String): List<SignOffRecord> = store.all()
        .filter { record -> record.kind == SignOffRecord.KIND }
        .mapNotNull { record ->
            val payload = record.payload as? JsonValue.Obj ?: return@mapNotNull null
            val signOff = SignOffRecord.fromJson(payload)
            if (signOff.responseId == responseId) signOff.copy(recordId = record.id) else null
        }

    /** The last sign-off of the response, or null when it has none. */
    fun latest(responseId: String): SignOffRecord? = signOffs(responseId).lastOrNull()
}
