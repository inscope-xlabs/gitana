// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionDraft.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import java.security.MessageDigest
import java.util.Collections
import java.util.LinkedHashMap

/**
 * Lifecycle states of a mutable XGN draft (XGN-07 §3).
 */
enum class DraftState(val terminal: Boolean = false) {
    OPEN,
    COMPLETE,
    PREVIEWED,
    COMMITTED(terminal = true),
    CANCELLED(terminal = true),
    EXPIRED(terminal = true),
    SUPERSEDED(terminal = true),
}

/**
 * One part of a long field. Identifier is stable across replace (XGN-DEC-025).
 *
 * @property id `prt_` + 8 base64url characters, minted on accept.
 * @property payload Decoded UTF-8 bytes of this part.
 */
data class DraftPart(
    val id: String,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DraftPart) return false
        return id == other.id && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = 31 * id.hashCode() + payload.contentHashCode()
}

/**
 * Value of a single draft field: either a short scalar or an ordered list of parts.
 */
sealed class DraftFieldValue {
    data class Scalar(val value: String) : DraftFieldValue()
    data class Parts(val parts: List<DraftPart>) : DraftFieldValue() {
        fun concatenated(): ByteArray {
            val total = parts.sumOf { it.payload.size }
            val out = ByteArray(total)
            var at = 0
            for (p in parts) {
                System.arraycopy(p.payload, 0, out, at, p.payload.size)
                at += p.payload.size
            }
            return out
        }

        fun sizeBytes(): Int = parts.sumOf { it.payload.size }
    }
}

/**
 * Mutable composition object held by the trusted runtime (XGN-07).
 *
 * Standard 1 – Stage 1: holds operation, scalar fields and long-field parts;
 *                       computes a draft digest on preview.
 * Standard 1 – Stage 2: one draft per session; size and part limits enforced;
 *                       state transitions follow the XGN-07 table.
 * Standard 1 – Stage 3: terminal drafts refuse further edits; total bytes and
 *                       per-field limits fail closed; digest is voided on any
 *                       edit after preview.
 *
 * A draft MUST NOT be presented for approval; only the pending envelope is
 * (D-01). Content is discarded on commit, cancel, expiry or restart (D-02, D-04).
 */
