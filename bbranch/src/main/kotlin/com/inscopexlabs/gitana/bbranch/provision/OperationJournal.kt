package com.inscopexlabs.gitana.bbranch.provision

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The kind of external operation recorded in the journal.
 */
enum class OperationType(val wireName: String) {
    CREATE_BRANCH("create_branch"),
    ;

    companion object {
        fun fromWire(value: String?): OperationType? =
            entries.firstOrNull { it.wireName == value }
    }
}

/**
 * A durable intent recorded before an external side effect executes.
 *
 * Intent entries live separately from completed (`.done`) entries so an unfinished or
 * interrupted operation can be discovered without being treated as completed.
 */
data class OperationIntent(
    val operationId: String,
    val taskId: String,
    val operationType: OperationType,
    val repository: String,
    val branch: String,
    val baseSha: String,
    val recordedAtMillis: Long = 0L,
)

/**
 * The record of the external steps of the provisioning.
 *
 * Every external step carries an operation id, so that a retry first asks the journal
 * whether the step already succeeded, instead of writing the same file twice (addendum,
 * stage 3), and records its durable intent before an external side effect (PR-6).
 */
interface OperationJournal {

    /** Reports whether the operation with the given id already succeeded. */
    suspend fun isDone(operationId: String): Boolean

    /** Returns the recorded detail for [operationId], or null when absent. */
    suspend fun detail(operationId: String): String?

    /** Records that the operation with the given id succeeded. */
    suspend fun record(operationId: String, detail: String)

    /** The ids (or filenames on disk) of the operations that succeeded. */
    suspend fun doneOperations(): List<String>

    /** Records a durable [intent] before performing an external side effect. */
    suspend fun recordIntent(intent: OperationIntent)

    /** Returns the pending [OperationIntent] for [operationId], or null if absent or already done. */
    suspend fun intent(operationId: String): OperationIntent?

    /** Returns all pending [OperationIntent] entries not yet superseded by a completion record. */
    suspend fun pendingIntents(): List<OperationIntent>

    /** Returns recorded completion details keyed by operation id for entries whose id starts with [prefix]. */
    suspend fun detailsWithPrefix(prefix: String): Map<String, String>
}

/** The journal that keeps the operations in memory. */
class InMemoryOperationJournal : OperationJournal {

    private val operations = linkedMapOf<String, String>()
    private val intents = linkedMapOf<String, OperationIntent>()

    override suspend fun isDone(operationId: String): Boolean = operations.containsKey(operationId)

    override suspend fun detail(operationId: String): String? = operations[operationId]

    override suspend fun record(operationId: String, detail: String) {
        operations[operationId] = detail
        intents.remove(operationId)
    }

    override suspend fun doneOperations(): List<String> = operations.keys.toList()

    override suspend fun recordIntent(intent: OperationIntent) {
        intents[intent.operationId] = intent
    }

    override suspend fun intent(operationId: String): OperationIntent? =
        if (operations.containsKey(operationId)) null else intents[operationId]

    override suspend fun pendingIntents(): List<OperationIntent> =
        intents.values.filterNot { operations.containsKey(it.operationId) }.toList()

    override suspend fun detailsWithPrefix(prefix: String): Map<String, String> =
        operations.filterKeys { it.startsWith(prefix) }.toMap()
}

/**
 * The journal that writes the operations into the private storage of the app.
 *
 * Standard 1, Stage 3: a failure of the file system is reported as a failure of the
 * journal instead of being swallowed.
 */
