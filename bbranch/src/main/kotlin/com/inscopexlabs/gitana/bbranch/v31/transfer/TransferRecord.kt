package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.string

/**
 * The accepted work record of one response.
 *
 * The record is written on the branch of the task, under the accepted work namespace. It
 * is the small trusted ledger that makes the transfer traceable: it names the response,
 * the commit that carries it, the head that the transfer started from, the sign-off and
 * the validation that allowed it, and the paths that it moved.
 *
 * The record holds no report of the agent and no part of the dossier.
 *
 * @property taskId the task that the response belongs to.
 * @property responseId the identifier of the response.
 * @property responseCommitSha the exact commit that carries the response.
 * @property priorTaskHeadSha the head of the task before the transfer.
 * @property signOffRecordId the trusted record of the sign-off.
 * @property validationRecordId the trusted record of the validation.
 * @property operatorSubject the authenticated subject of the operator.
 * @property transferredPaths the paths whose content the transfer moved.
 * @property deletedPaths the paths that the transfer removed.
 * @property transferredAt when the transfer happened.
 */
data class AcceptedWorkRecord(
    val taskId: String,
    val responseId: String,
    val responseCommitSha: String,
    val priorTaskHeadSha: String,
    val signOffRecordId: String,
    val validationRecordId: String,
    val operatorSubject: String,
    val transferredPaths: List<String>,
    val deletedPaths: List<String>,
    val transferredAt: String,
) {

    /** The canonical form of the record. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "record_version" to JsonValue.Text("1"),
        "task_id" to JsonValue.Text(taskId),
        "response_id" to JsonValue.Text(responseId),
        "response_commit_sha" to JsonValue.Text(responseCommitSha),
        "prior_task_head_sha" to JsonValue.Text(priorTaskHeadSha),
        "sign_off_record_id" to JsonValue.Text(signOffRecordId),
        "validation_record_id" to JsonValue.Text(validationRecordId),
        "operator_subject" to JsonValue.Text(operatorSubject),
        "transferred_paths" to jsonArray(transferredPaths.map { path -> JsonValue.Text(path) }),
        "deleted_paths" to jsonArray(deletedPaths.map { path -> JsonValue.Text(path) }),
        "transferred_at" to JsonValue.Text(transferredAt),
    )

    companion object {

        /** Reads a record from its stored form. */
        fun fromJson(value: JsonValue.Obj): AcceptedWorkRecord = AcceptedWorkRecord(
            taskId = value.string("task_id") ?: "",
            responseId = value.string("response_id") ?: "",
            responseCommitSha = value.string("response_commit_sha") ?: "",
            priorTaskHeadSha = value.string("prior_task_head_sha") ?: "",
            signOffRecordId = value.string("sign_off_record_id") ?: "",
            validationRecordId = value.string("validation_record_id") ?: "",
            operatorSubject = value.string("operator_subject") ?: "",
            transferredPaths = value.array("transferred_paths")?.mapNotNull { entry -> entry.asString() } ?: emptyList(),
            deletedPaths = value.array("deleted_paths")?.mapNotNull { entry -> entry.asString() } ?: emptyList(),
            transferredAt = value.string("transferred_at") ?: "",
        )
    }
}

/**
 * One entry of the ledger of the accepted work of a task.
 *
 * @property responseId the identifier of the response.
 * @property responseCommitSha the exact commit that carries the response.
 * @property priorTaskHeadSha the head of the task before the transfer.
 * @property signOffRecordId the trusted record of the sign-off.
 * @property validationRecordId the trusted record of the validation.
 * @property acceptedAt when the response was accepted.
 */
data class LedgerEntry(
    val responseId: String,
    val responseCommitSha: String,
    val priorTaskHeadSha: String,
    val signOffRecordId: String,
    val validationRecordId: String,
    val acceptedAt: String,
)

/**
 * The ledger of the accepted work of a task.
 *
 * The ledger is the index of the transfers that the task accepted, in the order in which
 * they happened. It is rewritten by every transfer, and the chain of the trusted records
 * is what protects its integrity.
 *
 * @property taskId the task that the ledger belongs to.
 * @property entries the accepted transfers, in the order of the acceptance.
 */
