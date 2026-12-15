package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.contract.toJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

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
 * The observable status of the repository history store for the setup UI.
 */
enum class RepositoryHistoryStatus {
    /** History loaded successfully and holds at least one entry. */
    OK,

    /** History is empty or has never been created. */
    EMPTY,

    /** History file exists but is malformed; the original bytes were preserved. */
    CORRUPT,

    /** History file has a newer schema version than this build supports. */
    UNSUPPORTED,

    /** History could not be read or written due to a storage I/O failure. */
    IO_ERROR,
}

/**
 * Classification of non-empty failures thrown by [RepositoryHistoryStore.list] or writes.
 */
enum class RepositoryHistoryErrorKind {
    CORRUPT,
    UNSUPPORTED_VERSION,
    IO_ERROR,
}

/**
 * Typed failure thrown by [RepositoryHistoryStore] when a read or write fails.
 */
class RepositoryHistoryException(
    val kind: RepositoryHistoryErrorKind,
    override val message: String,
    val preservedPath: String? = null,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Explicit outcome of loading repository history without collapsing failures into an empty list.
 */
sealed interface RepositoryHistoryLoad {

    /** History read successfully. */
    data class Success(val entries: List<RepositoryHistoryEntry>) : RepositoryHistoryLoad

    /** No history file exists yet (normal first-run state). */
    data object NotFound : RepositoryHistoryLoad

    /** The history file is malformed or structurally invalid. */
    data class Corrupt(
        val message: String,
        val preservedPath: String? = null,
    ) : RepositoryHistoryLoad

    /** The history file uses a schema version newer than this build supports. */
    data class UnsupportedVersion(
        val version: Int,
        val message: String,
        val preservedPath: String? = null,
    ) : RepositoryHistoryLoad

    /** Reading the history file failed due to an I/O error. */
    data class IoError(val message: String) : RepositoryHistoryLoad
}

/**
 * The store of the repositories the operator used in the first step of the wizard.
 *
 * The history fills the repository field of a new task, so that the operator does not
 * type the same owner/name pair again (addendum, stage 2: guided task setup). The store
 * holds repository names only, never credentials.
 */
interface RepositoryHistoryStore {

    /** Reads the history and distinguishes empty/missing from corrupt, unsupported, or I/O failures. */
    suspend fun load(): RepositoryHistoryLoad

    /**
     * The entries that are stored, the most recently used first.
     *
     * @throws RepositoryHistoryException when the history cannot be read or has an unsupported version.
     */
    suspend fun list(): List<RepositoryHistoryEntry>

    /** Records the repository as the most recently used one. */
    suspend fun record(repository: String)

    /** Removes the repository from the history (case-insensitive on `owner/name`). */
    suspend fun delete(repository: String)
}

/**
 * The store of the repository history that keeps it in memory.
 *
 * Used in unit tests and previews. Deduplicates `owner/name` case-insensitively while
 * preserving the display casing of the most recent use.
 */
class InMemoryRepositoryHistoryStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val capacity: Int = DEFAULT_CAPACITY,
) : RepositoryHistoryStore {

    private val entries = linkedMapOf<String, RepositoryHistoryEntry>()

    override suspend fun load(): RepositoryHistoryLoad =
        if (entries.isEmpty()) {
            RepositoryHistoryLoad.NotFound
        } else {
            RepositoryHistoryLoad.Success(entries.values.sortedByDescending { it.lastUsedAtMillis })
        }

    override suspend fun list(): List<RepositoryHistoryEntry> =
        entries.values.sortedByDescending { it.lastUsedAtMillis }

    override suspend fun record(repository: String) {
        val name = repository.trim()
        if (name.isEmpty()) {
            return
        }
        val key = canonicalKey(name)
        entries.remove(key)
        entries[key] = RepositoryHistoryEntry(name, clock())
        while (entries.size > capacity) {
            val oldest = entries.entries.minByOrNull { it.value.lastUsedAtMillis } ?: break
            entries.remove(oldest.key)
        }
    }

    override suspend fun delete(repository: String) {
        val name = repository.trim()
        if (name.isNotEmpty()) {
            entries.remove(canonicalKey(name))
        }
    }
}

/**
 * The store of the repository history that writes it into the private storage of the app.
 *
 * Standard 1, Stage 3: read and write failures are surfaced explicitly instead of being
 * swallowed as empty lists. Writes are atomic via temporary sibling file, flush/sync, and
 * atomic move. Malformed or unsupported files are preserved before any repair write.
 */
