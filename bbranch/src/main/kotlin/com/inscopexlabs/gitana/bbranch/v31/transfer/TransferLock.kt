package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The lock of the transfer of a task.
 *
 * The transfer of section 6.3 of the addendum is serialised per task: two transfers of
 * the same task may never run at the same time, or the second one would read a head that
 * the first one is moving. The lock is the merge queue slot of the POC.
 */
interface TransferLock {

    /**
     * Tries to take the lock of a task.
     *
     * @param taskId the task that the transfer belongs to.
     * @param holder who takes the lock.
     * @param at when the lock is taken.
     * @return true when the lock was taken.
     */
    fun tryAcquire(taskId: String, holder: String, at: String): Boolean

    /**
     * Releases the lock of a task.
     *
     * @return true when the lock was held by the holder and is now free.
     */
    fun release(taskId: String, holder: String): Boolean

    /** Who holds the lock of the task, or null when the lock is free. */
    fun holderOf(taskId: String): String?
}

/**
 * The lock of the transfer that the device holds in memory.
 *
 * One holder at a time may hold the lock of a task. The lock is taken by the same holder
 * again without a change, so that a retry of a transfer is not refused by its own lock.
 * Access is synchronized so concurrent threads cannot both acquire the same task lock.
 */
class InMemoryTransferLock : TransferLock {

    private val guard = Any()
    private val holders = mutableMapOf<String, String>()

    override fun tryAcquire(taskId: String, holder: String, at: String): Boolean {
        if (taskId.isBlank() || holder.isBlank()) {
            return false
        }
        return synchronized(guard) {
            val current = holders[taskId]
            if (current != null && current != holder) {
                return@synchronized false
            }
            holders[taskId] = holder
            true
        }
    }

    override fun release(taskId: String, holder: String): Boolean = synchronized(guard) {
        if (holders[taskId] != holder) {
            return@synchronized false
        }
        holders.remove(taskId)
        true
    }

    override fun holderOf(taskId: String): String? = synchronized(guard) { holders[taskId] }
}

/**
 * Durable file-backed [TransferLock] that survives process restarts (`CNC-3`, `PIR-007`).
 *
 * Each task lock is stored as an atomically written JSON document under [directory] keyed by
 * the SHA-256 digest of `taskId`, avoiding path-traversal or filename-collision issues.
 * Operations on the same canonical directory are serialized across threads and instances.
 * Corrupt or unreadable lock files fail closed and block new acquisitions.
 */
class FileTransferLock(private val directory: File) : TransferLock {

    override fun tryAcquire(taskId: String, holder: String, at: String): Boolean {
        if (taskId.isBlank() || holder.isBlank()) {
            return false
        }
        return withDirectoryLock {
            val lockFile = lockFileFor(taskId)
            if (lockFile.exists()) {
                val current = readHolder(lockFile) ?: return@withDirectoryLock false
                return@withDirectoryLock current == holder
            }
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("The folder of the transfer locks could not be created.")
            }
            val payload = Json.write(
                jsonObject(
                    "task_id" to JsonValue.Text(taskId),
                    "holder" to JsonValue.Text(holder),
                    "at" to JsonValue.Text(at),
                ),
            )
            writeAtomically(lockFile, payload)
            true
        }
    }

    override fun release(taskId: String, holder: String): Boolean {
        if (taskId.isBlank() || holder.isBlank()) {
            return false
        }
        return withDirectoryLock {
            val lockFile = lockFileFor(taskId)
            if (!lockFile.exists()) {
                return@withDirectoryLock false
            }
            val current = readHolder(lockFile) ?: return@withDirectoryLock false
            if (current != holder) {
                return@withDirectoryLock false
            }
            lockFile.delete()
        }
    }

    override fun holderOf(taskId: String): String? {
        if (taskId.isBlank()) {
            return null
        }
        return withDirectoryLock {
            val lockFile = lockFileFor(taskId)
            if (!lockFile.exists()) {
                return@withDirectoryLock null
            }
            readHolder(lockFile) ?: CORRUPT_LOCK_HOLDER
        }
    }

    private fun lockFileFor(taskId: String): File {
        val digest = sha256Hex(taskId.toByteArray(Charsets.UTF_8))
        return File(directory, "$digest.lock")
    }

    private fun readHolder(lockFile: File): String? {
        val text = runCatching { lockFile.readText(Charsets.UTF_8) }.getOrNull()?.trim() ?: return null
        if (text.isEmpty()) {
            return null
        }
        val doc = runCatching { Json.parse(text).asObject() }.getOrNull() ?: return null
        return doc.string("holder")?.takeIf { it.isNotBlank() }
    }

    private fun writeAtomically(target: File, content: String) {
        val tmp = File(directory, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!tmp.renameTo(target)) {
                throw IOException("Could not atomically persist transfer lock ${target.name}.")
            }
        } catch (error: Exception) {
            tmp.delete()
            throw error
        }
    }

    private fun <T> withDirectoryLock(block: () -> T): T {
        val key = runCatching { directory.canonicalPath }.getOrElse { directory.absolutePath }
        val monitor = MONITORS.computeIfAbsent(key) { Any() }
        return synchronized(monitor) { block() }
    }

    companion object {
        const val CORRUPT_LOCK_HOLDER: String = "<unreadable-lock>"
        private val MONITORS = ConcurrentHashMap<String, Any>()
    }
}
