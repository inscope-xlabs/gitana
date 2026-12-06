package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The result of the archiving of a delivery.
 *
 * @property manifest the manifest of the archived files.
 * @property location the directory that holds the archive.
 */
data class ArchiveResult(
    val manifest: List<ArtifactManifestEntry>,
    val location: String,
)

/**
 * The result of the verification of an archive.
 *
 * @property verified true when every file of the manifest is on the device and carries
 * the bytes that the manifest records.
 * @property problems the reasons of the refusal, in plain language.
 */
data class ArchiveVerification(
    val verified: Boolean,
    val problems: List<String>,
)

/**
 * The archive of the collected artifacts.
 *
 * The archive lives in the private storage of the app. The branch may only be deleted
 * after the archive was verified against the manifest, because the archive is the only
 * copy that stays (addendum, stage 5).
 */
class VerifiedArchive(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    /**
     * Writes the files of a delivery into the archive and writes the manifest.
     */
    suspend fun archive(
        taskId: String,
        executionId: String,
        files: Map<String, ByteArray>,
        mediaTypes: Map<String, String>,
        validation: Map<String, String>,
    ): ArchiveResult = withContext(dispatcher) {
        val directory = archiveDirectory(taskId)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("The folder of the archive could not be created.")
        }
        val entries = files.map { (path, bytes) ->
            val target = File(File(directory, "files"), path)
            if (!target.parentFile.exists() && !target.parentFile.mkdirs()) {
                throw IOException("The folder of the archived file could not be created.")
            }
            target.writeBytes(bytes)
            ArtifactManifestEntry(
                artifactId = "artifact-" + sha256Hex(bytes).take(12),
                path = path,
                mediaType = mediaTypes[path].orEmpty(),
                sizeBytes = bytes.size.toLong(),
                sha256 = sha256Hex(bytes),
                executionId = executionId,
                validation = validation[path] ?: "passed",
                archiveLocation = target.absolutePath,
                archiveStatus = "stored",
            )
        }
        File(directory, "manifest.json").writeText(ArtifactManifest.render(entries))
        ArchiveResult(manifest = entries, location = directory.absolutePath)
    }

    /**
     * Verifies the archive against its manifest.
     *
     * Every file is read back and compared with the digest and the size that the manifest
     * records.
     */
    suspend fun verify(taskId: String): ArchiveVerification = withContext(dispatcher) {
        val directory = archiveDirectory(taskId)
        val manifestFile = File(directory, "manifest.json")
        if (!manifestFile.exists()) {
            return@withContext ArchiveVerification(
                verified = false,
                problems = listOf("The archive of the task does not hold a manifest."),
            )
        }
        val entries = ArtifactManifest.parse(manifestFile.readText())
        if (entries.isEmpty()) {
            return@withContext ArchiveVerification(
                verified = false,
                problems = listOf("The manifest of the archive is empty."),
            )
        }
        val problems = mutableListOf<String>()
        entries.forEach { entry ->
            val file = File(entry.archiveLocation)
            if (!file.exists()) {
                problems += "The file " + entry.path + " is not on the device."
                return@forEach
            }
            val bytes = file.readBytes()
            if (bytes.size.toLong() != entry.sizeBytes) {
                problems += "The file " + entry.path + " does not have the size of the manifest."
                return@forEach
            }
            if (!sha256Hex(bytes).equals(entry.sha256, ignoreCase = true)) {
                problems += "The file " + entry.path + " does not have the digest of the manifest."
            }
        }
        ArchiveVerification(verified = problems.isEmpty(), problems = problems)
    }

    /**
     * The directory of the archive of a task.
     */
    fun archiveDirectory(taskId: String): File = File(File(rootDirectory, "archive"), taskId)
}