class FileOperationJournal(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : OperationJournal {

    override suspend fun isDone(operationId: String): Boolean = withContext(dispatcher) {
        file(operationId).exists()
    }

    override suspend fun detail(operationId: String): String? = withContext(dispatcher) {
        val target = file(operationId)
        if (target.exists()) target.readText() else null
    }

    override suspend fun record(operationId: String, detail: String) = withContext(dispatcher) {
        val file = file(operationId)
        ensureOperationsDirectory(file)
        file.writeText(detail)
        val pendingIntentFile = intentFile(operationId)
        if (pendingIntentFile.exists()) {
            pendingIntentFile.delete()
        }
        Unit
    }

    override suspend fun doneOperations(): List<String> = withContext(dispatcher) {
        val directory = File(rootDirectory, "operations")
        directory.listFiles()
            ?.filter { it.isFile && it.name.endsWith(DONE_SUFFIX) }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
    }

    override suspend fun recordIntent(intent: OperationIntent) = withContext(dispatcher) {
        val target = intentFile(intent.operationId)
        ensureOperationsDirectory(target)
        val serialized = buildString {
            append(INTENT_HEADER_PREFIX).append(intent.operationType.wireName).append('\n')
            append("operationId=").append(escape(intent.operationId)).append('\n')
            append("taskId=").append(escape(intent.taskId)).append('\n')
            append("operationType=").append(escape(intent.operationType.wireName)).append('\n')
            append("repository=").append(escape(intent.repository)).append('\n')
            append("branch=").append(escape(intent.branch)).append('\n')
            append("baseSha=").append(escape(intent.baseSha)).append('\n')
            append("recordedAtMillis=").append(intent.recordedAtMillis.toString())
        }
        target.writeText(serialized)
    }

    override suspend fun intent(operationId: String): OperationIntent? = withContext(dispatcher) {
        if (file(operationId).exists()) {
            return@withContext null
        }
        val target = intentFile(operationId)
        if (!target.exists()) null else parseIntent(target)
    }

    override suspend fun pendingIntents(): List<OperationIntent> = withContext(dispatcher) {
        val directory = File(rootDirectory, "operations")
        directory.listFiles()
            ?.filter { it.isFile && it.name.endsWith(INTENT_SUFFIX) }
            ?.sortedBy { it.name }
            ?.mapNotNull { file ->
                val opId = file.name.removeSuffix(INTENT_SUFFIX)
                if (file(opId).exists()) null else parseIntent(file)
            }
            ?: emptyList()
    }

    override suspend fun detailsWithPrefix(prefix: String): Map<String, String> = withContext(dispatcher) {
        val directory = File(rootDirectory, "operations")
        directory.listFiles()
            ?.filter { it.isFile && it.name.endsWith(DONE_SUFFIX) }
            ?.mapNotNull { file ->
                val operationId = file.name.removeSuffix(DONE_SUFFIX)
                if (operationId.startsWith(prefix)) operationId to file.readText() else null
            }
            ?.sortedBy { it.first }
            ?.toMap()
            ?: emptyMap()
    }

    private fun ensureOperationsDirectory(target: File) {
        val parent = target.parentFile
            ?: throw IOException("The folder of the operation journal could not be resolved.")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("The folder of the operation journal could not be created.")
        }
    }

    private fun parseIntent(file: File): OperationIntent? {
        val lines = file.readLines()
        val header = lines.firstOrNull() ?: return null
        if (!header.startsWith(INTENT_HEADER_PREFIX)) {
            return null
        }
        val values = lines.drop(1)
            .filter { it.contains('=') }
            .associate { line -> line.substringBefore('=') to unescape(line.substringAfter('=')) }
        val operationId = values["operationId"]?.takeIf { it.isNotBlank() } ?: return null
        val taskId = values["taskId"]?.takeIf { it.isNotBlank() } ?: return null
        val operationType = OperationType.fromWire(values["operationType"]) ?: return null
        val repository = values["repository"].orEmpty()
        val branch = values["branch"].orEmpty()
        val baseSha = values["baseSha"].orEmpty()
        val recordedAtMillis = values["recordedAtMillis"]?.toLongOrNull() ?: 0L
        return OperationIntent(
            operationId = operationId,
            taskId = taskId,
            operationType = operationType,
            repository = repository,
            branch = branch,
            baseSha = baseSha,
            recordedAtMillis = recordedAtMillis,
        )
    }

    private fun validateOperationId(operationId: String) {
        require(
            operationId.isNotBlank() &&
                !operationId.contains('/') &&
                !operationId.contains('\\') &&
                !operationId.contains(".."),
        ) {
            "Invalid operation identifier."
        }
    }

    private fun file(operationId: String): File {
        validateOperationId(operationId)
        return File(File(rootDirectory, "operations"), operationId + DONE_SUFFIX)
    }

    private fun intentFile(operationId: String): File {
        validateOperationId(operationId)
        return File(File(rootDirectory, "operations"), operationId + INTENT_SUFFIX)
    }

    private fun escape(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\n", "\\n")
        .replace("\r", "\\r")

    private fun unescape(value: String): String = value
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\\\", "\\")

    private companion object {
        const val DONE_SUFFIX = ".done"
        const val INTENT_SUFFIX = ".intent"
        const val INTENT_HEADER_PREFIX = "INTENT:"
    }
}
