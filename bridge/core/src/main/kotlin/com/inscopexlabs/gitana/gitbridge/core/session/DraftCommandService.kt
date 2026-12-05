// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/DraftCommandService.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Why a command was refused.
 */
enum class CommandRejection {
    SESSION_NOT_ACTIVE,
    SESSION_LOCKED,
    SEQ_INVALID,
    SEQ_MISSING,
    STATE_INVALID,
    LIMIT_EXCEEDED,
    UNKNOWN_OPERATION,
    UNKNOWN_FIELD,
    UNKNOWN_PART,
    NO_DRAFT,
    DRAFT_EXISTS,
    UNRESOLVED_REQUEST,
    BUDGET_EXHAUSTED,
    VALIDATION_FAILED,
    DIGEST_MISMATCH,
}

/**
 * Snapshot of target repository head and file SHA for preview → commit integrity checks (E7).
 */
data class DraftTargetState(
    val branchHeadSha: String?,
    val fileSha: String?,
)

/**
 * Port for reading the live target branch head and file SHA at preview and re-checking at commit.
 */
fun interface DraftTargetStatePort {
    fun readState(session: Session, normalizedPath: String?): DraftTargetState
}

/**
 * Port for dispatching committed draft content into the request pipeline / bridge service.
 * Returns true if dispatch was accepted/initiated, false otherwise.
 */
fun interface DraftCommitDispatcher {
    fun dispatch(
        session: Session,
        operation: ToolOperation,
        digestHex: String,
        normalizedPath: String?,
        committedContent: Map<String, DraftFieldValue>,
    ): Boolean
}

/**
 * Result of parsing and validating an encoded navigation command URL / query string.
 */
sealed class CommandParseResult {
    data class Parsed(
        val command: String,
        val seq: Int?,
        val op: String?,
        val field: String?,
        val value: String?,
        val enc: String?,
        val data: String?,
        val part: String?,
        val hash: String?,
        val page: Int?,
    ) : CommandParseResult()

    data class Rejected(
        val errorCode: ErrorCode,
        val reason: String,
        val kind: CommandRejection,
    ) : CommandParseResult()
}

/**
 * Outcome of handling one agent command on the phone-side draft surface (E7).
 */
sealed class CommandResult {
    /**
     * Command accepted. [nextSeq] is the value the next accepted command must carry.
     * [panelHint] is a short LAST-block line for the surface map.
     */
    data class Accepted(
        val nextSeq: Int,
        val panelHint: String,
        val draft: SessionDraft? = null,
        val previewDigest: String? = null,
        val committedContent: Map<String, DraftFieldValue>? = null,
    ) : CommandResult()

    data class Refused(
        val errorCode: ErrorCode,
        val reason: String,
        val kind: CommandRejection,
        /** Sequence does not advance on refusal (XGN-28 Q-A3). */
        val nextSeq: Int,
    ) : CommandResult()
}

/**
 * Phone-side handler for the navigation command set (E7, XGN-07, XGN-28).
 *
 * Commands: `new`, `set`, `append`, `replace`, `unset`, `preview`, `show`,
 * `commit`, `cancel`, `status`.
 *
 * Rules enforced:
 * - Per-session synchronization so concurrent same-session commands are serialized while distinct
 *   sessions remain independent.
 * - Atomic snapshot rollback on refused mutations so failed commands have zero state side effects.
 * - One open draft and one unresolved request per session.
 * - 64 KB total draft (UTF-8), 2 KB encoded/decoded data per command (UTF-8), 900 character URL,
 *   512 commands per session, and integer-overflow protection on `seq`.
 * - Per-session `seq` advances only on accepted mutating commands (`status`, `show`, `preview` do not advance `seq`).
 * - `preview` records sizes, normalized path, digest, and live branch head / file SHA.
 * - `commit` recomputes digest and re-verifies branch head / file SHA before dispatching exact content.
 * - Agent-written content is fail-closed (`{ false }`) unless explicitly opted in via [agentContentEnabled].
 * - No command cancels a committed request (E7).
 */
