package com.inscopexlabs.gitana.bbranch.provision

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The record of the external steps of the provisioning.
 *
 * Every external step carries an operation id, so that a retry first asks the journal
 * whether the step already succeeded, instead of writing the same file twice (addendum,
 * stage 3).
 */
interface OperationJournal {

    /** Reports whether the operation with the given id already succeeded. */
    suspend fun isDone(operationId: String): Boolean

    /** Returns the recorded detail for [operationId], or null when absent. */
    suspend fun detail(operationId: String): String?

    /** Records that the operation with the given id succeeded. */
    suspend fun record(operationId: String, detail: String)

    /** The ids of the operations that succeeded. */
    suspend fun doneOperations(): List<String>
}

/** The journal that keeps the operations in memory. */
class InMemoryOperationJournal : OperationJournal {

    private val operations = linkedMapOf<String, String>()

    override suspend fun isDone(operationId: String): Boolean = operations.containsKey(operationId)

    override suspend fun detail(operationId: String): String? = operations[operationId]

    override suspend fun record(operationId: String, detail: String) {
        operations[operationId] = detail
    }

    override suspend fun doneOperations(): List<String> = operations.keys.toList()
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
        if (!file.parentFile.exists() && !file.parentFile.mkdirs()) {
            throw IOException("The folder of the operation journal could not be created.")
        }
        file.writeText(detail)
    }

    override suspend fun doneOperations(): List<String> = withContext(dispatcher) {
        val directory = File(rootDirectory, "operations")
        directory.listFiles()
            ?.filter { it.isFile }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
    }

    private fun file(operationId: String): File = File(File(rootDirectory, "operations"), operationId + ".done")
}