data class AcceptedWorkLedger(
    val taskId: String,
    val entries: List<LedgerEntry>,
) {

    /**
     * The ledger with one more entry.
     *
     * @param entry the entry of the transfer that was accepted.
     */
    fun with(entry: LedgerEntry): AcceptedWorkLedger = AcceptedWorkLedger(taskId, entries + entry)

    /** The canonical form of the ledger. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "record_version" to JsonValue.Text("1"),
        "task_id" to JsonValue.Text(taskId),
        "entries" to jsonArray(
            entries.map { entry ->
                jsonObject(
                    "response_id" to JsonValue.Text(entry.responseId),
                    "response_commit_sha" to JsonValue.Text(entry.responseCommitSha),
                    "prior_task_head_sha" to JsonValue.Text(entry.priorTaskHeadSha),
                    "sign_off_record_id" to JsonValue.Text(entry.signOffRecordId),
                    "validation_record_id" to JsonValue.Text(entry.validationRecordId),
                    "accepted_at" to JsonValue.Text(entry.acceptedAt),
                )
            },
        ),
    )

    companion object {

        /** Reads a ledger from its stored form. */
        fun fromJson(value: JsonValue.Obj): AcceptedWorkLedger = AcceptedWorkLedger(
            taskId = value.string("task_id") ?: "",
            entries = value.array("entries")?.mapNotNull { entry ->
                val block = entry as? JsonValue.Obj ?: return@mapNotNull null
                LedgerEntry(
                    responseId = block.string("response_id") ?: "",
                    responseCommitSha = block.string("response_commit_sha") ?: "",
                    priorTaskHeadSha = block.string("prior_task_head_sha") ?: "",
                    signOffRecordId = block.string("sign_off_record_id") ?: "",
                    validationRecordId = block.string("validation_record_id") ?: "",
                    acceptedAt = block.string("accepted_at") ?: "",
                )
            } ?: emptyList(),
        )

        /**
         * Reads a ledger from the bytes that the branch carries.
         *
         * A branch that carries no ledger yet has an empty one, so that the first
         * transfer of a task does not have to treat a missing file as an error.
         */
        fun parse(bytes: ByteArray?): AcceptedWorkLedger {
            if (bytes == null) {
                return AcceptedWorkLedger("", emptyList())
            }
            val document = Json.parse(String(bytes, Charsets.UTF_8))
            val block = document as? JsonValue.Obj ?: return AcceptedWorkLedger("", emptyList())
            return fromJson(block)
        }
    }
}

/**
 * The trusted record of a transfer.
 *
 * The record links the five facts that section 6.2 of the addendum asks for: the commit
 * of the response, the head of the task before the transfer, the head of the task after
 * the transfer, the sign-off and the validation. It lives in the trusted store, so that
 * the integrity of the chain protects it.
 *
 * @property taskId the task that the response belongs to.
 * @property responseId the identifier of the response.
 * @property responseCommitSha the exact commit that carries the response.
 * @property priorTaskHeadSha the head of the task before the transfer.
 * @property resultingTaskHeadSha the head of the task after the transfer.
 * @property signOffRecordId the trusted record of the sign-off.
 * @property validationRecordId the trusted record of the validation.
 * @property operatorSubject the authenticated subject of the operator.
 * @property transferredPaths the paths whose content the transfer moved.
 * @property deletedPaths the paths that the transfer removed.
 * @property excludedPaths the paths that the transfer left out.
 * @property transferredAt when the transfer happened.
 * @property recordId the identifier of the record in the trusted store.
 */
data class TransferRecord(
    val taskId: String,
    val responseId: String,
    val responseCommitSha: String,
    val priorTaskHeadSha: String,
    val resultingTaskHeadSha: String,
    val signOffRecordId: String,
    val validationRecordId: String,
    val operatorSubject: String,
    val transferredPaths: List<String>,
    val deletedPaths: List<String>,
    val excludedPaths: List<String>,
    val transferredAt: String,
    val recordId: String = "",
) {

    /** The canonical form of the record. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "record_version" to JsonValue.Text("1"),
        "task_id" to JsonValue.Text(taskId),
        "response_id" to JsonValue.Text(responseId),
        "response_commit_sha" to JsonValue.Text(responseCommitSha),
        "prior_task_head_sha" to JsonValue.Text(priorTaskHeadSha),
        "resulting_task_head_sha" to JsonValue.Text(resultingTaskHeadSha),
        "sign_off_record_id" to JsonValue.Text(signOffRecordId),
        "validation_record_id" to JsonValue.Text(validationRecordId),
        "operator_subject" to JsonValue.Text(operatorSubject),
        "transferred_paths" to jsonArray(transferredPaths.map { path -> JsonValue.Text(path) }),
        "deleted_paths" to jsonArray(deletedPaths.map { path -> JsonValue.Text(path) }),
        "excluded_paths" to jsonArray(excludedPaths.map { path -> JsonValue.Text(path) }),
        "transferred_at" to JsonValue.Text(transferredAt),
    )

    companion object {

        /** The kind of the record in the trusted store. */
        const val KIND: String = "transfer"

        /** The kind of the record that holds a conflict of a transfer. */
        const val CONFLICT_KIND: String = "transfer-conflict"

        /** The kind of the record that holds a halfway transfer failure (A22). */
        const val FAILURE_KIND: String = "transfer-failure"

        /** Reads a record from its stored form. */
        fun fromJson(value: JsonValue.Obj): TransferRecord = TransferRecord(
            taskId = value.string("task_id") ?: "",
            responseId = value.string("response_id") ?: "",
            responseCommitSha = value.string("response_commit_sha") ?: "",
            priorTaskHeadSha = value.string("prior_task_head_sha") ?: "",
            resultingTaskHeadSha = value.string("resulting_task_head_sha") ?: "",
            signOffRecordId = value.string("sign_off_record_id") ?: "",
            validationRecordId = value.string("validation_record_id") ?: "",
            operatorSubject = value.string("operator_subject") ?: "",
            transferredPaths = value.array("transferred_paths")?.mapNotNull { entry -> entry.asString() } ?: emptyList(),
            deletedPaths = value.array("deleted_paths")?.mapNotNull { entry -> entry.asString() } ?: emptyList(),
            excludedPaths = value.array("excluded_paths")?.mapNotNull { entry -> entry.asString() } ?: emptyList(),
            transferredAt = value.string("transferred_at") ?: "",
        )
    }
}
