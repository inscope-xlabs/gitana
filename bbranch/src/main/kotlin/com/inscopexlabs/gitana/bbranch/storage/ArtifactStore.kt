package com.inscopexlabs.gitana.bbranch.storage

import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The local archive of the collected deliverables.
 *
 * ART-1: paths include [taskId] and [attemptId] so attempts cannot overwrite each other.
 * ART-2: bytes are written to a temporary name, verified, then renamed into place.
 * ART-3: content is not stored in event rows (callers record digests only).
 */
interface ArtifactStore {

    /**
     * Writes [bytes] under [taskId]/[attemptId]/[fileName] using verify-then-rename.
     */
    suspend fun save(
        taskId: String,
        attemptId: String,
        fileName: String,
        bytes: ByteArray,
    ): StoredArtifact

    /** Reads back the artifact, or null when it is not stored. */
    suspend fun read(taskId: String, attemptId: String, fileName: String): ByteArray?

    /** Lists stored artifacts for one attempt of a task. */
    suspend fun list(taskId: String, attemptId: String): List<StoredArtifact>

    /** Lists every stored artifact of [taskId] across attempts. */
    suspend fun listAllAttempts(taskId: String): List<StoredArtifact>

    /** Removes every stored artifact of [taskId] (all attempts). */
    suspend fun clear(taskId: String): Boolean
}

/**
 * In-memory artifact store for unit tests and the Stage 1 path without disk.
 */
class InMemoryArtifactStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ArtifactStore {

    private val artifacts = linkedMapOf<String, StoredArtifact>()
    private val contents = linkedMapOf<String, ByteArray>()

    override suspend fun save(
        taskId: String,
        attemptId: String,
        fileName: String,
        bytes: ByteArray,
    ): StoredArtifact {
        requireSafeName(taskId)
        requireSafeName(attemptId)
        requireSafeName(fileName)
        val expected = sha256(bytes)
        val artifact = StoredArtifact(
            taskId = taskId,
            attemptId = attemptId,
            fileName = fileName,
            localPath = "memory://bbranch/$taskId/$attemptId/$fileName",
            sizeBytes = bytes.size.toLong(),
            sha256 = expected,
            collectedAtMillis = clock(),
        )
        artifacts[key(taskId, attemptId, fileName)] = artifact
        contents[key(taskId, attemptId, fileName)] = bytes.copyOf()
        return artifact
    }

    override suspend fun read(taskId: String, attemptId: String, fileName: String): ByteArray? =
        contents[key(taskId, attemptId, fileName)]?.copyOf()

    override suspend fun list(taskId: String, attemptId: String): List<StoredArtifact> =
        artifacts.values.filter { it.taskId == taskId && it.attemptId == attemptId }
            .sortedBy { it.fileName }

    override suspend fun listAllAttempts(taskId: String): List<StoredArtifact> =
        artifacts.values.filter { it.taskId == taskId }
            .sortedWith(compareBy({ it.attemptId }, { it.fileName }))

    override suspend fun clear(taskId: String): Boolean {
        val keys = artifacts.keys.filter { it.startsWith("$taskId/") }.toList()
        keys.forEach {
            artifacts.remove(it)
            contents.remove(it)
        }
        return true
    }

    private fun key(taskId: String, attemptId: String, fileName: String): String =
        "$taskId/$attemptId/$fileName"

    private fun requireSafeName(name: String) {
        if (name.isBlank() || name.contains("/") || name.contains("\\") || name == "." || name == "..") {
            throw IllegalArgumentException("The name is not a safe file name.")
        }
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }
}

/**
 * File-backed artifact store under [rootDirectory]/[taskId]/[attemptId]/[fileName].
 *
 * Writes go to [fileName].tmp, are read back and checked for size and digest, then renamed
 * into place (ART-2). Incomplete temp files are deleted on the next save of the same path.
 */