class FileRepositoryHistoryStore(
    private val rootDirectory: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val capacity: Int = DEFAULT_CAPACITY,
) : RepositoryHistoryStore {

    private val ioMutex = Mutex()

    override suspend fun load(): RepositoryHistoryLoad = withContext(dispatcher) {
        ioMutex.withLock {
            readInternal()
        }
    }

    override suspend fun list(): List<RepositoryHistoryEntry> = when (val result = load()) {
        is RepositoryHistoryLoad.Success -> result.entries
        is RepositoryHistoryLoad.NotFound -> emptyList()
        is RepositoryHistoryLoad.Corrupt -> throw RepositoryHistoryException(
            kind = RepositoryHistoryErrorKind.CORRUPT,
            message = result.message,
            preservedPath = result.preservedPath,
        )
        is RepositoryHistoryLoad.UnsupportedVersion -> throw RepositoryHistoryException(
            kind = RepositoryHistoryErrorKind.UNSUPPORTED_VERSION,
            message = result.message,
            preservedPath = result.preservedPath,
        )
        is RepositoryHistoryLoad.IoError -> throw RepositoryHistoryException(
            kind = RepositoryHistoryErrorKind.IO_ERROR,
            message = result.message,
        )
    }

    override suspend fun record(repository: String) = withContext(dispatcher) {
        val name = repository.trim()
        if (name.isEmpty()) {
            return@withContext
        }
        val targetKey = canonicalKey(name)
        ioMutex.withLock {
            val file = historyFile()
            val existing = if (!file.exists()) {
                emptyList()
            } else {
                val rawBytes = try {
                    file.readBytes()
                } catch (failure: IOException) {
                    throw RepositoryHistoryException(
                        kind = RepositoryHistoryErrorKind.IO_ERROR,
                        message = "Repository history could not be read before recording: " + failure.message,
                        cause = failure,
                    )
                }
                when (val decoded = RepositoryHistoryCodec.decode(rawBytes.toString(Charsets.UTF_8))) {
                    is RepositoryHistoryDecodeResult.Success -> normalizeEntries(decoded.entries, capacity)
                    is RepositoryHistoryDecodeResult.Corrupt -> {
                        preserveUnreadableFileStrict(rawBytes, CORRUPT_PREFIX)
                        emptyList()
                    }
                    is RepositoryHistoryDecodeResult.UnsupportedVersion -> {
                        preserveUnreadableFileStrict(rawBytes, UNSUPPORTED_PREFIX)
                        emptyList()
                    }
                }
            }
            val kept = existing
                .filter { canonicalKey(it.repository) != targetKey }
                .sortedByDescending { it.lastUsedAtMillis }
                .take((capacity - 1).coerceAtLeast(0))
            val updated = listOf(RepositoryHistoryEntry(name, clock())) + kept
            writeEntriesAtomic(updated)
        }
    }

    override suspend fun delete(repository: String) = withContext(dispatcher) {
        val name = repository.trim()
        if (name.isEmpty()) {
            return@withContext
        }
        val targetKey = canonicalKey(name)
        ioMutex.withLock {
            val file = historyFile()
            if (!file.exists()) {
                return@withContext
            }
            val rawBytes = try {
                file.readBytes()
            } catch (failure: IOException) {
                throw RepositoryHistoryException(
                    kind = RepositoryHistoryErrorKind.IO_ERROR,
                    message = "Repository history could not be read: " + failure.message,
                    cause = failure,
                )
            }
            val existing = when (val decoded = RepositoryHistoryCodec.decode(rawBytes.toString(Charsets.UTF_8))) {
                is RepositoryHistoryDecodeResult.Success -> decoded.entries
                is RepositoryHistoryDecodeResult.Corrupt -> {
                    val preserved = preserveUnreadableFileBestEffort(rawBytes, CORRUPT_PREFIX)
                    throw RepositoryHistoryException(
                        kind = RepositoryHistoryErrorKind.CORRUPT,
                        message = decoded.reason,
                        preservedPath = preserved,
                    )
                }
                is RepositoryHistoryDecodeResult.UnsupportedVersion -> {
                    val preserved = preserveUnreadableFileBestEffort(rawBytes, UNSUPPORTED_PREFIX)
                    throw RepositoryHistoryException(
                        kind = RepositoryHistoryErrorKind.UNSUPPORTED_VERSION,
                        message = decoded.reason,
                        preservedPath = preserved,
                    )
                }
            }
            val normalized = normalizeEntries(existing, capacity)
            val kept = normalized.filter { canonicalKey(it.repository) != targetKey }
            if (kept.size != existing.size || kept.size != normalized.size) {
                writeEntriesAtomic(kept)
            }
        }
    }

    private fun readInternal(): RepositoryHistoryLoad {
        val file = historyFile()
        if (!file.exists()) {
            return RepositoryHistoryLoad.NotFound
        }
        val rawBytes = try {
            file.readBytes()
        } catch (failure: IOException) {
            return RepositoryHistoryLoad.IoError(
                "Repository history could not be read: " + (failure.message ?: "I/O failure"),
            )
        }
        return when (val decoded = RepositoryHistoryCodec.decode(rawBytes.toString(Charsets.UTF_8))) {
            is RepositoryHistoryDecodeResult.Success ->
                RepositoryHistoryLoad.Success(normalizeEntries(decoded.entries, capacity))

            is RepositoryHistoryDecodeResult.Corrupt -> {
                val preserved = preserveUnreadableFileBestEffort(rawBytes, CORRUPT_PREFIX)
                RepositoryHistoryLoad.Corrupt(decoded.reason, preserved)
            }

            is RepositoryHistoryDecodeResult.UnsupportedVersion -> {
                val preserved = preserveUnreadableFileBestEffort(rawBytes, UNSUPPORTED_PREFIX)
                RepositoryHistoryLoad.UnsupportedVersion(decoded.version, decoded.reason, preserved)
            }
        }
    }

    private fun preserveUnreadableFileBestEffort(rawBytes: ByteArray, prefix: String): String? =
        runCatching { preserveUnreadableFileStrict(rawBytes, prefix) }.getOrNull()

    private fun preserveUnreadableFileStrict(rawBytes: ByteArray, prefix: String): String {
        val parent = historyFile().parentFile
            ?: throw IOException("Repository history parent folder is unavailable.")
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("The folder of the repository history could not be created.")
        }
        val existingMatch = parent.listFiles()
            ?.filter { it.isFile && it.name.startsWith("history.json.$prefix-") }
            ?.sortedByDescending { it.name }
            ?.firstOrNull { candidate ->
                runCatching { candidate.readBytes().contentEquals(rawBytes) }.getOrDefault(false)
            }
        if (existingMatch != null) {
            return existingMatch.absolutePath
        }
        val stamp = clock()
        var candidate = File(parent, "history.json.$prefix-$stamp")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(parent, "history.json.$prefix-$stamp-$suffix")
            suffix += 1
        }
        val temp = File(parent, candidate.name + ".tmp")
        try {
            writeAndSyncBytes(temp, rawBytes)
            moveReplacing(temp, candidate)
            if (!candidate.isFile || candidate.length() != rawBytes.size.toLong()) {
                throw IOException("Preserved repository history could not be verified on disk.")
            }
            return candidate.absolutePath
        } catch (failure: IOException) {
            throw RepositoryHistoryException(
                kind = RepositoryHistoryErrorKind.IO_ERROR,
                message = "Could not preserve unreadable repository history before write: " + failure.message,
                cause = failure,
            )
        } finally {
            if (temp.exists()) {
                temp.delete()
            }
        }
    }

    private fun writeEntriesAtomic(entries: List<RepositoryHistoryEntry>) {
        val file = historyFile()
        val parent = file.parentFile
            ?: throw IOException("Repository history parent folder is unavailable.")
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("The folder of the repository history could not be created.")
        }
        val encoded = Json.write(RepositoryHistoryCodec.toJson(entries)).toByteArray(Charsets.UTF_8)
        val temp = File(parent, "history.json.tmp." + System.nanoTime())
        try {
            writeAndSyncBytes(temp, encoded)
            moveReplacing(temp, file)
        } finally {
            if (temp.exists()) {
                temp.delete()
            }
        }
    }

    private fun writeAndSyncBytes(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { stream ->
            stream.write(bytes)
            stream.flush()
            stream.fd.sync()
        }
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun historyFile(): File = File(File(rootDirectory, "repositories"), "history.json")
}

