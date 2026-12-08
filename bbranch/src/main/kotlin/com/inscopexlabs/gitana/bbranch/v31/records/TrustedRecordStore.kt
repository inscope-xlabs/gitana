package com.inscopexlabs.gitana.bbranch.v31.records

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import java.io.File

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
 * The store of the trusted records.
 *
 * The store is append only. Every record carries the hash of the record before it, so that
 * a removed or changed record is detectable by [verifyChain].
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
}

/**
 * A trusted record store that keeps its records in memory.
 *
 * The device uses this store while it builds and freezes a task. The records of a task that
 * leaves the device belong to the store of the broker, which Phase 2 adds.
 */
class InMemoryTrustedRecordStore : TrustedRecordStore {

    private val records = mutableListOf<TrustedRecord>()

    override fun append(kind: String, payload: JsonValue, recordedAt: String): TrustedRecord {
        val previous = records.lastOrNull()?.hash ?: TrustedRecord.GENESIS
        val id = "rec-" + sha256Hex("$kind$recordedAt$previous".toByteArray(Charsets.UTF_8)).substring(0, 16)
        val hash = TrustedRecord.hashOf(id, kind, payload, recordedAt, previous)
        val record = TrustedRecord(id, kind, payload, recordedAt, previous, hash)
        records += record
        return record
    }

    override fun all(): List<TrustedRecord> = records.toList()

    override fun verifyChain(): List<String> = TrustedRecordChain.verify(records)
}

/**
 * A trusted record store that keeps its records in a file, one record per line.
 *
 * The file is append only: a record is never rewritten, so the file itself is the audit
 * trail of the task.
 */
class FileTrustedRecordStore(private val file: File) : TrustedRecordStore {

    override fun append(kind: String, payload: JsonValue, recordedAt: String): TrustedRecord {
        val previous = all().lastOrNull()?.hash ?: TrustedRecord.GENESIS
        val id = "rec-" + sha256Hex("$kind$recordedAt$previous".toByteArray(Charsets.UTF_8)).substring(0, 16)
        val hash = TrustedRecord.hashOf(id, kind, payload, recordedAt, previous)
        val record = TrustedRecord(id, kind, payload, recordedAt, previous, hash)
        file.parentFile?.mkdirs()
        file.appendText(Json.write(record.toJson()) + "\n", Charsets.UTF_8)
        return record
    }

    override fun all(): List<TrustedRecord> {
        if (!file.exists()) {
            return emptyList()
        }
        return file.readLines(Charsets.UTF_8)
            .filter { line -> line.isNotBlank() }
            .map { line ->
                val parsed = Json.parse(line)
                val object_ = parsed as? JsonValue.Obj
                    ?: throw IllegalStateException("A stored record is not a document.")
                TrustedRecord.fromJson(object_)
            }
    }

    override fun verifyChain(): List<String> = TrustedRecordChain.verify(all())
}

/**
 * The check of a chain of trusted records.
 */
object TrustedRecordChain {

    /**
     * Checks the chain of records.
     *
     * @return the problems of the chain; an empty list means that the chain is intact.
     */
    fun verify(records: List<TrustedRecord>): List<String> {
        val problems = mutableListOf<String>()
        var previous = TrustedRecord.GENESIS
        records.forEachIndexed { index, record ->
            if (record.previousHash != previous) {
                problems += "The record " + record.id + " does not follow the record before it."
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
            }
            previous = record.hash
            if (index == 0 && record.previousHash != TrustedRecord.GENESIS) {
                problems += "The first record of the chain does not start the chain."
            }
        }
        return problems
    }
}