class FileArtifactStore(
    private val rootDirectory: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ArtifactStore {

    override suspend fun save(
        taskId: String,
        attemptId: String,
        fileName: String,
        bytes: ByteArray,
    ): StoredArtifact =
        withContext(dispatcher) {
            requireSafeName(taskId)
            requireSafeName(attemptId)
            requireSafeName(fileName)
            val directory = File(File(rootDirectory, taskId), attemptId)
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("The attempt folder could not be created.")
            }
            val target = File(directory, fileName)
            val temp = File(directory, "$fileName.tmp")
            if (temp.exists()) {
                temp.delete()
            }
            temp.writeBytes(bytes)
            val written = temp.readBytes()
            if (written.size != bytes.size) {
                temp.delete()
                throw IOException("The artifact size did not match after write.")
            }
            val digest = sha256(written)
            if (digest != sha256(bytes)) {
                temp.delete()
                throw IOException("The artifact digest did not match after write.")
            }
            if (target.exists() && !target.delete()) {
                temp.delete()
                throw IOException("The previous artifact could not be replaced.")
            }
            if (!temp.renameTo(target)) {
                // Fallback for platforms where rename across fails: copy then delete temp.
                target.writeBytes(written)
                temp.delete()
                val verify = target.readBytes()
                if (verify.size != bytes.size || sha256(verify) != digest) {
                    target.delete()
                    throw IOException("The artifact could not be finalized.")
                }
            }
            StoredArtifact(
                taskId = taskId,
                attemptId = attemptId,
                fileName = fileName,
                localPath = target.absolutePath,
                sizeBytes = target.length(),
                sha256 = digest,
                collectedAtMillis = clock(),
            )
        }

    override suspend fun read(taskId: String, attemptId: String, fileName: String): ByteArray? =
        withContext(dispatcher) {
            requireSafeName(taskId)
            requireSafeName(attemptId)
            requireSafeName(fileName)
            val file = File(File(File(rootDirectory, taskId), attemptId), fileName)
            if (file.exists()) file.readBytes() else null
        }

    override suspend fun list(taskId: String, attemptId: String): List<StoredArtifact> =
        withContext(dispatcher) {
            requireSafeName(taskId)
            requireSafeName(attemptId)
            val directory = File(File(rootDirectory, taskId), attemptId)
            listFilesIn(directory, taskId, attemptId)
        }

    override suspend fun listAllAttempts(taskId: String): List<StoredArtifact> =
        withContext(dispatcher) {
            requireSafeName(taskId)
            val taskDir = File(rootDirectory, taskId)
            if (!taskDir.exists()) return@withContext emptyList()
            taskDir.listFiles()
                ?.filter { it.isDirectory }
                ?.flatMap { attemptDir -> listFilesIn(attemptDir, taskId, attemptDir.name) }
                ?.sortedWith(compareBy({ it.attemptId }, { it.fileName }))
                ?: emptyList()
        }

    override suspend fun clear(taskId: String): Boolean =
        withContext(dispatcher) {
            requireSafeName(taskId)
            val directory = File(rootDirectory, taskId)
            if (!directory.exists()) {
                true
            } else {
                directory.deleteRecursively()
            }
        }

    private fun listFilesIn(directory: File, taskId: String, attemptId: String): List<StoredArtifact> {
        if (!directory.exists()) return emptyList()
        return directory.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.map { file ->
                val bytes = file.readBytes()
                StoredArtifact(
                    taskId = taskId,
                    attemptId = attemptId,
                    fileName = file.name,
                    localPath = file.absolutePath,
                    sizeBytes = file.length(),
                    sha256 = sha256(bytes),
                    collectedAtMillis = file.lastModified(),
                )
            }
            ?.sortedBy { it.fileName }
            ?: emptyList()
    }

    private fun requireSafeName(name: String) {
        if (name.isBlank() || name.contains("/") || name.contains("\\") || name == "." || name == "..") {
            throw IllegalArgumentException("The name is not a safe file name.")
        }
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }
}
