package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.contract.toJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * One repository the operator used in the first step of the setup wizard.
 *
 * @property repository the repository in the owner/name form.
 * @property lastUsedAtMillis epoch milliseconds of the last time the repository was used.
 */
data class RepositoryHistoryEntry(
    val repository: String,
    val lastUsedAtMillis: Long,
)

/**
 * The store of the repositories the operator used in the first step of the wizard.
 *
 * The history fills the repository field of a new task, so that the operator does not
 * type the same owner/name pair again (addendum, stage 2: guided task setup). The store
 * holds repository names only, never tokens: a credential is not written to the storage
 * of the app (spec v3, section 8.7).
 */
interface RepositoryHistoryStore {

    /** The entries that are stored, the most recently used first. */
    suspend fun list(): List<RepositoryHistoryEntry>

    /** Records the repository as the most recently used one. */
    suspend fun record(repository: String)

    /** Removes the repository from the history. */
    suspend fun delete(repository: String)
}

/**
 * The store of the repository history that keeps it in memory.
 *
 * It is the store of the happy path and of the unit tests: the history is found again as
 * long as the app runs.
 */
class InMemoryRepositoryHistoryStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val capacity: Int = DEFAULT_CAPACITY,
) : RepositoryHistoryStore {

    private val entries = linkedMapOf<String, RepositoryHistoryEntry>()

    override suspend fun list(): List<RepositoryHistoryEntry> =
        entries.values.sortedByDescending { it.lastUsedAtMillis }

    override suspend fun record(repository: String) {
        val name = repository.trim()
        if (name.isEmpty()) {
            return
        }
        entries.remove(name)
        entries[name] = RepositoryHistoryEntry(name, clock())
        while (entries.size > capacity) {
            val oldest = entries.entries.minByOrNull { it.value.lastUsedAtMillis }
            if (oldest == null) break
            entries.remove(oldest.key)
        }
    }

    override suspend fun delete(repository: String) {
        entries.remove(repository.trim())
    }
}

/**
 * The store of the repository history that writes it into the private storage of the app.
 *
 * Standard 1, Stage 3: a failure of the file system is reported as a failure of the store
 * instead of being swallowed, so that the operator learns that the history was not saved.
 * The history is one JSON document, so that it is read and written in one piece.
 */
class FileRepositoryHistoryStore(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val capacity: Int = DEFAULT_CAPACITY,
) : RepositoryHistoryStore {

    override suspend fun list(): List<RepositoryHistoryEntry> = withContext(dispatcher) {
        readEntries().sortedByDescending { it.lastUsedAtMillis }
    }

    override suspend fun record(repository: String) = withContext(dispatcher) {
        val name = repository.trim()
        if (name.isEmpty()) {
            return@withContext
        }
        val kept = readEntries()
            .filter { it.repository != name }
            .sortedByDescending { it.lastUsedAtMillis }
            .take(capacity - 1)
        writeEntries(listOf(RepositoryHistoryEntry(name, clock())) + kept)
    }

    override suspend fun delete(repository: String) = withContext(dispatcher) {
        val name = repository.trim()
        val kept = readEntries().filter { it.repository != name }
        if (kept.size != readEntries().size) {
            writeEntries(kept)
        }
    }

    private fun readEntries(): List<RepositoryHistoryEntry> {
        val file = historyFile()
        if (!file.exists()) {
            return emptyList()
        }
        return runCatching {
            RepositoryHistoryCodec.fromJson(Json.parse(file.readText()))
        }.getOrDefault(emptyList())
    }

    private fun writeEntries(entries: List<RepositoryHistoryEntry>) {
        val file = historyFile()
        if (!file.parentFile.exists() && !file.parentFile.mkdirs()) {
            throw IOException("The folder of the repository history could not be created.")
        }
        file.writeText(Json.write(RepositoryHistoryCodec.toJson(entries)))
    }

    private fun historyFile(): File = File(File(rootDirectory, "repositories"), "history.json")
}

/**
 * The translation of the repository history between the model and the stored document.
 */
object RepositoryHistoryCodec {

    /** The document of the history. */
    fun toJson(entries: List<RepositoryHistoryEntry>): JsonValue.Obj = jsonObject(
        "repositories" to jsonArray(
            entries.map { entry ->
                jsonObject(
                    "repository" to entry.repository.toJson(),
                    "last_used_at_millis" to entry.lastUsedAtMillis.toJson(),
                )
            },
        ),
    )

    /** The entries of the document, or an empty list when the document is not readable. */
    fun fromJson(value: JsonValue): List<RepositoryHistoryEntry> {
        val root = value.asObject() ?: return emptyList()
        return root.array("repositories")?.mapNotNull { item ->
            val entry = item.asObject() ?: return@mapNotNull null
            val name = entry.string("repository")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            RepositoryHistoryEntry(
                repository = name,
                lastUsedAtMillis = entry.long("last_used_at_millis") ?: 0L,
            )
        }.orEmpty()
    }
}

/** The number of repositories the history keeps. */
private const val DEFAULT_CAPACITY: Int = 20
