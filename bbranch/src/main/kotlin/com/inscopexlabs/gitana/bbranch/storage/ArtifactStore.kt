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
