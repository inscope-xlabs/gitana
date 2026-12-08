package com.inscopexlabs.gitana.bbranch.v31.transfer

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
 */
class InMemoryTransferLock : TransferLock {

    private val holders = mutableMapOf<String, String>()

    override fun tryAcquire(taskId: String, holder: String, at: String): Boolean {
        if (holder.isBlank()) {
            return false
        }
        val current = holders[taskId]
        if (current != null && current != holder) {
            return false
        }
        holders[taskId] = holder
        return true
    }

    override fun release(taskId: String, holder: String): Boolean {
        if (holders[taskId] != holder) {
            return false
        }
        holders.remove(taskId)
        return true
    }

    override fun holderOf(taskId: String): String? = holders[taskId]
}