class SessionDraft internal constructor(
    val sessionId: String,
    val operation: ToolOperation,
    val createdAtMillis: Long,
    private val fields: LinkedHashMap<String, DraftFieldValue> = LinkedHashMap(),
    var state: DraftState = DraftState.OPEN,
    var lastModifiedMillis: Long = createdAtMillis,
    /** Set only while [state] is [DraftState.PREVIEWED]. Voided on any edit. */
    var digest: String? = null,
    /** File and branch head recorded by the last successful preview (E7). */
    var previewPath: String? = null,
    var previewHeadSha: String? = null,
    var previewFileSha: String? = null,
) {
    fun fieldNames(): Set<String> = Collections.unmodifiableSet(LinkedHashSet(fields.keys))

    fun get(name: String): DraftFieldValue? = fields[name]

    fun sizeBytes(): Int = fields.values.sumOf {
        when (it) {
            is DraftFieldValue.Scalar -> it.value.toByteArray(Charsets.UTF_8).size
            is DraftFieldValue.Parts -> it.sizeBytes()
        }
    }

    fun putScalar(name: String, value: String) {
        requireEditable()
        fields[name] = DraftFieldValue.Scalar(value)
        touch()
    }

    fun unset(name: String) {
        requireEditable()
        fields.remove(name)
        touch()
    }

    fun appendPart(name: String, part: DraftPart) {
        requireEditable()
        val existing = fields[name]
        val next = when (existing) {
            null -> DraftFieldValue.Parts(listOf(part))
            is DraftFieldValue.Parts -> DraftFieldValue.Parts(existing.parts + part)
            is DraftFieldValue.Scalar ->
                throw IllegalStateException("Field $name is scalar; cannot append parts")
        }
        if (next.parts.size > MAX_PARTS_PER_FIELD) {
            throw IllegalArgumentException("Field $name exceeds $MAX_PARTS_PER_FIELD parts")
        }
        fields[name] = next
        touch()
    }

    fun replacePart(name: String, partId: String, payload: ByteArray) {
        requireEditable()
        val existing = fields[name] as? DraftFieldValue.Parts
            ?: throw IllegalStateException("Field $name has no parts")
        val idx = existing.parts.indexOfFirst { it.id == partId }
        if (idx < 0) throw IllegalArgumentException("Unknown part $partId")
        val updated = existing.parts.toMutableList()
        updated[idx] = DraftPart(partId, payload)
        fields[name] = DraftFieldValue.Parts(updated)
        touch()
    }

    /** Marks required fields present; caller supplies the required set for the operation. */
    fun markCompleteIfReady(required: Set<String>) {
        if (state != DraftState.OPEN && state != DraftState.COMPLETE) return
        state = if (required.all { fields.containsKey(it) }) DraftState.COMPLETE else DraftState.OPEN
    }

    fun markPreviewed(digestHex: String, path: String?, headSha: String?, fileSha: String?) {
        check(state == DraftState.OPEN || state == DraftState.COMPLETE || state == DraftState.PREVIEWED) {
            "Cannot preview from $state"
        }
        this.digest = digestHex
        this.previewPath = path
        this.previewHeadSha = headSha
        this.previewFileSha = fileSha
        state = DraftState.PREVIEWED
        lastModifiedMillis = lastModifiedMillis // preview does not extend idle timeout alone
    }

    fun markCommitted() {
        check(state == DraftState.PREVIEWED) { "Commit requires PREVIEWED, was $state" }
        state = DraftState.COMMITTED
        // Content retained only until the pending envelope is built by the caller.
    }

    fun markCancelled() {
        if (state.terminal) return
        state = DraftState.CANCELLED
        fields.clear()
        digest = null
    }

    fun snapshotFields(): Map<String, DraftFieldValue> =
        Collections.unmodifiableMap(LinkedHashMap(fields))

    /** Immutable pre-mutation snapshot for atomic rollback when a command fails validation or limits. */
    internal class Snapshot(
        val fieldsCopy: LinkedHashMap<String, DraftFieldValue>,
        val state: DraftState,
        val lastModifiedMillis: Long,
        val digest: String?,
        val previewPath: String?,
        val previewHeadSha: String?,
        val previewFileSha: String?,
    )

    internal fun captureSnapshot(): Snapshot {
        val copy = LinkedHashMap<String, DraftFieldValue>(fields.size)
        for ((k, v) in fields) {
            copy[k] = when (v) {
                is DraftFieldValue.Scalar -> v
                is DraftFieldValue.Parts -> DraftFieldValue.Parts(
                    v.parts.map { DraftPart(it.id, it.payload.copyOf()) },
                )
            }
        }
        return Snapshot(
            fieldsCopy = copy,
            state = state,
            lastModifiedMillis = lastModifiedMillis,
            digest = digest,
            previewPath = previewPath,
            previewHeadSha = previewHeadSha,
            previewFileSha = previewFileSha,
        )
    }

    internal fun restore(snapshot: Snapshot) {
        fields.clear()
        fields.putAll(snapshot.fieldsCopy)
        state = snapshot.state
        lastModifiedMillis = snapshot.lastModifiedMillis
        digest = snapshot.digest
        previewPath = snapshot.previewPath
        previewHeadSha = snapshot.previewHeadSha
        previewFileSha = snapshot.previewFileSha
    }

    private fun requireEditable() {
        check(state == DraftState.OPEN || state == DraftState.COMPLETE || state == DraftState.PREVIEWED) {
            "Draft is $state and cannot be edited"
        }
        // Any edit after preview voids the digest and returns to OPEN (XGN-07 §3).
        if (state == DraftState.PREVIEWED) {
            digest = null
            previewPath = null
            previewHeadSha = null
            previewFileSha = null
            state = DraftState.OPEN
        }
    }

    private fun touch() {
        // lastModifiedMillis is set by the service with a clock.
    }

    fun withLastModified(millis: Long): SessionDraft {
        lastModifiedMillis = millis
        return this
    }

    companion object {
        const val MAX_DRAFT_BYTES = 65_536
        const val MAX_PARTS_PER_FIELD = 64
        const val MAX_ENCODED_DATA_PER_COMMAND = 2_048
        const val MAX_URL_CHARS = 900
        const val MAX_COMMANDS_PER_SESSION = 512
        const val DRAFT_IDLE_MILLIS = 15 * 60 * 1_000L

        fun computeDigest(operation: ToolOperation, fields: Map<String, DraftFieldValue>): String {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(operation.wireName.toByteArray(Charsets.UTF_8))
            for ((name, value) in fields.toSortedMap()) {
                md.update(name.toByteArray(Charsets.UTF_8))
                when (value) {
                    is DraftFieldValue.Scalar -> md.update(value.value.toByteArray(Charsets.UTF_8))
                    is DraftFieldValue.Parts -> {
                        for (p in value.parts) {
                            md.update(p.id.toByteArray(Charsets.UTF_8))
                            md.update(p.payload)
                        }
                    }
                }
            }
            return md.digest().joinToString("") { b -> "%02x".format(b) }
        }
    }
}
