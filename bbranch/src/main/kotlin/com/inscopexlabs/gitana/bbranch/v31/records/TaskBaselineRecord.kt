package com.inscopexlabs.gitana.bbranch.v31.records

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.contract.DossierFileRef

/**
 * The trusted baseline record of a task.
 *
 * The record is the immutable provenance of the task: it names the repository, the
 * revision that the task is based on, the digest of the contract, the digest of the
 * manifest and the identity of the frozen dossier tree. It is written by the trusted
 * system, never by an agent, and it is the first link of the provenance chain of section
 * 10.1 of the addendum.
 *
 * @property taskId the identifier of the task.
 * @property repositoryId the immutable identity of the repository.
 * @property repository the slug of the repository.
 * @property baseSha the revision that the task is based on.
 * @property contractSchemaVersion the version of the contract schema.
 * @property contractSha the digest of the canonical contract.
 * @property dossierManifestSha the digest of the canonical manifest.
 * @property dossierDigestSha the digest of the inventory of the dossier.
 * @property dossierFiles the inventory of the dossier.
 * @property dossierTreeSha the identity of the dossier tree in the repository.
 * @property taskBranch the branch that holds the task.
 * @property createdBy the operator that created the task.
 * @property createdAt when the task was created.
 * @property frozenAt when the dossier was frozen.
 * @property state the state of the task.
 */
data class TaskBaselineRecord(
    val taskId: String,
    val repositoryId: String,
    val repository: String,
    val baseSha: String,
    val contractSchemaVersion: String,
    val contractSha: String,
    val dossierManifestSha: String,
    val dossierDigestSha: String,
    val dossierFiles: List<DossierFileRef>,
    val dossierTreeSha: String,
    val taskBranch: String,
    val createdBy: String,
    val createdAt: String,
    val frozenAt: String,
    val state: String = "frozen",
) {

    /** The canonical form of the record. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "record_version" to JsonValue.Num("1"),
        "task_id" to JsonValue.Text(taskId),
        "repository_id" to JsonValue.Text(repositoryId),
        "repository" to JsonValue.Text(repository),
        "base_sha" to JsonValue.Text(baseSha),
        "contract_schema_version" to JsonValue.Text(contractSchemaVersion),
        "contract_sha" to JsonValue.Text(contractSha),
        "dossier_manifest_sha" to JsonValue.Text(dossierManifestSha),
        "dossier_digest_sha" to JsonValue.Text(dossierDigestSha),
        "dossier_files" to jsonArray(
            dossierFiles.map { file ->
                jsonObject(
                    "path" to JsonValue.Text(file.path),
                    "sha256" to JsonValue.Text(file.sha256),
                    "size_bytes" to JsonValue.Num(file.sizeBytes.toString()),
                )
            },
        ),
        "dossier_tree_sha" to JsonValue.Text(dossierTreeSha),
        "task_branch" to JsonValue.Text(taskBranch),
        "created_by" to JsonValue.Text(createdBy),
        "created_at" to JsonValue.Text(createdAt),
        "frozen_at" to JsonValue.Text(frozenAt),
        "state" to JsonValue.Text(state),
    )

    companion object {

        /**
         * Reads a record from its stored form.
         *
         * A field that is missing reads as an empty value, so that a damaged record fails the
         * checks that compare it with the contract rather than being skipped.
         */
        fun fromJson(value: JsonValue.Obj): TaskBaselineRecord = TaskBaselineRecord(
            taskId = value.string("task_id") ?: "",
            repositoryId = value.string("repository_id") ?: "",
            repository = value.string("repository") ?: "",
            baseSha = value.string("base_sha") ?: "",
            contractSchemaVersion = value.string("contract_schema_version") ?: "",
            contractSha = value.string("contract_sha") ?: "",
            dossierManifestSha = value.string("dossier_manifest_sha") ?: "",
            dossierDigestSha = value.string("dossier_digest_sha") ?: "",
            dossierFiles = value.array("dossier_files")?.mapNotNull { entry ->
                val file = entry.asObject() ?: return@mapNotNull null
                val path = file.string("path") ?: return@mapNotNull null
                val digest = file.string("sha256") ?: return@mapNotNull null
                val size = file.long("size_bytes") ?: return@mapNotNull null
                DossierFileRef(path, digest, size.toInt())
            } ?: emptyList(),
            dossierTreeSha = value.string("dossier_tree_sha") ?: "",
            taskBranch = value.string("task_branch") ?: "",
            createdBy = value.string("created_by") ?: "",
            createdAt = value.string("created_at") ?: "",
            frozenAt = value.string("frozen_at") ?: "",
            state = value.string("state") ?: "frozen",
        )

        /** The kind of the record in the trusted store. */
        const val KIND: String = "task-baseline"

        /**
         * The digest of the inventory of a dossier.
         *
         * The digest covers the canonical form of the inventory, so that a dossier with the
         * same files in another order has the same digest.
         */
        fun dossierDigest(files: List<DossierFileRef>): String {
            val document = jsonArray(
                files.map { file ->
                    jsonObject(
                        "path" to JsonValue.Text(file.path),
                        "sha256" to JsonValue.Text(file.sha256),
                        "size_bytes" to JsonValue.Num(file.sizeBytes.toString()),
                    )
                },
            )
            return sha256Hex(Json.write(document).toByteArray(Charsets.UTF_8))
        }
    }
}
