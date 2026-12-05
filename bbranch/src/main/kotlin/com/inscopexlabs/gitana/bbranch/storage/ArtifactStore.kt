package com.inscopexlabs.gitana.bbranch.storage

import com.inscopexlabs.gitana.bbranch.model.StoredArtifact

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
 * without touching the file system. The file backed store replaces it as soon as the
 * collected deliverables have to survive a restart of the app.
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
