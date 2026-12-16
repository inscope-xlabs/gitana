package com.inscopexlabs.gitana.bbranch.v31.contract

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.Budgets
import com.inscopexlabs.gitana.bbranch.v31.yaml.StrictYaml

/**
 * A file that the contract declares inside the dossier.
 *
 * @property path the path of the file, relative to the repository root.
 * @property sha256 the digest of the file.
 * @property sizeBytes the size of the file in octets.
 */
data class DossierFileRef(val path: String, val sha256: String, val sizeBytes: Int)

/**
 * The declaration of one category of the dossier.
 *
 * @property status the applicability of the category.
 * @property files the files that the category holds.
 */
data class CategoryDeclaration(val status: String, val files: List<DossierFileRef>)

/**
 * A checkable invariant of the acceptance block.
 *
 * @property path the path of the invariant inside the dossier.
 * @property version the version of the check.
 * @property sha256 the digest of the invariant, when the author states one.
 */
data class InvariantRef(val path: String, val version: String, val sha256: String?)

/**
 * The contract of a POC v3.1 task.
 *
 * The contract is kept as the document that the schema validated rather than as a second
 * model of the same thing. The normative artefact of POC v3.1 is the schema, so a Kotlin
 * model could only ever disagree with it. The typed accessors below read exactly the fields
 * that the cross field rules of the Phase 0 specification need.
 */
class Btc12Contract(val document: JsonValue.Obj) {

    /** The canonical bytes of the contract. They are the sole hashed representation. */
    val canonicalBytes: ByteArray
        get() = Json.write(document).toByteArray(Charsets.UTF_8)

    /** The digest of the canonical bytes. */
    val contractSha: String
        get() = sha256Hex(canonicalBytes)

    /** The identifier of the task. */
    /** The version of the contract: `1.3` is current, `1.2` is legacy and opens read-only. */
    val version: String?
        get() = document.obj("contract")?.string("version")

    /** The profile of a 1.3 contract; absent in a 1.2 contract. */
    val profile: String?
        get() = document.obj("contract")?.string("profile")

    val taskId: String?
        get() = document.obj("task")?.string("task_id")

    /** The branch that holds the task. */
    val branch: String?
        get() = document.obj("repository")?.string("branch")

    /** The revision that the task is based on. */
    val baseSha: String?
        get() = document.obj("repository")?.string("base_sha")

    /** The immutable identity of the repository. */
    val repositoryId: String?
        get() = document.obj("repository")?.string("repository_id")

    /** The slug of the repository. */
    val repositorySlug: String?
        get() = document.obj("repository")?.string("repository")

    /** The operator that created the task. */
    val createdBy: String?
        get() = document.obj("contract")?.string("created_by")

    /** The moment at which the task was created. */
    val createdAt: String?
        get() = document.obj("contract")?.string("created_at")

    /** The task that this contract supersedes. */
    val supersedesTaskId: String?
        get() = document.obj("contract")?.string("supersedes_task_id")

    /** The contract that this contract supersedes. */
    val supersedesContractSha: String?
        get() = document.obj("contract")?.string("supersedes_contract_sha")

    /** The criteria of the task, in the order of the author. */
    val successCriteria: List<String>
        get() = document.obj("task")?.array("success_criteria")?.mapNotNull { it.asString() } ?: emptyList()

    /** The criteria of the acceptance block. */
    val acceptanceCriteria: List<String>
        get() = document.obj("acceptance")?.array("criteria")?.mapNotNull { it.asString() } ?: emptyList()

    /** The roots that an agent may write to. */
    val approvedWritePaths: List<String>
        get() = document.obj("policy")?.array("approved_write_paths")?.mapNotNull { it.asString() } ?: emptyList()

    /** The paths that nobody may write to. */
    val deniedPaths: List<String>
        get() = document.obj("policy")?.array("denied_paths")?.mapNotNull { it.asString() } ?: emptyList()

    /** The artefacts that the delivery requires. */
    val requiredArtifacts: List<JsonValue.Obj>
        get() = document.obj("delivery")?.array("required_artifacts")
            ?.mapNotNull { entry -> entry.asObject() } ?: emptyList()

    /** The paths of the artefacts that the delivery requires. */
    val requiredArtifactPaths: List<String>
        get() = requiredArtifacts.mapNotNull { artefact -> artefact.string("path") }