private fun canonicalKey(repository: String): String = repository.trim().lowercase(Locale.ROOT)

private fun normalizeEntries(
    entries: List<RepositoryHistoryEntry>,
    capacity: Int,
): List<RepositoryHistoryEntry> {
    val deduped = linkedMapOf<String, RepositoryHistoryEntry>()
    for (entry in entries.sortedByDescending { it.lastUsedAtMillis }) {
        val trimmed = entry.repository.trim()
        if (trimmed.isEmpty()) continue
        val key = canonicalKey(trimmed)
        if (!deduped.containsKey(key)) {
            deduped[key] = entry.copy(repository = trimmed)
        }
    }
    return deduped.values.take(capacity)
}

/**
 * Result of decoding a repository history JSON document.
 */
sealed interface RepositoryHistoryDecodeResult {
    data class Success(val entries: List<RepositoryHistoryEntry>) : RepositoryHistoryDecodeResult
    data class Corrupt(val reason: String) : RepositoryHistoryDecodeResult
    data class UnsupportedVersion(val version: Int, val reason: String) : RepositoryHistoryDecodeResult
}

/**
 * The translation of the repository history between the model and the stored document.
 */
object RepositoryHistoryCodec {

    /** Current schema version written to `history.json`. */
    const val CURRENT_VERSION: Int = 1

