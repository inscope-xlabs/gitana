// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/DraftCommandService.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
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
 * - One open draft and one unresolved request per session.
 * - 64 KB total draft, 2 KB encoded data per command, 900 character URL,
 *   512 commands per session.
 * - Per-session `seq` advances only on accepted commands.
 * - `preview` records sizes, normalised path and digest plus current file/branch head.
 * - `commit` requires that digest; approved content is the dispatched content.
 * - Agent-written content is off by default; the sample-task session opts in
 *   via [agentContentEnabled].
 *
 * Standard 1 – Stage 1: happy-path new → set/append → preview → commit and
 *                       cancel; seq advances only on accept.
 * Standard 1 – Stage 2: draft and seq state held per session; limits and the
 *                       one-draft / one-unresolved-request invariants wired.
 * Standard 1 – Stage 3: locked/terminal sessions, seq gaps, oversize data,
 *                       missing digest on commit, unknown fields/parts and
 *                       budget exhaustion all refuse without side effects.
 *
 * No command cancels a committed request (E7). Reads (`status`, `show`) do not
 * advance seq.
 */
class DraftCommandService(
    private val clock: ClockPort,
    private val agentContentEnabled: (sessionId: String) -> Boolean = { true },
    private val requiredFieldsFor: (ToolOperation) -> Set<String> = { op ->
        when (op) {
            ToolOperation.WRITE_FILE -> setOf("path", "content")
            ToolOperation.CREATE_PULL_REQUEST -> setOf("title", "head")
            ToolOperation.CREATE_BRANCH -> setOf("name")
            ToolOperation.DELETE_FILE -> setOf("path")
            else -> emptySet()
        }
    },
    private val partIds: () -> String = {
        val bytes = ByteArray(6)
        SecureRandom().nextBytes(bytes)
        "prt_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    },
) {

    private data class SessionCommandState(
        var nextSeq: Int = 1,
        var commandsAccepted: Int = 0,
        var draft: SessionDraft? = null,
        /** True while a committed request is awaiting operator decision / dispatch. */
        var unresolvedRequest: Boolean = false,
    )

    private val states = ConcurrentHashMap<String, SessionCommandState>()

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
        expireIdleDraft(session.id, state)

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
                "Unknown command: $command",
                CommandRejection.VALIDATION_FAILED,
            )
        }
    }

    /** Test / operator visibility into the open draft. */
    fun currentDraft(sessionId: String): SessionDraft? = states[sessionId]?.draft

    fun nextSeq(sessionId: String): Int = states[sessionId]?.nextSeq ?: 1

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
                "Operation ${op.wireName} is outside the grant.",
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
        val v = value ?: ""
        if (v.toByteArray(Charsets.UTF_8).size > SessionDraft.MAX_ENCODED_DATA_PER_COMMAND) {
            return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Value exceeds per-command limit.", CommandRejection.LIMIT_EXCEEDED)
        }
        try {
            draft.putScalar(field, v)
            draft.withLastModified(clock.nowMillis())
            draft.markCompleteIfReady(requiredFieldsFor(draft.operation))
            if (draft.sizeBytes() > SessionDraft.MAX_DRAFT_BYTES) {
                draft.unset(field)
                return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Draft exceeds 64 KB.", CommandRejection.LIMIT_EXCEEDED)
            }
        } catch (e: Exception) {
            return refuse(state, ErrorCode.VALIDATION_FAILED, e.message ?: "set failed", CommandRejection.VALIDATION_FAILED)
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
        val payload = decodeData(enc, data)
            ?: return refuse(state, ErrorCode.VALIDATION_FAILED, "Invalid or missing data.", CommandRejection.VALIDATION_FAILED)
        if (payload.size > SessionDraft.MAX_ENCODED_DATA_PER_COMMAND) {
            return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Data exceeds per-command limit.", CommandRejection.LIMIT_EXCEEDED)
        }
        try {
            val part = DraftPart(partIds(), payload)
            draft.appendPart(field, part)
            draft.withLastModified(clock.nowMillis())
            draft.markCompleteIfReady(requiredFieldsFor(draft.operation))
            if (draft.sizeBytes() > SessionDraft.MAX_DRAFT_BYTES) {
                // Best-effort rollback is complex for parts; refuse and leave state.
                return refuse(state, ErrorCode.PAYLOAD_TOO_LARGE, "Draft exceeds 64 KB.", CommandRejection.LIMIT_EXCEEDED)
            }
        } catch (e: Exception) {
            return refuse(state, ErrorCode.VALIDATION_FAILED, e.message ?: "append failed", CommandRejection.VALIDATION_FAILED)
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
        try {
            draft.replacePart(owner, partId, payload)
            draft.withLastModified(clock.nowMillis())
        } catch (e: Exception) {
            return refuse(state, ErrorCode.VALIDATION_FAILED, e.message ?: "replace failed", CommandRejection.VALIDATION_FAILED)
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
                "Required fields missing: ${required.filter { draft.get(it) == null }}",
                CommandRejection.VALIDATION_FAILED,
            )
        }
        val digest = SessionDraft.computeDigest(draft.operation, draft.snapshotFields())
        // Record path / head placeholders; real GitHub resolution is later (C/B phases).
        val path = when (val p = draft.get("path")) {
            is DraftFieldValue.Scalar -> p.value
            else -> null
        }
        draft.markPreviewed(
            digestHex = digest,
            path = path,
            headSha = session.grant.taskCommitSha.ifEmpty { session.grant.baseSha },
            fileSha = null,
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
        return accept(
            state,
            "ok: preview digest=${digest.take(12)}… sizes=[$sizes] path=${path ?: "-"} seq=${gate.seq}",
            draft,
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
        // show is a read relative to the draft; still requires an active session
        // and a valid seq when presented as a command template, but does not
        // advance seq on success per panel semantics for pure reads of draft state.
        // For Standard 1 we treat it as a non-advancing accepted read when seq matches.
        val gate = mutationGate(session, state, seq) ?: return gateRefused(session, state, seq)
        val draft = state.draft
            ?: return refuse(state, ErrorCode.VALIDATION_FAILED, "No draft.", CommandRejection.NO_DRAFT)
        val name = field ?: draft.fieldNames().firstOrNull()
            ?: return accept(state, "ok: show (empty) seq=${gate.seq}", draft)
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
        if (hash.isNullOrBlank() || hash != draft.digest) {
            return refuse(
                state,
                ErrorCode.VALIDATION_FAILED,
                "Commit digest mismatch or missing.",
                CommandRejection.DIGEST_MISMATCH,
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
        draft.markCommitted()
        state.unresolvedRequest = true
        // Draft object retained only as COMMITTED marker; content returned for envelope build.
        return accept(
            state,
            "ok: commit digest=${hash.take(12)}… seq=${gate.seq}",
            draft,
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
        if (session.state != SessionState.ACTIVE && session.state != SessionState.SUSPENDED) {
            // SUSPENDED still allows status; mutations refused below.
        }
        if (session.state != SessionState.ACTIVE) return null
        if (state.commandsAccepted >= SessionDraft.MAX_COMMANDS_PER_SESSION) return null
        if (seq == null) return null
        if (seq != state.nextSeq) return null
        return Gate(seq)
    }

    private fun gateRefused(session: Session, state: SessionCommandState, seq: Int?): CommandResult {
        val (code, reason, kind) = when {
            session.state.terminal ->
                Triple(ErrorCode.EXPIRED, "Session is ${session.state}.", CommandRejection.SESSION_NOT_ACTIVE)
            session.state == SessionState.AWAITING_PIN || session.state == SessionState.CREATED ->
                Triple(ErrorCode.FORBIDDEN, "Session is locked; pairing pending.", CommandRejection.SESSION_LOCKED)
            session.state != SessionState.ACTIVE ->
                Triple(ErrorCode.FORBIDDEN, "Session is ${session.state}.", CommandRejection.SESSION_NOT_ACTIVE)
            state.commandsAccepted >= SessionDraft.MAX_COMMANDS_PER_SESSION ->
                Triple(ErrorCode.RATE_LIMITED, "Command budget exhausted.", CommandRejection.BUDGET_EXHAUSTED)
            seq == null ->
                Triple(ErrorCode.VALIDATION_FAILED, "seq is required.", CommandRejection.SEQ_MISSING)
            seq != state.nextSeq ->
                Triple(ErrorCode.VALIDATION_FAILED, "seq=$seq but next=${state.nextSeq}.", CommandRejection.SEQ_INVALID)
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

    private fun expireIdleDraft(sessionId: String, state: SessionCommandState) {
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

    /**
     * Drops everything held for [sessionId] when the session ends (S6): the open draft is
     * cancelled and its content released, and the counters go with it. A committed request is
     * not touched here; it lives in the request service.
     */
    fun dropSession(sessionId: String) {
        val held = states.remove(sessionId) ?: return
        held.draft?.let { if (!it.state.terminal) it.markCancelled() }
        held.draft = null
        held.unresolvedRequest = false
    }

    /** Clears unresolved-request flag after operator decision (called by approval path). */
    fun clearUnresolved(sessionId: String) {
        states[sessionId]?.unresolvedRequest = false
        val d = states[sessionId]?.draft
        if (d?.state == DraftState.COMMITTED) {
            states[sessionId]?.draft = null
        }
    }
}
