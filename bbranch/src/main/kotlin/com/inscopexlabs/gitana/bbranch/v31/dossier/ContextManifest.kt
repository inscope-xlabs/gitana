package com.inscopexlabs.gitana.bbranch.v31.dossier

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.yaml.StrictYaml

/**
 * One entry of the context manifest.
 *
 * @property id the identifier of the entry.
 * @property kind the kind of the reference: a file or a reference.
 * @property resolution the state of the reference: captured, unstable, unresolved or not required.
 * @property required whether the task cannot be executed without the reference.
 * @property rationale why the reference is there.
 * @property path the path of a captured file.
 * @property capturedPath the path of the captured content of a reference.
 * @property uri the address of a reference.
 * @property resolvedAt when a reference was captured.
 * @property sha256 the digest of the captured content.
 * @property sizeBytes the size of the captured content.
 * @property mediaType the media type of the captured content.
 */
data class ContextEntry(
    val id: String,
    val kind: String,
    val resolution: String,
    val required: Boolean,
    val rationale: String,
    val path: String?,
    val capturedPath: String?,
    val uri: String?,
    val resolvedAt: String?,
    val sha256: String?,
    val sizeBytes: Int?,
    val mediaType: String?,
)

/**
 * The context manifest of a dossier.
 *
 * The manifest says which context the task needs, how each reference was resolved and why
 * it is there. The self containment of the task is derived from the manifest and from the
 * captured content; the author of the contract cannot make a task self contained by
 * declaring it.
 */
class ContextManifest(val document: JsonValue.Obj) {

    /** The digest of the canonical form of the manifest. */
    val manifestSha: String
        get() = sha256Hex(Json.write(document).toByteArray(Charsets.UTF_8))

    /** The entries of the manifest. */
    val entries: List<ContextEntry>
        get() = document.array("entries")?.mapNotNull { entry ->
            val block = entry.asObject() ?: return@mapNotNull null
            val id = block.string("id") ?: return@mapNotNull null
            val kind = block.string("kind") ?: return@mapNotNull null
            val resolution = block.string("resolution") ?: return@mapNotNull null
            val required = (block.fields["required"] as? JsonValue.Bool)?.value ?: false
            val rationale = block.string("rationale") ?: ""
            ContextEntry(
                id = id,
                kind = kind,
                resolution = resolution,
                required = required,
                rationale = rationale,
                path = block.string("path"),
                capturedPath = block.string("captured_path"),
                uri = block.string("uri"),
                resolvedAt = block.string("resolved_at"),
                sha256 = block.string("sha256"),
                sizeBytes = block.long("size_bytes")?.toInt(),
                mediaType = block.string("media_type"),
            )
        } ?: emptyList()

    /**
     * The self containment that the manifest and the dossier imply.
     *
     * The task is self contained when every reference that the task requires is captured,
     * present in the dossier and verified against its digest. An unstable or an unresolved
     * reference that the task requires makes the task not self contained, whatever the
     * author of the contract declares.
     */
    fun derivedSelfContained(dossier: DossierTree): Boolean = entries.all { entry ->
        if (!entry.required) {
            true
        } else if (entry.resolution != "captured") {
            false
        } else {
            val path = entry.path ?: entry.capturedPath
            val file = path?.let { candidate -> dossier.file(candidate) }
            file != null &&
                entry.sha256 != null &&
                file.sha256 == entry.sha256 &&
                (entry.sizeBytes == null || file.sizeBytes == entry.sizeBytes)
        }
    }

    companion object {

        /**
         * The manifest of a dossier that declares no context at all.
         *
         * The digest of this manifest is the digest that the baseline record holds when the
         * context category does not apply.
         */
        val EMPTY: ContextManifest = ContextManifest(
            com.inscopexlabs.gitana.bbranch.contract.jsonObject(
                "manifest_version" to JsonValue.Num("1"),
                "entries" to JsonValue.Arr(emptyList()),
            ),
        )

        /**
         * Reads a manifest from its authored bytes.
         *
         * @throws IllegalArgumentException when the document breaks the safe profile.
         */
        fun parse(text: String): ContextManifest {
            val parsed = StrictYaml.parseStrict(text)
            val document = parsed as? JsonValue.Obj
                ?: throw IllegalArgumentException("A manifest must be a document.")
            return ContextManifest(document)
        }
    }
}
