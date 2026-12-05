package com.inscopexlabs.gitana.bbranch.storage

import com.inscopexlabs.gitana.bbranch.model.StoredArtifact
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The local archive of the collected deliverables.
 *
 * The artifacts are archived outside the disposable branch, and only a verified archive
 * permits the branch deletion (spec v3, section 10.2). The store therefore verifies the
 * number of bytes and computes the digest of what it wrote.
 */
interface ArtifactStore {

    /**
     * Writes [bytes] into the task folder of [taskId] under the name [fileName].
     *
     * @return the metadata of the stored artifact.
     */
    suspend fun save(taskId: String, fileName: String, bytes: ByteArray): StoredArtifact

    /**
     * Reads back the artifact [fileName] of [taskId], or null when it is not stored.
     */
    suspend fun read(taskId: String, fileName: String): ByteArray?

    /**
     * Lists the stored artifacts of [taskId].
     */
    suspend fun list(taskId: String): List<StoredArtifact>

    /**
     * Removes every stored artifact of [taskId].
     */
    suspend fun clear(taskId: String): Boolean
}

/**
 * The artifact store that keeps the collected files in memory.
 *
 * It is the store of the Stage 1 happy path: the lifecycle of the POC can be demonstrated
 * without touching the file system.
 */
class InMemoryArtifactStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ArtifactStore {

    private val artifacts = linkedMapOf<String, StoredArtifact>()
    private val contents = linkedMapOf<String, ByteArray>()

    override suspend fun save(taskId: String, fileName: String, bytes: ByteArray): StoredArtifact {
        val artifact = StoredArtifact(
            taskId = taskId,
            fileName = fileName,
            localPath = "memory://bbranch/" + taskId + "/" + fileName,
            sizeBytes = bytes.size.toLong(),
            sha256 = sha256(bytes),
            collectedAtMillis = clock(),
        )
        artifacts[key(taskId, fileName)] = artifact
        contents[key(taskId, fileName)] = bytes.copyOf()
        return artifact
    }

    override suspend fun read(taskId: String, fileName: String): ByteArray? =
        contents[key(taskId, fileName)]?.copyOf()

    override suspend fun list(taskId: String): List<StoredArtifact> =
        artifacts.values.filter { it.taskId == taskId }

    override suspend fun clear(taskId: String): Boolean {
        val names = artifacts.values.filter { it.taskId == taskId }.map { it.fileName }
        names.forEach {
            artifacts.remove(key(taskId, it))
            contents.remove(key(taskId, it))
        }
        return true
    }

    private fun key(taskId: String, fileName: String): String = taskId + "/" + fileName

    private fun sha256(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }
}

/**
 * The artifact store that writes the collected files into the private storage of the app.
 *
 * The files survive a restart of the app, and they are removed with the app. They are never
 * written anywhere else, and the token of the operator is never written at all.
 *
 * Standard 2, Stage 4: the file work runs on the injected [dispatcher].
 * Standard 2, Stage 5: the root directory is a constructor parameter, so the store can be
 * driven by a test with a temporary directory.
 */
class FileArtifactStore(
    private val rootDirectory: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ArtifactStore {

    override suspend fun save(taskId: String, fileName: String, bytes: ByteArray): StoredArtifact =
        withContext(dispatcher) {
            requireSafeName(taskId)
            requireSafeName(fileName)
            val directory = File(rootDirectory, taskId)
            if (!directory.exists() && !directory.mkdirs()) {
                throw java.io.IOException("The task folder could not be created.")
            }
            val file = File(directory, fileName)
            file.writeBytes(bytes)
            StoredArtifact(
                taskId = taskId,
                fileName = fileName,
                localPath = file.absolutePath,
                sizeBytes = file.length(),
                sha256 = sha256(bytes),
                collectedAtMillis = clock(),
            )
        }

    override suspend fun read(taskId: String, fileName: String): ByteArray? =
        withContext(dispatcher) {
            requireSafeName(taskId)
            requireSafeName(fileName)
            val file = File(File(rootDirectory, taskId), fileName)
            if (file.exists()) file.readBytes() else null
        }

    override suspend fun list(taskId: String): List<StoredArtifact> =
        withContext(dispatcher) {
            requireSafeName(taskId)
            val directory = File(rootDirectory, taskId)
            if (!directory.exists()) {
                emptyList()
            } else {
                directory.listFiles()
                    ?.filter { it.isFile }
                    ?.map { file ->
                        val bytes = file.readBytes()
                        StoredArtifact(
                            taskId = taskId,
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

    /**
     * Rejects a name that could leave the folder of the task.
     *
     * The store is the last line of defence: even if a path was accepted somewhere else, the
     * file can never be written outside of the task folder (spec v3, section 5.5).
     */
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
