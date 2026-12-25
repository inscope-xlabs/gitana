package com.inscopexlabs.gitana.bbranch.v31.records

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * One record of the trusted store.
 *
 * The records are the trusted part of the model: they hold the facts that the gates
 * decide on. A record is never edited. A correction is a new record, and the chain of
 * hashes keeps the earlier record and the new one together.
 *
 * @property id the identifier of the record.
 * @property kind the kind of the record.
 * @property payload the content of the record.
 * @property recordedAt when the record was written.
 * @property previousHash the hash of the record before this one.
 * @property hash the hash of this record.
 */
data class TrustedRecord(
    val id: String,
    val kind: String,
    val payload: JsonValue,
    val recordedAt: String,
    val previousHash: String,
    val hash: String,
) {

    /** The canonical form of the record. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "id" to JsonValue.Text(id),
        "kind" to JsonValue.Text(kind),
        "payload" to payload,
        "recorded_at" to JsonValue.Text(recordedAt),
        "previous_hash" to JsonValue.Text(previousHash),
        "hash" to JsonValue.Text(hash),
    )

    companion object {

        /** The hash that the first record of a chain carries. */
        val GENESIS: String = "0".repeat(64)

        /**
         * The hash of a record.
         *
         * The hash covers the identifier, the kind, the payload, the moment and the hash of
         * the record before, so that a changed payload breaks the chain.
         */
        fun hashOf(
            id: String,
            kind: String,
            payload: JsonValue,
            recordedAt: String,
            previousHash: String,
        ): String {
            val body = jsonObject(
                "id" to JsonValue.Text(id),
                "kind" to JsonValue.Text(kind),
                "payload" to payload,
                "recorded_at" to JsonValue.Text(recordedAt),
                "previous_hash" to JsonValue.Text(previousHash),
            )
            return sha256Hex(Json.write(body).toByteArray(Charsets.UTF_8))
        }

        /** Reads a record from its stored form. */
        fun fromJson(value: JsonValue.Obj): TrustedRecord = TrustedRecord(
            id = value.string("id") ?: "",
            kind = value.string("kind") ?: "",
            payload = value.fields["payload"] ?: JsonValue.Null,
            recordedAt = value.string("recorded_at") ?: "",
            previousHash = value.string("previous_hash") ?: GENESIS,
            hash = value.string("hash") ?: "",
        )
    }
}

/**
 * Explicit report of a truncated trailing line in the trusted record store after an incomplete
 * write or crash (`PER-4`).
 *
 * The damaged line is retained on disk and surfaced to callers and operators; it is never
 * silently discarded.
 */
data class TruncatedTrailingLine(
    val lineNumber: Int,
    val rawText: String,
    val reason: String,
    val suspectedTaskId: String? = null,
)

/**
 * Explicit report of an unreadable or non-object line prior to the end of the file.
 */
data class CorruptRecordLine(
    val lineNumber: Int,
    val reason: String,
    val suspectedTaskId: String? = null,
)

/**
 * Structural and cryptographic inspection outcome for a [TrustedRecordStore].
 *
 * Note (`PER-5`): the hash chain detects accidental damage and naive edits (modified payloads,
 * deleted or reordered entries, or truncated crash tails). It is not proof against an actor
 * who controls device storage.
 */
data class TrustedRecordChainInspection(
    val records: List<TrustedRecord>,
    val problems: List<String>,
    val truncatedFinalLine: TruncatedTrailingLine? = null,
    val corruptLines: List<CorruptRecordLine> = emptyList(),
    val brokenFromIndex: Int? = null,
    val brokenRecordIds: Set<String> = emptySet(),
) {
    /** True when every line parsed and every hash link from [TrustedRecord.GENESIS] verified. */
    val isIntact: Boolean
        get() = problems.isEmpty() && truncatedFinalLine == null && corruptLines.isEmpty()

    companion object {
        val EMPTY: TrustedRecordChainInspection = TrustedRecordChainInspection(
            records = emptyList(),
            problems = emptyList(),
        )
    }
}

/**
 * The store of the trusted records (`PER-3`, `PER-5`, `PER-6`).
 *
 * The store is append only and accessed through this port so it can stay local on device or move
 * behind a push broker without changing gates or projections (`PER-6`). Every record carries the
 * hash of the record before it, so that accidental damage or naive edits are detectable by
 * [verifyChain] and [inspectChain] (`PER-5`; not proof against device-storage compromise).
 */
interface TrustedRecordStore {

    /**
     * Appends a record.
     *
     * @return the record that was written.
     */
    fun append(kind: String, payload: JsonValue, recordedAt: String): TrustedRecord