class DraftCommandService(
    private val clock: ClockPort,
    private val agentContentEnabled: (sessionId: String) -> Boolean = { false },
    private val requiredFieldsFor: (ToolOperation) -> Set<String> = { op ->
        when (op) {
            ToolOperation.WRITE_FILE -> setOf("path", "content")
            ToolOperation.CREATE_PULL_REQUEST -> setOf("title", "head")
            ToolOperation.CREATE_BRANCH -> setOf("name")
            ToolOperation.DELETE_FILE -> setOf("path")
            ToolOperation.READ_FILE -> setOf("path")
            ToolOperation.LIST_BRANCHES -> emptySet()
        }
    },
    private val partIds: () -> String = {
        val bytes = ByteArray(6)
        SecureRandom().nextBytes(bytes)
        "prt_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    },
    private val targetStatePort: DraftTargetStatePort? = null,
    private val commitDispatcher: DraftCommitDispatcher? = null,
) {

    private class SessionCommandState(
        var nextSeq: Int = 1,
        var commandsAccepted: Int = 0,
        var draft: SessionDraft? = null,
        /** True while a committed request is awaiting operator decision / dispatch. */
        var unresolvedRequest: Boolean = false,
    )

    private val states = ConcurrentHashMap<String, SessionCommandState>()

    /**
     * Parses and executes a URL or query string through strict validation before [handle].
     */
    fun handleUrl(
        session: Session,
        urlOrQuery: String,
    ): CommandResult {
        val state = states.getOrPut(session.id) { SessionCommandState() }
        synchronized(state) {
            return when (val parsed = parseUrlQuery(urlOrQuery)) {
                is CommandParseResult.Rejected ->
                    refuse(state, parsed.errorCode, parsed.reason, parsed.kind)
                is CommandParseResult.Parsed ->
                    handleLocked(
                        session = session,
                        state = state,
                        command = parsed.command,
                        seq = parsed.seq,
                        op = parsed.op,
                        field = parsed.field,
                        value = parsed.value,
                        enc = parsed.enc,
                        data = parsed.data,
                        part = parsed.part,
                        hash = parsed.hash,
                        page = parsed.page,
                    )
            }
        }
    }

    /**
     * Parses a navigation URL or query string under strict rules:
     * - Total URL length <= [SessionDraft.MAX_URL_CHARS] (900).
     * - No duplicate keys, no unknown parameter keys.
     * - Strict RFC 3986 percent-encoding (`%XX` hex; `+` stays `+`, `%20` decodes to space).
     * - Encoded and decoded parameter byte lengths checked in UTF-8.
     * - Refusal reasons never echo parameter values.
     */
    fun parseUrlQuery(urlOrQuery: String): CommandParseResult {
        if (urlOrQuery.length > SessionDraft.MAX_URL_CHARS) {
            return CommandParseResult.Rejected(
                ErrorCode.PAYLOAD_TOO_LARGE,
                "Command URL exceeds length limit.",
                CommandRejection.LIMIT_EXCEEDED,
            )
        }
        val queryPart = when {
            urlOrQuery.contains('?') -> urlOrQuery.substringAfter('?')
            else -> urlOrQuery
        }.trimStart('&')

        if (queryPart.isEmpty()) {
            return CommandParseResult.Rejected(
                ErrorCode.VALIDATION_FAILED,
                "Empty command query.",
                CommandRejection.VALIDATION_FAILED,
            )
        }

        val params = LinkedHashMap<String, String>()
        val rawSegments = queryPart.split('&')
        for (segment in rawSegments) {
            if (segment.isEmpty()) {
                return CommandParseResult.Rejected(
                    ErrorCode.VALIDATION_FAILED,
                    "Malformed empty query segment.",
                    CommandRejection.VALIDATION_FAILED,
                )
            }
            val eqIdx = segment.indexOf('=')
            if (eqIdx <= 0) {
                return CommandParseResult.Rejected(
                    ErrorCode.VALIDATION_FAILED,
                    "Malformed query parameter.",
                    CommandRejection.VALIDATION_FAILED,
                )
            }
            val rawKey = segment.substring(0, eqIdx)
            val rawValue = segment.substring(eqIdx + 1)

            val decodedKey = percentDecodeStrict(rawKey)
                ?: return CommandParseResult.Rejected(
                    ErrorCode.VALIDATION_FAILED,
                    "Malformed percent-encoding in parameter name.",
                    CommandRejection.VALIDATION_FAILED,
                )
            if (decodedKey !in ALLOWED_QUERY_PARAMS) {
                return CommandParseResult.Rejected(
                    ErrorCode.VALIDATION_FAILED,
                    "Unknown command parameter.",
                    CommandRejection.VALIDATION_FAILED,
                )
            }
            if (params.containsKey(decodedKey)) {
                return CommandParseResult.Rejected(
                    ErrorCode.VALIDATION_FAILED,
                    "Duplicate command parameter.",
                    CommandRejection.VALIDATION_FAILED,
                )
            }
            if (rawValue.toByteArray(Charsets.UTF_8).size > SessionDraft.MAX_ENCODED_DATA_PER_COMMAND) {
                return CommandParseResult.Rejected(
                    ErrorCode.PAYLOAD_TOO_LARGE,
                    "Encoded parameter exceeds per-command byte limit.",
                    CommandRejection.LIMIT_EXCEEDED,
                )
            }
            val decodedValue = percentDecodeStrict(rawValue)
                ?: return CommandParseResult.Rejected(
                    ErrorCode.VALIDATION_FAILED,
                    "Malformed percent-encoding in parameter value.",
                    CommandRejection.VALIDATION_FAILED,
                )
            params[decodedKey] = decodedValue
        }

        val cmd = params["cmd"]
            ?: return CommandParseResult.Rejected(
                ErrorCode.VALIDATION_FAILED,
                "Missing required command parameter.",
                CommandRejection.VALIDATION_FAILED,
            )
        if (cmd !in SUPPORTED_COMMANDS) {
            return CommandParseResult.Rejected(
                ErrorCode.VALIDATION_FAILED,
                "Unknown command.",
                CommandRejection.VALIDATION_FAILED,
            )
        }

        val seqStr = params["seq"]
        val seq = if (seqStr != null) {
            seqStr.toIntOrNull()?.takeIf { it > 0 }
                ?: return CommandParseResult.Rejected(
                    ErrorCode.VALIDATION_FAILED,
                    "Invalid sequence parameter.",
                    CommandRejection.SEQ_INVALID,
                )
        } else {
            null
        }

        val pageStr = params["page"]
        val page = if (pageStr != null) {
            pageStr.toIntOrNull()?.takeIf { it >= 1 }
                ?: return CommandParseResult.Rejected(
                    ErrorCode.VALIDATION_FAILED,
                    "Invalid page parameter.",
                    CommandRejection.VALIDATION_FAILED,
                )
        } else {
            null
        }

        val enc = params["enc"]
        if (enc != null && enc !in SUPPORTED_ENCODINGS) {
            return CommandParseResult.Rejected(
                ErrorCode.VALIDATION_FAILED,
                "Unsupported payload encoding.",
                CommandRejection.VALIDATION_FAILED,
            )
        }

        // Check UTF-8 byte bounds on payload-carrying query parameters cleanly during parse as well.
        params["value"]?.let { v ->
            if (v.toByteArray(Charsets.UTF_8).size > SessionDraft.MAX_ENCODED_DATA_PER_COMMAND) {
                return CommandParseResult.Rejected(
                    ErrorCode.PAYLOAD_TOO_LARGE,
                    "Decoded value exceeds per-command byte limit.",
                    CommandRejection.LIMIT_EXCEEDED,
                )
            }
        }
        params["data"]?.let { d ->
            val decodedBytes = decodeData(enc, d)
                ?: return CommandParseResult.Rejected(
                    ErrorCode.VALIDATION_FAILED,
                    "Invalid data payload for encoding.",
                    CommandRejection.VALIDATION_FAILED,
                )
            if (decodedBytes.size > SessionDraft.MAX_ENCODED_DATA_PER_COMMAND) {
                return CommandParseResult.Rejected(
                    ErrorCode.PAYLOAD_TOO_LARGE,
                    "Decoded data exceeds per-command byte limit.",
                    CommandRejection.LIMIT_EXCEEDED,
                )
            }
        }

        return CommandParseResult.Parsed(
            command = cmd,
            seq = seq,
            op = params["op"],
            field = params["field"],
            value = params["value"],
            enc = enc,
            data = params["data"],
            part = params["part"],
            hash = params["hash"],
            page = page,
        )
    }

    /**
     * Handles one command. [session] must already be resolved and active for
     * mutation commands; LOCKED sessions may only call `status`.
     *
     * @param seq Required for every mutating command; ignored for `status`.
     * @param data Encoded payload for append/replace (max 2048 bytes).
     */
    fun handle(
        session: Session,
        command: String,
        seq: Int? = null,
        op: String? = null,
        field: String? = null,
        value: String? = null,
        enc: String? = null,
        data: String? = null,
        part: String? = null,
        hash: String? = null,
        page: Int? = null,
    ): CommandResult {
        val state = states.getOrPut(session.id) { SessionCommandState() }
        synchronized(state) {
            return handleLocked(
                session = session,
                state = state,
                command = command,
                seq = seq,
                op = op,
                field = field,
                value = value,
                enc = enc,
                data = data,
                part = part,
                hash = hash,
                page = page,
            )
        }
    }

    private fun handleLocked(
        session: Session,
        state: SessionCommandState,
        command: String,
        seq: Int?,
        op: String?,
        field: String?,
        value: String?,
        enc: String?,
        data: String?,
        part: String?,
        hash: String?,
        page: Int?,
    ): CommandResult {
        expireIdleDraft(state)

        return when (command) {
            "status" -> status(session, state)
            "new" -> newDraft(session, state, seq, op)
            "set" -> setField(session, state, seq, field, value)
            "append" -> appendField(session, state, seq, field, enc, data)
            "replace" -> replaceField(session, state, seq, part, enc, data)
            "unset" -> unsetField(session, state, seq, field)
            "preview" -> preview(session, state, seq)
            "show" -> show(session, state, seq, field, page)
            "commit" -> commit(session, state, seq, hash)
            "cancel" -> cancel(session, state, seq)
            else -> refuse(
                state,
                ErrorCode.VALIDATION_FAILED,
                "Unknown command.",
                CommandRejection.VALIDATION_FAILED,
            )
        }
    }

    /** Test / operator visibility into the open draft. */
    fun currentDraft(sessionId: String): SessionDraft? {
        val state = states[sessionId] ?: return null
        return synchronized(state) { state.draft }
    }

    fun nextSeq(sessionId: String): Int {
        val state = states[sessionId] ?: return 1
        return synchronized(state) { state.nextSeq }
    }

    fun commandsAccepted(sessionId: String): Int {
        val state = states[sessionId] ?: return 0
        return synchronized(state) { state.commandsAccepted }
    }

    fun remainingBudget(sessionId: String): Int {
        val state = states[sessionId] ?: return SessionDraft.MAX_COMMANDS_PER_SESSION
        return synchronized(state) {
            (SessionDraft.MAX_COMMANDS_PER_SESSION - state.commandsAccepted).coerceAtLeast(0)
        }
    }

    internal fun setNextSeqForTesting(sessionId: String, value: Int) {
        val state = states.getOrPut(sessionId) { SessionCommandState() }
        synchronized(state) {
            state.nextSeq = value
        }
    }

    // --- commands ----------------------------------------------------------------

    private fun status(session: Session, state: SessionCommandState): CommandResult {
        val draft = state.draft
        val hint = when {
            session.state == SessionState.AWAITING_PIN || session.state == SessionState.CREATED ->
                "pairing pending"
            draft == null -> "no open draft"
            else -> "draft ${draft.state} op=${draft.operation.wireName}"
        }
        // status does not advance seq and does not consume a capability (XGN-28 #8).
        return CommandResult.Accepted(nextSeq = state.nextSeq, panelHint = "ok: status — $hint")
    }

    private fun newDraft(
        session: Session,
        state: SessionCommandState,
        seq: Int?,
        opName: String?,
    ): CommandResult {
        val gate = mutationGate(session, state, seq) ?: return gateRefused(session, state, seq)
        if (state.draft != null && state.draft?.state?.terminal != true) {
            return refuse(state, ErrorCode.CONFLICT, "A draft is already open.", CommandRejection.DRAFT_EXISTS)
        }
        if (state.unresolvedRequest) {
            return refuse(
                state,
                ErrorCode.CONFLICT,
                "An unresolved request is still open.",
                CommandRejection.UNRESOLVED_REQUEST,
            )
        }
        val op = parseOperation(opName)
            ?: return refuse(
                state,
                ErrorCode.VALIDATION_FAILED,
                "Unknown or missing operation.",
                CommandRejection.UNKNOWN_OPERATION,
            )
        if (op !in session.grant.operations) {
            return refuse(
                state,
                ErrorCode.POLICY_DENIED,
                "Operation is outside the grant.",
                CommandRejection.UNKNOWN_OPERATION,
            )
        }
        if (!agentContentEnabled(session.id) && needsAgentContent(op)) {
            return refuse(
                state,
                ErrorCode.FORBIDDEN,
                "Agent-written content is not enabled for this session.",
                CommandRejection.VALIDATION_FAILED,
            )
        }
        val now = clock.nowMillis()
        val draft = SessionDraft(
            sessionId = session.id,
            operation = op,
            createdAtMillis = now,
        ).withLastModified(now)
        state.draft = draft
        return accept(state, "ok: new op=${op.wireName} seq=${gate.seq}", draft)
    }

    private fun setField(
        session: Session,
        state: SessionCommandState,
        seq: Int?,
        field: String?,
        value: String?,
    ): CommandResult {
        val gate = mutationGate(session, state, seq) ?: return gateRefused(session, state, seq)
        val draft = requireEditableDraft(state)
            ?: return refuse(state, ErrorCode.VALIDATION_FAILED, "No editable draft.", CommandRejection.NO_DRAFT)
        if (field.isNullOrBlank()) {
            return refuse(state, ErrorCode.VALIDATION_FAILED, "Field name required.", CommandRejection.UNKNOWN_FIELD)
        }
        if (field !in allowedFieldsFor(draft.operation)) {
            return refuse(state, ErrorCode.VALIDATION_FAILED, "Unknown draft field.", CommandRejection.UNKNOWN_FIELD)
        }
        val v = value ?: ""
        if (v.toByteArray(Charsets.UTF_8).size > SessionDraft.MAX_ENCODED_DATA_PER_COMMAND) {
            return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Value exceeds per-command limit.", CommandRejection.LIMIT_EXCEEDED)
        }
        val snapshot = draft.captureSnapshot()
        try {
            draft.putScalar(field, v)
            draft.withLastModified(clock.nowMillis())
            draft.markCompleteIfReady(requiredFieldsFor(draft.operation))
            if (draft.sizeBytes() > SessionDraft.MAX_DRAFT_BYTES) {
                draft.restore(snapshot)
                return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Draft exceeds 64 KB.", CommandRejection.LIMIT_EXCEEDED)
            }
        } catch (_: Exception) {
            draft.restore(snapshot)
            return refuse(state, ErrorCode.VALIDATION_FAILED, "Field update failed.", CommandRejection.VALIDATION_FAILED)
        }
        return accept(state, "ok: set field=$field seq=${gate.seq}", draft)
    }

    private fun appendField(
        session: Session,
        state: SessionCommandState,
        seq: Int?,
        field: String?,
        enc: String?,
        data: String?,
    ): CommandResult {
        val gate = mutationGate(session, state, seq) ?: return gateRefused(session, state, seq)
        val draft = requireEditableDraft(state)
            ?: return refuse(state, ErrorCode.VALIDATION_FAILED, "No editable draft.", CommandRejection.NO_DRAFT)
        if (field.isNullOrBlank()) {
            return refuse(state, ErrorCode.VALIDATION_FAILED, "Field name required.", CommandRejection.UNKNOWN_FIELD)
        }
        if (field !in allowedFieldsFor(draft.operation)) {
            return refuse(state, ErrorCode.VALIDATION_FAILED, "Unknown draft field.", CommandRejection.UNKNOWN_FIELD)
        }
        if (data != null && data.toByteArray(Charsets.UTF_8).size > SessionDraft.MAX_ENCODED_DATA_PER_COMMAND) {
            return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Encoded data exceeds per-command limit.", CommandRejection.LIMIT_EXCEEDED)
        }
        val payload = decodeData(enc, data)
            ?: return refuse(state, ErrorCode.VALIDATION_FAILED, "Invalid or missing data.", CommandRejection.VALIDATION_FAILED)
        if (payload.size > SessionDraft.MAX_ENCODED_DATA_PER_COMMAND) {
            return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Data exceeds per-command limit.", CommandRejection.LIMIT_EXCEEDED)
        }
        val snapshot = draft.captureSnapshot()
        try {
            val part = DraftPart(partIds(), payload)
            draft.appendPart(field, part)
            draft.withLastModified(clock.nowMillis())
            draft.markCompleteIfReady(requiredFieldsFor(draft.operation))
            if (draft.sizeBytes() > SessionDraft.MAX_DRAFT_BYTES) {
                draft.restore(snapshot)
                return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Draft exceeds 64 KB.", CommandRejection.LIMIT_EXCEEDED)
            }
        } catch (_: Exception) {
            draft.restore(snapshot)
            return refuse(state, ErrorCode.VALIDATION_FAILED, "Append failed.", CommandRejection.VALIDATION_FAILED)
        }
        return accept(state, "ok: append field=$field seq=${gate.seq}", draft)
    }

    private fun replaceField(
        session: Session,
        state: SessionCommandState,
        seq: Int?,
        partId: String?,
        enc: String?,
        data: String?,
    ): CommandResult {
        val gate = mutationGate(session, state, seq) ?: return gateRefused(session, state, seq)
        val draft = requireEditableDraft(state)
            ?: return refuse(state, ErrorCode.VALIDATION_FAILED, "No editable draft.", CommandRejection.NO_DRAFT)
        if (partId.isNullOrBlank()) {
            return refuse(state, ErrorCode.VALIDATION_FAILED, "Part id required.", CommandRejection.UNKNOWN_PART)
        }
        if (data != null && data.toByteArray(Charsets.UTF_8).size > SessionDraft.MAX_ENCODED_DATA_PER_COMMAND) {
            return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Encoded data exceeds per-command limit.", CommandRejection.LIMIT_EXCEEDED)
        }
        val payload = decodeData(enc, data)
            ?: return refuse(state, ErrorCode.VALIDATION_FAILED, "Invalid or missing data.", CommandRejection.VALIDATION_FAILED)
        if (payload.size > SessionDraft.MAX_ENCODED_DATA_PER_COMMAND) {
            return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Data exceeds per-command limit.", CommandRejection.LIMIT_EXCEEDED)
        }
        // Locate the field that owns this part.
        val owner = draft.fieldNames().firstOrNull { name ->
            val v = draft.get(name)
            v is DraftFieldValue.Parts && v.parts.any { it.id == partId }
        } ?: return refuse(state, ErrorCode.NOT_FOUND, "Unknown part.", CommandRejection.UNKNOWN_PART)
        val snapshot = draft.captureSnapshot()
        try {
            draft.replacePart(owner, partId, payload)
            draft.withLastModified(clock.nowMillis())
            if (draft.sizeBytes() > SessionDraft.MAX_DRAFT_BYTES) {
                draft.restore(snapshot)
                return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Draft exceeds 64 KB.", CommandRejection.LIMIT_EXCEEDED)
            }
        } catch (_: Exception) {
            draft.restore(snapshot)
            return refuse(state, ErrorCode.VALIDATION_FAILED, "Replace failed.", CommandRejection.VALIDATION_FAILED)
        }
        return accept(state, "ok: replace part=$partId seq=${gate.seq}", draft)
    }

    private fun unsetField(
        session: Session,
        state: SessionCommandState,
        seq: Int?,
        field: String?,
    ): CommandResult {
        val gate = mutationGate(session, state, seq) ?: return gateRefused(session, state, seq)
        val draft = requireEditableDraft(state)
            ?: return refuse(state, ErrorCode.VALIDATION_FAILED, "No editable draft.", CommandRejection.NO_DRAFT)
        if (field.isNullOrBlank()) {
            return refuse(state, ErrorCode.VALIDATION_FAILED, "Field name required.", CommandRejection.UNKNOWN_FIELD)
        }
        if (field !in allowedFieldsFor(draft.operation)) {
            return refuse(state, ErrorCode.VALIDATION_FAILED, "Unknown draft field.", CommandRejection.UNKNOWN_FIELD)
        }
        draft.unset(field)
        draft.withLastModified(clock.nowMillis())
        draft.markCompleteIfReady(requiredFieldsFor(draft.operation))
        return accept(state, "ok: unset field=$field seq=${gate.seq}", draft)
    }

    private fun preview(
        session: Session,
        state: SessionCommandState,
        seq: Int?,
    ): CommandResult {
        val gate = mutationGate(session, state, seq) ?: return gateRefused(session, state, seq)
        val draft = requireEditableDraft(state)
            ?: return refuse(state, ErrorCode.VALIDATION_FAILED, "No editable draft.", CommandRejection.NO_DRAFT)
        val required = requiredFieldsFor(draft.operation)
        if (!required.all { draft.get(it) != null }) {
            return refuse(
                state,
                ErrorCode.VALIDATION_FAILED,
                "Required fields are missing.",
                CommandRejection.VALIDATION_FAILED,
            )
        }
        val rawPath = when (val p = draft.get("path")) {
            is DraftFieldValue.Scalar -> p.value
            else -> null
        }
        val normalizedPath = rawPath?.let { path ->
            normalizePath(path) ?: return refuse(
                state,
                ErrorCode.VALIDATION_FAILED,
                "Invalid path.",
                CommandRejection.VALIDATION_FAILED,
            )
        }
        val targetState = targetStatePort?.readState(session, normalizedPath)
        val headSha = targetState?.branchHeadSha ?: session.grant.taskCommitSha.ifEmpty { session.grant.baseSha }
        val fileSha = targetState?.fileSha

        val digest = SessionDraft.computeDigest(draft.operation, draft.snapshotFields())
        draft.markPreviewed(
            digestHex = digest,
            path = normalizedPath,
            headSha = headSha,
            fileSha = fileSha,
        )
        val sizes = draft.fieldNames().joinToString(",") { name ->
            val v = draft.get(name)
            val n = when (v) {
                is DraftFieldValue.Scalar -> v.value.toByteArray(Charsets.UTF_8).size
                is DraftFieldValue.Parts -> v.sizeBytes()
                null -> 0
            }
            "$name=$n"
        }
        // preview does not advance sequence (read-only capture of draft state).
        return CommandResult.Accepted(
            nextSeq = state.nextSeq,
            panelHint = "ok: preview digest=${digest.take(12)}… sizes=[$sizes] path=${normalizedPath ?: "-"} seq=${gate.seq}",
            draft = draft,
            previewDigest = digest,
        )
    }

    private fun show(
        session: Session,
        state: SessionCommandState,
        seq: Int?,
        field: String?,
        page: Int?,
    ): CommandResult {
        val gate = mutationGate(session, state, seq) ?: return gateRefused(session, state, seq)
        val draft = state.draft
            ?: return refuse(state, ErrorCode.VALIDATION_FAILED, "No draft.", CommandRejection.NO_DRAFT)
        val name = field ?: draft.fieldNames().firstOrNull()
            ?: return CommandResult.Accepted(
                nextSeq = state.nextSeq,
                panelHint = "ok: show (empty) seq=${gate.seq}",
                draft = draft,
            )
        val value = draft.get(name)
        val summary = when (value) {
            is DraftFieldValue.Scalar -> "scalar ${value.value.length} chars"
            is DraftFieldValue.Parts -> "parts=${value.parts.size} bytes=${value.sizeBytes()}"
            null -> "missing"
        }
        // Do not advance seq for show (read of draft content).
        return CommandResult.Accepted(
            nextSeq = state.nextSeq,
            panelHint = "ok: show field=$name $summary",
            draft = draft,
        )
    }

    private fun commit(
        session: Session,
        state: SessionCommandState,
        seq: Int?,
        hash: String?,
    ): CommandResult {
        val gate = mutationGate(session, state, seq) ?: return gateRefused(session, state, seq)
        val draft = state.draft
        if (draft == null || draft.state != DraftState.PREVIEWED) {
            return refuse(
                state,
                ErrorCode.VALIDATION_FAILED,
                "Commit requires a PREVIEWED draft.",
                CommandRejection.STATE_INVALID,
            )
        }
        if (state.unresolvedRequest) {
            return refuse(
                state,
                ErrorCode.CONFLICT,
                "An unresolved request is still open.",
                CommandRejection.UNRESOLVED_REQUEST,
            )
        }
        val content = draft.snapshotFields()
        val recomputedDigest = SessionDraft.computeDigest(draft.operation, content)
        if (hash.isNullOrBlank() || hash != draft.digest || hash != recomputedDigest) {
            return refuse(
                state,
                ErrorCode.VALIDATION_FAILED,
                "Commit digest mismatch or missing.",
                CommandRejection.DIGEST_MISMATCH,
            )
        }
        if (targetStatePort != null) {
            val currentTarget = targetStatePort.readState(session, draft.previewPath)
            if (currentTarget.branchHeadSha != draft.previewHeadSha ||
                currentTarget.fileSha != draft.previewFileSha
            ) {
                return refuse(
                    state,
                    ErrorCode.CONFLICT,
                    "Target branch head or file changed since preview.",
                    CommandRejection.STATE_INVALID,
                )
            }
        }
        if (commitDispatcher != null) {
            val dispatched = commitDispatcher.dispatch(
                session = session,
                operation = draft.operation,
                digestHex = recomputedDigest,
                normalizedPath = draft.previewPath,
                committedContent = content,
            )
            if (!dispatched) {
                return refuse(
                    state,
                    ErrorCode.INTERNAL,
                    "Commit dispatch was refused.",
                    CommandRejection.STATE_INVALID,
                )
            }
        }

        draft.markCommitted()
        state.unresolvedRequest = true
        return accept(
            state = state,
            hint = "ok: commit digest=${recomputedDigest.take(12)}… seq=${gate.seq}",
            draft = draft,
            previewDigest = recomputedDigest,
            committedContent = content,
        )
    }

    private fun cancel(
        session: Session,
        state: SessionCommandState,
        seq: Int?,
    ): CommandResult {
        val gate = mutationGate(session, state, seq) ?: return gateRefused(session, state, seq)
        val draft = state.draft
        if (draft == null) {
            // cancel with no draft is a no-op success (HUB cancel).
            return accept(state, "ok: cancel (noop) seq=${gate.seq}", null)
        }
        if (draft.state == DraftState.COMMITTED) {
            // No command cancels a committed request (E7).
            return refuse(
                state,
                ErrorCode.CONFLICT,
                "A committed request cannot be cancelled by command.",
                CommandRejection.STATE_INVALID,
            )
        }
        draft.markCancelled()
        state.draft = null
        return accept(state, "ok: cancel seq=${gate.seq}", null)
    }

    // --- gates and helpers -------------------------------------------------------

    private data class Gate(val seq: Int)

    private fun mutationGate(session: Session, state: SessionCommandState, seq: Int?): Gate? {
        if (session.state.terminal) return null
        if (session.state == SessionState.AWAITING_PIN || session.state == SessionState.CREATED) return null
        if (session.state != SessionState.ACTIVE) return null
        if (state.nextSeq == Int.MAX_VALUE) return null
        if (state.commandsAccepted >= SessionDraft.MAX_COMMANDS_PER_SESSION) return null
        if (seq == null) return null
        if (seq != state.nextSeq) return null
        return Gate(seq)
    }

    private fun gateRefused(session: Session, state: SessionCommandState, seq: Int?): CommandResult {
        val (code, reason, kind) = when {
            session.state.terminal ->
                Triple(ErrorCode.EXPIRED, "Session is ended.", CommandRejection.SESSION_NOT_ACTIVE)
            session.state == SessionState.AWAITING_PIN || session.state == SessionState.CREATED ->
                Triple(ErrorCode.FORBIDDEN, "Session is locked; pairing pending.", CommandRejection.SESSION_LOCKED)
            session.state != SessionState.ACTIVE ->
                Triple(ErrorCode.FORBIDDEN, "Session is not active.", CommandRejection.SESSION_NOT_ACTIVE)
            state.nextSeq == Int.MAX_VALUE ->
                Triple(ErrorCode.VALIDATION_FAILED, "Sequence limit reached.", CommandRejection.SEQ_INVALID)
            state.commandsAccepted >= SessionDraft.MAX_COMMANDS_PER_SESSION ->
                Triple(ErrorCode.RATE_LIMITED, "Command budget exhausted.", CommandRejection.BUDGET_EXHAUSTED)
            seq == null ->
                Triple(ErrorCode.VALIDATION_FAILED, "seq is required.", CommandRejection.SEQ_MISSING)
            seq != state.nextSeq ->
                Triple(ErrorCode.VALIDATION_FAILED, "Invalid sequence number.", CommandRejection.SEQ_INVALID)
            else ->
                Triple(ErrorCode.VALIDATION_FAILED, "Command refused.", CommandRejection.VALIDATION_FAILED)
        }
        return refuse(state, code, reason, kind)
    }

    private fun requireEditableDraft(state: SessionCommandState): SessionDraft? {
        val d = state.draft ?: return null
        if (d.state.terminal) return null
        return d
    }

    private fun accept(
        state: SessionCommandState,
        hint: String,
        draft: SessionDraft?,
        previewDigest: String? = null,
        committedContent: Map<String, DraftFieldValue>? = null,
    ): CommandResult {
        if (state.nextSeq == Int.MAX_VALUE) {
            return refuse(
                state,
                ErrorCode.VALIDATION_FAILED,
                "Sequence limit reached.",
                CommandRejection.SEQ_INVALID,
            )
        }
        state.nextSeq += 1
        state.commandsAccepted += 1
        return CommandResult.Accepted(
            nextSeq = state.nextSeq,
            panelHint = hint,
            draft = draft,
            previewDigest = previewDigest,
            committedContent = committedContent,
        )
    }

    private fun refuse(
        state: SessionCommandState,
        code: ErrorCode,
        reason: String,
        kind: CommandRejection,
    ): CommandResult = CommandResult.Refused(
        errorCode = code,
        reason = reason,
        kind = kind,
        nextSeq = state.nextSeq,
    )

    private fun expireIdleDraft(state: SessionCommandState) {
        val d = state.draft ?: return
        if (d.state.terminal) return
        val now = clock.nowMillis()
        if (now - d.lastModifiedMillis > SessionDraft.DRAFT_IDLE_MILLIS) {
            d.state = DraftState.EXPIRED
            // Content discarded; record kept only as expired marker for this Standard 1 pass.
            state.draft = null
        }
    }

    private fun parseOperation(name: String?): ToolOperation? {
        if (name.isNullOrBlank()) return null
        return ToolOperation.entries.find { it.wireName == name }
    }

    private fun needsAgentContent(op: ToolOperation): Boolean =
        op == ToolOperation.WRITE_FILE || op == ToolOperation.CREATE_PULL_REQUEST

    private fun allowedFieldsFor(op: ToolOperation): Set<String> = when (op) {
        ToolOperation.WRITE_FILE -> setOf("path", "content", "branch", "message", "expected_file_sha")
        ToolOperation.CREATE_PULL_REQUEST -> setOf("title", "head", "base", "body")
        ToolOperation.CREATE_BRANCH -> setOf("name", "from")
        ToolOperation.DELETE_FILE -> setOf("path", "branch", "message", "expected_file_sha")
        ToolOperation.READ_FILE -> setOf("path", "ref")
        ToolOperation.LIST_BRANCHES -> emptySet()
    }

    private fun normalizePath(raw: String): String? {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed.contains('\u0000')) return null
        val segments = trimmed.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        if (segments.any { it == "." || it == ".." }) return null
        return segments.joinToString("/")
    }

    private fun decodeData(enc: String?, data: String?): ByteArray? {
        if (data == null) return null
        return when (enc ?: "text") {
            "text" -> data.toByteArray(Charsets.UTF_8)
            "base64" -> try {
                Base64.getDecoder().decode(data)
            } catch (_: IllegalArgumentException) {
                null
            }
            else -> null
        }
    }

    private fun percentDecodeStrict(raw: String): String? {
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%') {
                if (i + 2 >= raw.length) return null
                val hi = raw[i + 1].digitToIntOrNull(16) ?: return null
                val lo = raw[i + 2].digitToIntOrNull(16) ?: return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
                out.write(utf8, 0, utf8.size)
                i += 1
            }
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Drops everything held for [sessionId] when the session ends (S6): the open draft is
     * cancelled and its content released, and the counters go with it. A committed request is
     * not touched here; it lives in the request service.
     */
    fun dropSession(sessionId: String) {
        val held = states.remove(sessionId) ?: return
        synchronized(held) {
            held.draft?.let { if (!it.state.terminal) it.markCancelled() }
            held.draft = null
            held.unresolvedRequest = false
        }
    }

    /** Clears unresolved-request flag after operator decision (called by approval path). */
    fun clearUnresolved(sessionId: String) {
        val held = states[sessionId] ?: return
        synchronized(held) {
            held.unresolvedRequest = false
            val d = held.draft
            if (d?.state == DraftState.COMMITTED) {
                held.draft = null
            }
        }
    }

    private companion object {
        val ALLOWED_QUERY_PARAMS = setOf(
            "t",
            "cmd",
            "seq",
            "op",
            "field",
            "value",
            "enc",
            "data",
            "part",
            "hash",
            "page",
        )

        val SUPPORTED_COMMANDS = setOf(
            "new",
            "set",
            "append",
            "replace",
            "unset",
            "preview",
            "show",
            "commit",
            "cancel",
            "status",
        )

        val SUPPORTED_ENCODINGS = setOf("text", "base64")
    }
}
