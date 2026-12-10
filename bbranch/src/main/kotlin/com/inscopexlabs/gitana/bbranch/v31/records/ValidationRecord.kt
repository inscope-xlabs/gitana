package com.inscopexlabs.gitana.bbranch.v31.records

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.string

/**
 * The trusted record of the validation of a response.
 *
 * The record is written by the trusted system when the gate of the response accepts a
 * response. It holds the facts that the gate proved, so that the sign-off and the
 * transfer of phase 4 can refer to them without reading the response again and without
 * trusting what the agent wrote about them.
 *
 * The record is immutable. A response that is validated a second time is a new record,
 * and the chain of the store keeps the two apart.
 *
 * @property taskId the task that the response belongs to.
 * @property responseId the identifier of the response.
 * @property responseCommitSha the exact commit that carries the response.
 * @property issueBaseSha the revision that the response was issued against.
 * @property contractSha the digest of the contract of the task.
 * @property dossierManifestSha the digest of the manifest of the frozen dossier.
 * @property accepted whether the gate accepted the response.
 * @property gatesPassed the gates that the response passed.
 * @property gatesFailed the gates that refused the response.
 * @property approvedPaths the paths that the gate approved.
 * @property deliverableDigests the digest of every deliverable of the response.
 * @property recordedAt when the record was written.
 * @property recordId the identifier of the record in the trusted store.
 */
data class ValidationRecord(
    val taskId: String,
    val responseId: String,
    val responseCommitSha: String,
    val issueBaseSha: String,
    val contractSha: String,
    val dossierManifestSha: String,
    val accepted: Boolean,
    val gatesPassed: List<String>,
    val gatesFailed: List<String>,
    val approvedPaths: List<String>,
    val deliverableDigests: Map<String, String>,
    val recordedAt: String,
    val recordId: String = "",
) {

    /** The canonical form of the record. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "record_version" to JsonValue.Text("1"),
        "task_id" to JsonValue.Text(taskId),
        "response_id" to JsonValue.Text(responseId),
        "response_commit_sha" to JsonValue.Text(responseCommitSha),
        "issue_base_sha" to JsonValue.Text(issueBaseSha),
        "contract_sha" to JsonValue.Text(contractSha),
        "dossier_manifest_sha" to JsonValue.Text(dossierManifestSha),
        "accepted" to JsonValue.Bool(accepted),
        "gates_passed" to jsonArray(gatesPassed.map { gate -> JsonValue.Text(gate) }),
        "gates_failed" to jsonArray(gatesFailed.map { gate -> JsonValue.Text(gate) }),
        "approved_paths" to jsonArray(approvedPaths.map { path -> JsonValue.Text(path) }),
        "deliverable_digests" to JsonValue.Obj(
            linkedMapOf<String, JsonValue>().also { map ->
                deliverableDigests.forEach { entry -> map[entry.key] = JsonValue.Text(entry.value) }
            },
        ),
        "recorded_at" to JsonValue.Text(recordedAt),
    )

    companion object {

        /** The kind of the record in the trusted store. */
        const val KIND: String = "validation"

        /** Reads a record from its stored form. */
        fun fromJson(value: JsonValue.Obj): ValidationRecord = ValidationRecord(
            taskId = value.string("task_id") ?: "",
            responseId = value.string("response_id") ?: "",
            responseCommitSha = value.string("response_commit_sha") ?: "",
            issueBaseSha = value.string("issue_base_sha") ?: "",
            contractSha = value.string("contract_sha") ?: "",
            dossierManifestSha = value.string("dossier_manifest_sha") ?: "",
            accepted = (value.fields["accepted"] as? JsonValue.Bool)?.value ?: false,
            gatesPassed = value.array("gates_passed")?.mapNotNull { entry -> entry.asString() } ?: emptyList(),
            gatesFailed = value.array("gates_failed")?.mapNotNull { entry -> entry.asString() } ?: emptyList(),
            approvedPaths = value.array("approved_paths")?.mapNotNull { entry -> entry.asString() } ?: emptyList(),
            deliverableDigests = (value.fields["deliverable_digests"] as? JsonValue.Obj)
                ?.fields
                ?.filterValues { entry -> entry is JsonValue.Text }
                ?.mapValues { entry -> (entry.value as JsonValue.Text).value }
                ?: emptyMap(),
            recordedAt = value.string("recorded_at") ?: "",
        )
    }
}