    /** The records of the store, in the order in which they were written. */
    fun all(): List<TrustedRecord>

    /**
     * Checks the chain of the store.
     *
     * @return the problems of the chain; an empty list means that the chain is intact.
     */
    fun verifyChain(): List<String>

    /**
     * Parses and inspects the full store without throwing on truncated trailing lines or
     * broken chain links (`PER-4`).
     */
    fun inspectChain(): TrustedRecordChainInspection = TrustedRecordChain.inspect(all())
}

/**
 * A trusted record store that keeps its records in memory.
 *
 * Useful in tests and in-memory verification; file-backed storage uses [FileTrustedRecordStore].
 */
class InMemoryTrustedRecordStore : TrustedRecordStore {

    private val guard = Any()
    private val records = mutableListOf<TrustedRecord>()

    override fun append(kind: String, payload: JsonValue, recordedAt: String): TrustedRecord = synchronized(guard) {
        val previous = records.lastOrNull()?.hash ?: TrustedRecord.GENESIS
        val id = "rec-" + sha256Hex("$kind$recordedAt$previous".toByteArray(Charsets.UTF_8)).substring(0, 16)
        val hash = TrustedRecord.hashOf(id, kind, payload, recordedAt, previous)
        val record = TrustedRecord(id, kind, payload, recordedAt, previous, hash)
        records += record
        record
    }

    override fun all(): List<TrustedRecord> = synchronized(guard) { records.toList() }

    override fun verifyChain(): List<String> = synchronized(guard) { TrustedRecordChain.verify(records) }

    override fun inspectChain(): TrustedRecordChainInspection = synchronized(guard) { TrustedRecordChain.inspect(records) }
}

/**
 * A trusted record store that keeps its records in a file, one record per line.
 *
 * The file is append only: a record is never rewritten, so the file itself is the audit
 * trail of the task. Standard 1, Stage 3 (`PER-4`): refuses appending onto a damaged or
 * truncated store and surfaces truncated trailing crash lines cleanly in [inspectChain] and
 * [verifyChain] without discarding file contents.
 */
class FileTrustedRecordStore(private val file: File) : TrustedRecordStore {

    override fun append(kind: String, payload: JsonValue, recordedAt: String): TrustedRecord = withStoreLock {
        val inspection = inspectChainUnlocked()
        if (!inspection.isIntact) {
            throw IllegalStateException(
                "Cannot append to a damaged trusted record store: " +
                    (inspection.problems.firstOrNull() ?: "chain integrity check failed."),
            )
        }
        val previous = inspection.records.lastOrNull()?.hash ?: TrustedRecord.GENESIS
        val id = "rec-" + sha256Hex("$kind$recordedAt$previous".toByteArray(Charsets.UTF_8)).substring(0, 16)
        val hash = TrustedRecord.hashOf(id, kind, payload, recordedAt, previous)
        val record = TrustedRecord(id, kind, payload, recordedAt, previous, hash)
        file.parentFile?.mkdirs()
        val line = (Json.write(record.toJson()) + "\n").toByteArray(Charsets.UTF_8)
        FileOutputStream(file, true).use { out ->
            out.write(line)
            out.flush()
            runCatching { out.fd.sync() }
        }
        record
    }

    override fun all(): List<TrustedRecord> = withStoreLock {
        val inspection = inspectChainUnlocked()
        if (inspection.truncatedFinalLine != null) {
            throw IllegalStateException(
                "The final line (line ${inspection.truncatedFinalLine.lineNumber}) of the trusted record store is truncated: " +
                    inspection.truncatedFinalLine.reason,
            )
        }
        if (inspection.corruptLines.isNotEmpty()) {
            val first = inspection.corruptLines.first()
            throw IllegalStateException("Line ${first.lineNumber} of the trusted record store is corrupt: ${first.reason}")
        }
        inspection.records
    }

    override fun verifyChain(): List<String> = inspectChain().problems

    override fun inspectChain(): TrustedRecordChainInspection = withStoreLock { inspectChainUnlocked() }

