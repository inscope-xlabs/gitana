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
    WRITE_FILE("write_file"),
    COMMIT("commit"),
    ;

    companion object {
        fun fromWire(value: String?): OperationType? =
            entries.firstOrNull { it.wireName == value }
    }
}

/**
 * Lifecycle of one journalled operation (PR-7, STA-1).
 *
 * [STARTED] is recorded before the side effect (PR-6). An unconfirmed outcome after restart
 * is [OUTCOME_UNKNOWN], never success.
 */
enum class OperationOutcomeState(val wireName: String) {
    STARTED("STARTED"),
    SUCCEEDED("SUCCEEDED"),
    FAILED("FAILED"),
    OUTCOME_UNKNOWN("OUTCOME_UNKNOWN"),
    ;

    companion object {
        fun fromWire(value: String?): OperationOutcomeState? =
            entries.firstOrNull { it.wireName == value || it.name == value }
    }
}

/**
 * How an uncertain or completed outcome was resolved (STA-1). Stored beside state, not as state.
 */
enum class OperationDisposition(val wireName: String) {
    OBSERVED("observed"),
    ADOPTED("adopted"),
    OPERATOR_RESOLVED("operator_resolved"),
    RESTART("restart"),
    ;

    companion object {
        fun fromWire(value: String?): OperationDisposition? =
            entries.firstOrNull { it.wireName == value || it.name == value }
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
 * Full journal row for one operation (P2.4).
 */
data class OperationRecord(
    val operationId: String,
    val taskId: String,
    val operationType: String,
    val state: OperationOutcomeState,
    val disposition: OperationDisposition? = null,
    val detail: String? = null,
    val intentAtMillis: Long? = null,
    val outcomeAtMillis: Long? = null,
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

    /** Records that the operation failed (explicit failure, not uncertainty). */
    suspend fun recordFailure(operationId: String, detail: String)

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

    /** Current outcome state, or null when the operation is unknown. */
    suspend fun state(operationId: String): OperationOutcomeState?

    /** All journal rows for [taskId] (REC-1 task scope). */
    suspend fun recordsForTask(taskId: String): List<OperationRecord>

    /**
     * On process start: every [OperationOutcomeState.STARTED] without a terminal outcome becomes
     * [OperationOutcomeState.OUTCOME_UNKNOWN] with disposition [OperationDisposition.RESTART] (PR-7).
     *
     * @return number of operations marked uncertain
     */
    suspend fun markUncertainOnRestart(): Int
}

/** The journal that keeps the operations in memory. */
class InMemoryOperationJournal : OperationJournal {

    private val operations = linkedMapOf<String, String>()
    private val failures = linkedMapOf<String, String>()
    private val unknown = linkedMapOf<String, String>()
    private val intents = linkedMapOf<String, OperationIntent>()
    private val recordedIntents = linkedMapOf<String, OperationIntent>()
    private val dispositions = linkedMapOf<String, OperationDisposition>()

    override suspend fun isDone(operationId: String): Boolean = operations.containsKey(operationId)

    override suspend fun detail(operationId: String): String? =
        operations[operationId] ?: failures[operationId] ?: unknown[operationId]

    override suspend fun record(operationId: String, detail: String) {
        operations[operationId] = detail
        failures.remove(operationId)
        unknown.remove(operationId)
        intents.remove(operationId)
        dispositions[operationId] = OperationDisposition.OBSERVED
    }

    override suspend fun recordFailure(operationId: String, detail: String) {
        failures[operationId] = detail
        operations.remove(operationId)
        unknown.remove(operationId)
        intents.remove(operationId)
        dispositions[operationId] = OperationDisposition.OBSERVED
    }

    override suspend fun doneOperations(): List<String> = operations.keys.toList()

    override suspend fun recordIntent(intent: OperationIntent) {
        intents[intent.operationId] = intent
        recordedIntents[intent.operationId] = intent
        failures.remove(intent.operationId)
        unknown.remove(intent.operationId)
    }

    override suspend fun intent(operationId: String): OperationIntent? =
        if (operations.containsKey(operationId) || failures.containsKey(operationId) || unknown.containsKey(operationId)) {
            null
        } else {
            intents[operationId]
        }

    override suspend fun pendingIntents(): List<OperationIntent> =
        intents.values.filterNot {
            operations.containsKey(it.operationId) ||
                failures.containsKey(it.operationId) ||
                unknown.containsKey(it.operationId)
        }.toList()

    override suspend fun detailsWithPrefix(prefix: String): Map<String, String> =
        (operations + failures + unknown).filterKeys { it.startsWith(prefix) }

    override suspend fun state(operationId: String): OperationOutcomeState? = when {
        operations.containsKey(operationId) -> OperationOutcomeState.SUCCEEDED
        failures.containsKey(operationId) -> OperationOutcomeState.FAILED
        unknown.containsKey(operationId) -> OperationOutcomeState.OUTCOME_UNKNOWN
        intents.containsKey(operationId) -> OperationOutcomeState.STARTED
        else -> null
    }

    override suspend fun recordsForTask(taskId: String): List<OperationRecord> {
        val result = mutableListOf<OperationRecord>()
        intents.values.filter { it.taskId == taskId }.forEach { intent ->
            val st = state(intent.operationId) ?: return@forEach
            result += OperationRecord(
                operationId = intent.operationId,
                taskId = taskId,
                operationType = intent.operationType.wireName,
                state = st,
                disposition = dispositions[intent.operationId],
                detail = detail(intent.operationId),
                intentAtMillis = intent.recordedAtMillis,
                outcomeAtMillis = null,
            )
        }
        val allTerminals = linkedMapOf<String, Pair<OperationOutcomeState, String>>()
        operations.forEach { (id, det) -> allTerminals[id] = OperationOutcomeState.SUCCEEDED to det }
        failures.forEach { (id, det) -> allTerminals[id] = OperationOutcomeState.FAILED to det }
        unknown.forEach { (id, det) -> allTerminals[id] = OperationOutcomeState.OUTCOME_UNKNOWN to det }
        allTerminals.filterKeys { key ->
            recordedIntents[key]?.taskId == taskId || key.contains(taskId)
        }.forEach { (id, pair) ->
            val (st, det) = pair
            if (result.none { it.operationId == id }) {
                val meta = recordedIntents[id]
                result += OperationRecord(
                    operationId = id,
                    taskId = taskId,
                    operationType = meta?.operationType?.wireName ?: "unknown",
                    state = st,
                    disposition = dispositions[id],
                    detail = det,
                    intentAtMillis = meta?.recordedAtMillis,
                    outcomeAtMillis = null,
                )
            }
        }
        return result
    }

    override suspend fun markUncertainOnRestart(): Int {
        var count = 0
        val pending = pendingIntents()
        pending.forEach { intent ->
            unknown[intent.operationId] = "OUTCOME_UNKNOWN: restart with no terminal outcome"
            dispositions[intent.operationId] = OperationDisposition.RESTART
            intents.remove(intent.operationId)
            count++
        }
        return count
    }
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
        file(operationId).exists() && readOutcomeState(operationId) == OperationOutcomeState.SUCCEEDED
    }

    override suspend fun detail(operationId: String): String? = withContext(dispatcher) {
        val target = file(operationId)
        if (target.exists()) target.readText() else null
    }

    override suspend fun record(operationId: String, detail: String) = withContext(dispatcher) {
        val target = file(operationId)
        ensureOperationsDirectory(target)
        target.writeText(detail)
        val pendingIntentFile = intentFile(operationId)
        if (pendingIntentFile.exists()) {
            pendingIntentFile.delete()
        }
        Unit
    }

    override suspend fun recordFailure(operationId: String, detail: String) = withContext(dispatcher) {
        val target = file(operationId)
        ensureOperationsDirectory(target)
        target.writeText("FAILED: $detail")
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
            ?.mapNotNull { file ->
                val opId = file.name.removeSuffix(DONE_SUFFIX)
                if (readOutcomeState(opId) == OperationOutcomeState.SUCCEEDED) file.name else null
            }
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
        // A retry supersedes an earlier failed or unknown outcome, so that it reads as STARTED
        // again and a restart can mark it uncertain (PR-7). A success is kept.
        val previous = readOutcomeState(intent.operationId)
        if (previous == OperationOutcomeState.FAILED || previous == OperationOutcomeState.OUTCOME_UNKNOWN) {
            if (!file(intent.operationId).delete()) {
                throw IOException("The previous outcome of the operation could not be cleared.")
            }
        }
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
            ?.filter { it.isFile && it.name.endsWith(DONE_SUFFIX) && it.name.startsWith(prefix) }
            ?.associate { file ->
                val opId = file.name.removeSuffix(DONE_SUFFIX)
                opId to file.readText()
            }
            ?: emptyMap()
    }

    override suspend fun state(operationId: String): OperationOutcomeState? = withContext(dispatcher) {
        if (file(operationId).exists()) {
            return@withContext readOutcomeState(operationId)
        }
        if (intentFile(operationId).exists()) OperationOutcomeState.STARTED else null
    }

    override suspend fun recordsForTask(taskId: String): List<OperationRecord> = withContext(dispatcher) {
        val directory = File(rootDirectory, "operations")
        if (!directory.exists()) return@withContext emptyList()
        val records = mutableListOf<OperationRecord>()
        directory.listFiles()?.forEach { file ->
            when {
                file.name.endsWith(INTENT_SUFFIX) -> {
                    val intent = parseIntent(file) ?: return@forEach
                    if (intent.taskId != taskId) return@forEach
                    if (file(intent.operationId).exists()) return@forEach
                    records += OperationRecord(
                        operationId = intent.operationId,
                        taskId = taskId,
                        operationType = intent.operationType.wireName,
                        state = OperationOutcomeState.STARTED,
                        intentAtMillis = intent.recordedAtMillis,
                    )
                }
                file.name.endsWith(DONE_SUFFIX) -> {
                    val opId = file.name.removeSuffix(DONE_SUFFIX)
                    val text = file.readText()
                    val intent = intentFile(opId).takeIf { it.exists() }?.let { parseIntent(it) }
                    val taskFromDetail = intent?.taskId
                    if (taskFromDetail != null && taskFromDetail != taskId && !opId.contains(taskId)) {
                        return@forEach
                    }
                    if (taskFromDetail == null && !opId.contains(taskId) && !text.contains(taskId)) {
                        return@forEach
                    }
                    records += OperationRecord(
                        operationId = opId,
                        taskId = taskFromDetail ?: taskId,
                        operationType = intent?.operationType?.wireName ?: "unknown",
                        state = readOutcomeState(opId) ?: OperationOutcomeState.SUCCEEDED,
                        detail = text,
                        intentAtMillis = intent?.recordedAtMillis,
                    )
                }
            }
        }
        records
    }

    override suspend fun markUncertainOnRestart(): Int = withContext(dispatcher) {
        var count = 0
        pendingIntents().forEach { intent ->
            val target = file(intent.operationId)
            ensureOperationsDirectory(target)
            target.writeText(
                "OUTCOME_UNKNOWN: restart with no terminal outcome\n" +
                    "disposition=${OperationDisposition.RESTART.wireName}\n" +
                    "taskId=${escape(intent.taskId)}",
            )
            intentFile(intent.operationId).delete()
            count++
        }
        count
    }

    private fun readOutcomeState(operationId: String): OperationOutcomeState? {
        val target = file(operationId)
        if (!target.exists()) return null
        val text = target.readText()
        return when {
            text.startsWith("OUTCOME_UNKNOWN") -> OperationOutcomeState.OUTCOME_UNKNOWN
            text.startsWith("FAILED:") -> OperationOutcomeState.FAILED
            else -> OperationOutcomeState.SUCCEEDED
        }
    }

    private fun ensureOperationsDirectory(file: File) {
        val parent = file.parentFile ?: return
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
