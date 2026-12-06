package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.contract.toJson

/**
 * One file of the artifact manifest.
 *
 * The fields are the fields of the manifest of the specification (v3, section 10.1).
 *
 * @property artifactId the identity of the artifact.
 * @property path the repository relative path of the file.
 * @property mediaType the media type of the file.
 * @property sizeBytes the number of bytes of the file.
 * @property sha256 the digest of the bytes.
 * @property executionId the execution that produced the file.
 * @property validation the result of the validation of the file.
 * @property archiveLocation where the copy of the file lives on the device.
 * @property archiveStatus the state of the copy; verified when it was read back.
 */
data class ArtifactManifestEntry(
    val artifactId: String,
    val path: String,
    val mediaType: String,
    val sizeBytes: Long,
    val sha256: String,
    val executionId: String,
    val validation: String,
    val archiveLocation: String,
    val archiveStatus: String,
)

/**
 * The manifest of the collected artifacts.
 *
 * The manifest is the proof that the archive holds what the task delivered. The deletion
 * of the branch stays blocked until the archive was verified against it.
 */
object ArtifactManifest {

    /** The document of the manifest. */
    fun render(entries: List<ArtifactManifestEntry>): String = Json.write(
        jsonObject(
            "version" to "1".toJson(),
            "artifacts" to jsonArray(
                entries.map { entry ->
                    jsonObject(
                        "artifact_id" to entry.artifactId.toJson(),
                        "path" to entry.path.toJson(),
                        "media_type" to entry.mediaType.toJson(),
                        "size_bytes" to entry.sizeBytes.toJson(),
                        "sha256" to entry.sha256.toJson(),
                        "execution_id" to entry.executionId.toJson(),
                        "validation" to entry.validation.toJson(),
                        "archive_location" to entry.archiveLocation.toJson(),
                        "archive_status" to entry.archiveStatus.toJson(),
                    )
                },
            ),
        ),
    )

    /** The entries of the manifest, or an empty list when the document is not readable. */
    fun parse(text: String): List<ArtifactManifestEntry> = runCatching {
        val root = Json.parse(text).asObject() ?: return emptyList()
        root.array("artifacts")?.mapNotNull { item ->
            val entry = item.asObject() ?: return@mapNotNull null
            ArtifactManifestEntry(
                artifactId = entry.string("artifact_id").orEmpty(),
                path = entry.string("path").orEmpty(),
                mediaType = entry.string("media_type").orEmpty(),
                sizeBytes = entry.long("size_bytes") ?: 0L,
                sha256 = entry.string("sha256").orEmpty(),
                executionId = entry.string("execution_id").orEmpty(),
                validation = entry.string("validation").orEmpty(),
                archiveLocation = entry.string("archive_location").orEmpty(),
                archiveStatus = entry.string("archive_status").orEmpty(),
            )
        }.orEmpty()
    }.getOrDefault(emptyList())
}