    /** The size caps that the delivery declares for its artefacts. */
    val requiredArtifactMaxBytes: List<Long>
        get() = requiredArtifacts.mapNotNull { artefact ->
            (artefact.fields["max_bytes"] as? JsonValue.Num)?.literal?.toLongOrNull()
        }

    /** The paths that the task may change. */
    val targetPaths: List<String>
        get() = document.obj("acceptance")?.array("target_paths")?.mapNotNull { it.asString() } ?: emptyList()

    /** The tasks that this task requires. */
    val requires: List<String>
        get() = document.obj("dependencies")?.array("requires")?.mapNotNull { it.asString() } ?: emptyList()

    /** The tasks that this task blocks. */
    val blocks: List<String>
        get() = document.obj("dependencies")?.array("blocks")?.mapNotNull { it.asString() } ?: emptyList()

    /** The self containment that the author claims. The validator derives its own. */
    val claimedSelfContained: Boolean?
        get() = document.obj("context")?.let { block ->
            (block.fields["self_contained"] as? JsonValue.Bool)?.value
        }

    /** The budgets of the dossier. */
    val budgets: Budgets?
        get() {
            val block = document.obj("budgets") ?: return null
            return Budgets(
                dossierBytesTotal = block.long("dossier_bytes_total")?.toInt() ?: return null,
                specBytes = block.long("spec_bytes")?.toInt() ?: return null,
                instructionsBytes = block.long("instructions_bytes")?.toInt() ?: return null,
                policyBytes = block.long("policy_bytes")?.toInt() ?: return null,
                invariantsBytes = block.long("invariants_bytes")?.toInt() ?: return null,
                contextBytesTotal = block.long("context_bytes_total")?.toInt() ?: return null,
                contextEntryBytesMax = block.long("context_entry_bytes_max")?.toInt() ?: return null,
                contextEntriesMax = block.long("context_entries_max")?.toInt() ?: return null,
                handoffTokens = block.long("handoff_tokens")?.toInt() ?: return null,
                handoffBytesMax = block.long("handoff_bytes_max")?.toInt() ?: return null,
                reportBytesMax = block.long("report_bytes_max")?.toInt() ?: return null,
                deliverablesBytes = block.long("deliverables_bytes")?.toInt() ?: return null,
            )
        }

    /** The declaration of every category of the dossier. */
    val categories: Map<String, CategoryDeclaration>
        get() {
            val declared = document.obj("dossier")?.obj("categories") ?: return emptyMap()
            return declared.fields.keys.associateWith { name ->
                val block = declared.obj(name) ?: return@associateWith CategoryDeclaration("not_applicable", emptyList())
                val status = block.string("status") ?: "not_applicable"
                val files = block.array("files")?.mapNotNull { entry ->
                    val file = entry.asObject() ?: return@mapNotNull null
                    val path = file.string("path") ?: return@mapNotNull null
                    val digest = file.string("sha256") ?: return@mapNotNull null
                    val size = file.long("size_bytes") ?: return@mapNotNull null
                    DossierFileRef(path, digest, size.toInt())
                } ?: emptyList()
                CategoryDeclaration(status, files)
            }
        }

    /** The checkable invariants of the acceptance block. */
    val checkableInvariants: List<InvariantRef>
        get() = document.obj("acceptance")?.array("checkable_invariants")?.mapNotNull { entry ->
            val block = entry.asObject() ?: return@mapNotNull null
            val path = block.string("path") ?: return@mapNotNull null
            val version = block.string("version") ?: return@mapNotNull null
            InvariantRef(path, version, block.string("sha256"))
        } ?: emptyList()

    /** The digest that the acceptance block claims for a checkable invariant. */
    fun invariantDigest(path: String): String? =
        document.obj("acceptance")?.array("checkable_invariants")?.mapNotNull { entry ->
            val block = entry.asObject() ?: return@mapNotNull null
            if (block.string("path") == path) block.string("sha256") else null
        }?.firstOrNull()

    companion object {

        /**
         * Reads a contract from its authored bytes.
         *
         * The bytes may be JSON or the JSON compatible subset of YAML 1.2. The document is
         * read with the safe profile of section 4.1 of the Phase 0 specification, so a
         * duplicate key, an anchor, an alias, a tag, a second document or an explicit null
         * is refused before the schema ever sees the document.
         */
        fun parse(text: String): Btc12Contract {
            val document = StrictYaml.parseStrict(text)
            val object_ = document as? JsonValue.Obj
                ?: throw IllegalArgumentException("A contract must be a document.")
            return Btc12Contract(object_)
        }
    }
}