    private fun inspectChainUnlocked(): TrustedRecordChainInspection {
        if (!file.exists()) {
            return TrustedRecordChainInspection.EMPTY
        }
        val rawLines = file.readLines(Charsets.UTF_8)
        val nonBlankLines = rawLines.withIndex().filter { it.value.isNotBlank() }
        if (nonBlankLines.isEmpty()) {
            return TrustedRecordChainInspection.EMPTY
        }

        val lastNonBlankIdx = nonBlankLines.last().index
        val parsedRecords = mutableListOf<TrustedRecord>()
        val parseProblems = mutableListOf<String>()
        val corruptLines = mutableListOf<CorruptRecordLine>()
        var truncatedFinalLine: TruncatedTrailingLine? = null
        var firstCorruptRecordOrdinal: Int? = null

        for ((lineIndex, rawLine) in nonBlankLines) {
            val lineNumber = lineIndex + 1
            val parsed = runCatching {
                val value = Json.parse(rawLine)
                value.asObject() ?: throw IllegalStateException("A stored record is not a document.")
            }
            if (parsed.isFailure) {
                val reason = parsed.exceptionOrNull()?.message ?: "Malformed record JSON."
                val taskHint = extractTaskIdHint(rawLine)
                if (lineIndex == lastNonBlankIdx) {
                    truncatedFinalLine = TruncatedTrailingLine(
                        lineNumber = lineNumber,
                        rawText = rawLine,
                        reason = reason,
                        suspectedTaskId = taskHint,
                    )
                    parseProblems += "The final line (line $lineNumber) of the trusted record store is truncated or incomplete: $reason"
                } else {
                    if (firstCorruptRecordOrdinal == null) {
                        firstCorruptRecordOrdinal = parsedRecords.size
                    }
                    corruptLines += CorruptRecordLine(
                        lineNumber = lineNumber,
                        reason = reason,
                        suspectedTaskId = taskHint,
                    )
                    parseProblems += "Line $lineNumber of the trusted record store is corrupt: $reason"
                }
            } else {
                val record = TrustedRecord.fromJson(parsed.getOrThrow())
                parsedRecords += record
            }
        }

        val chainInspection = TrustedRecordChain.inspect(parsedRecords)
        val combinedProblems = parseProblems + chainInspection.problems
        val effectiveBrokenFrom = listOfNotNull(firstCorruptRecordOrdinal, chainInspection.brokenFromIndex).minOrNull()
        return TrustedRecordChainInspection(
            records = parsedRecords,
            problems = combinedProblems,
            truncatedFinalLine = truncatedFinalLine,
            corruptLines = corruptLines,
            brokenFromIndex = effectiveBrokenFrom,
            brokenRecordIds = chainInspection.brokenRecordIds,
        )
    }

    private fun extractTaskIdHint(rawLine: String): String? =
        TASK_ID_HINT_REGEX.find(rawLine)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

    private fun <T> withStoreLock(block: () -> T): T {
        val key = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        val monitor = MONITORS.computeIfAbsent(key) { Any() }
        return synchronized(monitor) { block() }
    }

    private companion object {
        val TASK_ID_HINT_REGEX = Regex("\"task_id\"\\s*:\\s*\"([^\"]+)\"")
        val MONITORS = ConcurrentHashMap<String, Any>()
    }
}

/**
 * The check of a chain of trusted records (`PER-4`, `PER-5`).
 *
 * Detects accidental damage and naive edits; does not claim protection against storage-level adversaries.
 */
object TrustedRecordChain {

    /**
     * Checks the chain of records.
     *
     * @return the problems of the chain; an empty list means that the chain is intact.
     */
    fun verify(records: List<TrustedRecord>): List<String> = inspect(records).problems

    /**
     * Checks the chain of records and identifies the first break index and damaged record IDs.
     */
    fun inspect(records: List<TrustedRecord>): TrustedRecordChainInspection {
        val problems = mutableListOf<String>()
        val brokenIds = linkedSetOf<String>()
        var brokenFromIndex: Int? = null
        var previous = TrustedRecord.GENESIS
        records.forEachIndexed { index, record ->
            var recordBroken = false
            if (record.previousHash != previous) {
                problems += "The record " + record.id + " does not follow the record before it."
                recordBroken = true
            }
            val expected = TrustedRecord.hashOf(
                record.id,
                record.kind,
                record.payload,
                record.recordedAt,
                record.previousHash,
            )
            if (expected != record.hash) {
                problems += "The record " + record.id + " does not match its own hash."
                recordBroken = true
            }
            previous = record.hash
            if (index == 0 && record.previousHash != TrustedRecord.GENESIS) {
                problems += "The first record of the chain does not start the chain."
                recordBroken = true
            }
            if (recordBroken) {
                if (brokenFromIndex == null) {
                    brokenFromIndex = index
                }
                if (record.id.isNotBlank()) {
                    brokenIds += record.id
                }
            }
        }
        return TrustedRecordChainInspection(
            records = records,
            problems = problems,
            brokenFromIndex = brokenFromIndex,
            brokenRecordIds = brokenIds,
        )
    }
}
