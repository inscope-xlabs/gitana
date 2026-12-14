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
 * Layout (ART-1): `archive/<taskId>/<attemptId>/files/...` and `manifest.json`.
 * Writes use a temporary name, verify size and digest, then rename (ART-2).
 * The branch may only be deleted after the archive was verified against the manifest.
 */
class VerifiedArchive(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    /**
     * Writes the files of a delivery into the archive and writes the manifest.
     *
     * @param attemptId durable attempt identity; must not be blank (ART-1).
     */
    suspend fun archive(
        taskId: String,
        attemptId: String,
        executionId: String,
        files: Map<String, ByteArray>,
        mediaTypes: Map<String, String>,
        validation: Map<String, String>,
    ): ArchiveResult = withContext(dispatcher) {
        requireSafeSegment(taskId)
        requireSafeSegment(attemptId)
        val directory = archiveDirectory(taskId, attemptId)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("The folder of the archive could not be created.")
        }
        val filesRoot = File(directory, "files")
        val entries = files.map { (path, bytes) ->
            val target = File(filesRoot, path)
            if (!target.parentFile.exists() && !target.parentFile.mkdirs()) {
                throw IOException("The folder of the archived file could not be created.")
            }
            writeVerified(target, bytes)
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
        val manifestFile = File(directory, "manifest.json")
        val manifestTemp = File(directory, "manifest.json.tmp")
        val rendered = ArtifactManifest.render(entries)
        manifestTemp.writeText(rendered)
        if (manifestTemp.readText() != rendered) {
            manifestTemp.delete()
            throw IOException("The manifest could not be verified after write.")
        }
        if (manifestFile.exists() && !manifestFile.delete()) {
            manifestTemp.delete()
            throw IOException("The previous manifest could not be replaced.")
        }
        if (!manifestTemp.renameTo(manifestFile)) {
            manifestFile.writeText(rendered)
            manifestTemp.delete()
        }
        ArchiveResult(manifest = entries, location = directory.absolutePath)
    }

    /**
     * Verifies the archive of one attempt against its manifest.
     */
    suspend fun verify(taskId: String, attemptId: String): ArchiveVerification = withContext(dispatcher) {
        requireSafeSegment(taskId)
        requireSafeSegment(attemptId)
        val directory = archiveDirectory(taskId, attemptId)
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
     * Directory of one attempt's archive: `archive/<taskId>/<attemptId>/`.
     */
    fun archiveDirectory(taskId: String, attemptId: String): File =
        File(File(File(rootDirectory, "archive"), taskId), attemptId)

    private fun writeVerified(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, target.name + ".tmp")
        if (temp.exists()) temp.delete()
        temp.writeBytes(bytes)
        val written = temp.readBytes()
        if (written.size != bytes.size || sha256Hex(written) != sha256Hex(bytes)) {
            temp.delete()
            throw IOException("The archived file did not verify after write.")
        }
        if (target.exists() && !target.delete()) {
            temp.delete()
            throw IOException("The previous archived file could not be replaced.")
        }
        if (!temp.renameTo(target)) {
            target.writeBytes(written)
            temp.delete()
            val verify = target.readBytes()
            if (verify.size != bytes.size || sha256Hex(verify) != sha256Hex(bytes)) {
                target.delete()
                throw IOException("The archived file could not be finalized.")
            }
        }
    }

    private fun requireSafeSegment(name: String) {
        if (name.isBlank() || name.contains("/") || name.contains("\\") || name == "." || name == "..") {
            throw IllegalArgumentException("The archive path segment is not safe.")
        }
    }
}