    /** The document of the history. */
    fun toJson(entries: List<RepositoryHistoryEntry>): JsonValue.Obj = jsonObject(
        "version" to CURRENT_VERSION.toJson(),
        "repositories" to jsonArray(
            entries.map { entry ->
                jsonObject(
                    "repository" to entry.repository.toJson(),
                    "last_used_at_millis" to entry.lastUsedAtMillis.toJson(),
                )
            },
        ),
    )

    /** Strictly parses a JSON document string, distinguishing corruption from unsupported versions. */
    fun decode(rawText: String): RepositoryHistoryDecodeResult {
        if (rawText.isBlank()) {
            return RepositoryHistoryDecodeResult.Corrupt("The repository history file is empty.")
        }
        val parsed = try {
            Json.parse(rawText)
        } catch (failure: Exception) {
            return RepositoryHistoryDecodeResult.Corrupt(
                "The repository history file contains invalid JSON: " + (failure.message ?: "parse error"),
            )
        }
        val root = parsed.asObject()
            ?: return RepositoryHistoryDecodeResult.Corrupt("The repository history root must be a JSON object.")

        val versionField = root.fields["version"]
        if (versionField != null) {
            val versionLong = (versionField as? JsonValue.Num)?.literal?.toLongOrNull()
                ?: return RepositoryHistoryDecodeResult.Corrupt("The repository history version must be an integer.")
            if (versionLong < 1L) {
                return RepositoryHistoryDecodeResult.Corrupt("The repository history version ($versionLong) is invalid.")
            }
            if (versionLong > CURRENT_VERSION.toLong()) {
                return RepositoryHistoryDecodeResult.UnsupportedVersion(
                    version = versionLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    reason = "The repository history uses schema version $versionLong, which is newer than supported version $CURRENT_VERSION.",
                )
            }
        }

        val reposValue = root.fields["repositories"]
            ?: return RepositoryHistoryDecodeResult.Corrupt("The repository history document is missing 'repositories'.")
        val items = (reposValue as? JsonValue.Arr)?.items
            ?: return RepositoryHistoryDecodeResult.Corrupt("The 'repositories' field must be an array.")

        val entries = mutableListOf<RepositoryHistoryEntry>()
        for ((index, item) in items.withIndex()) {
            val obj = item.asObject()
                ?: return RepositoryHistoryDecodeResult.Corrupt("Repository entry $index is not a JSON object.")
            val name = obj.string("repository")?.trim()?.takeIf { it.isNotEmpty() }
                ?: return RepositoryHistoryDecodeResult.Corrupt("Repository entry $index has a missing or blank 'repository'.")
            val lastUsedField = obj.fields["last_used_at_millis"]
            val lastUsed = if (lastUsedField == null) {
                0L
            } else {
                (lastUsedField as? JsonValue.Num)?.literal?.toLongOrNull()
                    ?: return RepositoryHistoryDecodeResult.Corrupt("Repository entry $index has an invalid 'last_used_at_millis'.")
            }
            entries += RepositoryHistoryEntry(
                repository = name,
                lastUsedAtMillis = lastUsed,
            )
        }
        return RepositoryHistoryDecodeResult.Success(entries)
    }

    /**
     * Parses [value] into entries, or returns an empty list when unreadable.
     *
     * Kept for backward compatibility; prefer [decode] for explicit error reporting.
     */
    fun fromJson(value: JsonValue): List<RepositoryHistoryEntry> {
        val root = value.asObject() ?: return emptyList()
        val versionField = root.fields["version"]
        if (versionField != null) {
            val versionLong = (versionField as? JsonValue.Num)?.literal?.toLongOrNull() ?: return emptyList()
            if (versionLong < 1L || versionLong > CURRENT_VERSION.toLong()) return emptyList()
        }
        val items = (root.fields["repositories"] as? JsonValue.Arr)?.items ?: return emptyList()
        return items.mapNotNull { item ->
            val entry = item.asObject() ?: return@mapNotNull null
            val name = entry.string("repository")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            RepositoryHistoryEntry(
                repository = name,
                lastUsedAtMillis = entry.long("last_used_at_millis") ?: 0L,
            )
        }
    }
}

/** The number of repositories the history keeps. */
private const val DEFAULT_CAPACITY: Int = 20

private const val CORRUPT_PREFIX: String = "corrupt"
private const val UNSUPPORTED_PREFIX: String = "unsupported"
