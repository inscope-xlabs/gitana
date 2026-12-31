package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Keeps the input contents of a provisioned task on the device, so that a copy or an export
 * of the task does not depend on the task branch still being there.
 *
 * The stored content is not trusted: a reader verifies it against the digest of the contract.
 */
interface TaskInputStore {
    /** Adds [inputs], keyed by input path, to what is kept for [taskId]. */
    suspend fun save(taskId: String, inputs: Map<String, String>)

    /** The kept inputs of [taskId], keyed by input path; empty when nothing is kept. */
    suspend fun load(taskId: String): Map<String, String>
}

/** A [TaskInputStore] that lives only as long as the process. */
class InMemoryTaskInputStore : TaskInputStore {
    private val entries = mutableMapOf<String, Map<String, String>>()

    override suspend fun save(taskId: String, inputs: Map<String, String>) {
        entries[taskId] = entries[taskId].orEmpty() + inputs
    }

    override suspend fun load(taskId: String): Map<String, String> = entries[taskId].orEmpty()
}

/** One JSON file for each task below [rootDirectory]. */
class FileTaskInputStore(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TaskInputStore {

    override suspend fun save(taskId: String, inputs: Map<String, String>) {
        if (inputs.isEmpty()) return
        val merged = load(taskId) + inputs
        withContext(dispatcher) {
            val file = inputFile(taskId)
            val directory = file.parentFile
            if (directory != null && !directory.exists() && !directory.mkdirs()) {
                throw IOException("The folder of the task inputs could not be created.")
            }
            file.writeText(Json.write(JsonValue.Obj(merged.mapValues { JsonValue.Text(it.value) })))
        }
    }

    override suspend fun load(taskId: String): Map<String, String> = withContext(dispatcher) {
        val file = inputFile(taskId)
        if (!file.exists()) {
            emptyMap()
        } else {
            runCatching {
                (Json.parse(file.readText()) as JsonValue.Obj).fields
                    .mapValues { (_, value) -> (value as JsonValue.Text).value }
            }.getOrDefault(emptyMap())
        }
    }

    private fun inputFile(taskId: String): File = File(File(rootDirectory, "task-inputs"), "$taskId.json")
}
