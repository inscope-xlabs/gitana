// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/NavigationPanelBuilder.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort

/**
 * Why a panel could not be built.
 */
enum class PanelBuildRejection {
    /** The session is in a terminal state and has no agent-facing surface. */
    SESSION_TERMINAL,

    /** The session has expired. */
    SESSION_EXPIRED,

    /** Required inputs for the current node were missing, suspended, or violated non-disclosure. */
    INVALID_STATE,
}

/**
 * Outcome of building a navigation panel for the agent plane.
 */
sealed class PanelBuildResult {

    /**
     * A five-block panel was produced. The text never contains a pairing
     * challenge, a credential, or raw repository content marked as labels.
     */
    data class Built(val panel: String, val node: SurfaceNode) : PanelBuildResult()

    data class Rejected(val reason: String, val kind: PanelBuildRejection) : PanelBuildResult()
}

/**
 * Nodes of the XGN surface map (XGN-03 §3). LOCKED is the first open.
 */
enum class SurfaceNode {
    LOCKED,
    HUB,
    DRAFT,
    PREVIEW,
    APPROVAL,
    RESULT,
    WAIT,
}

/**
 * Builds the five-block navigation panel (STATE, TASK, DRAFT, LAST, COMMANDS)
 * required by XGN-14 / Navigation Transport §9 and E6.
 *
 * Standard 1 – Stage 1: LOCKED (first open) returns onboarding, grant
 *                       capabilities, "pairing pending", and a status link
 *                       template. Other nodes return a minimal legal panel.
 * Standard 1 – Stage 2: The panel is derived from the live [Session] grant;
 *                       labels are generated only by Gitana; repository
 *                       content is marked as data, never as labels.
 * Standard 1 – Stage 3: Terminal, expired, and suspended sessions are refused;
 *                       a panel never embeds a pairing challenge, credential,
 *                       query string, path, or capability secret; dynamic
 *                       fields are sanitized and UTF-8 bounded; lines stay
 *                       within the 120-character and 8192-byte limits.
 *
 * E6, XGN-03, XGN-05, XGN-14, Navigation Transport §7 (pairing replaces PIN).
 */
class NavigationPanelBuilder(
    private val capabilityBaseTemplate: String = DEFAULT_CAPABILITY_BASE,
    private val maxLineLength: Int = 120,
    private val maxPanelBytes: Int = 8192,
    private val clock: ClockPort? = null,
    private val logger: (String) -> Unit = {},
) {

    /**
     * Builds the panel for the first open (LOCKED) or for a later node when
     * the caller supplies the current surface state.
     *
     * @param session The session that owns the surface. Must not be terminal, expired, or suspended.
     * @param node The surface node. Defaults to LOCKED when awaiting pairing; otherwise HUB.
     * @param lastOutcome A short, non-sensitive description of the previous command result, or null.
     * @param draftSummary A one-line draft summary when a draft is open, or null.
     * @param nextSeq The next command sequence number the runtime will accept.
     * @param pairingChallenge Optional active pairing challenge; if present, non-disclosure is
     *   enforced across all surfaces and inputs before returning a panel.
     * @param nowMillis Optional clock timestamp for expiry enforcement; defaults to injected [clock].
     */
    fun build(
        session: Session,
        node: SurfaceNode? = null,
        lastOutcome: String? = null,
        draftSummary: String? = null,
        nextSeq: Int = 1,
        pairingChallenge: String? = null,
        nowMillis: Long? = clock?.nowMillis(),
    ): PanelBuildResult {
        if (session.state == SessionState.EXPIRED) {
            return PanelBuildResult.Rejected(
                "The session has expired.",
                PanelBuildRejection.SESSION_EXPIRED,
            )
        }
        if (session.state.terminal) {
            return PanelBuildResult.Rejected(
                "The session is ended and has no agent surface.",
                PanelBuildRejection.SESSION_TERMINAL,
            )
        }
        if (nowMillis != null && (nowMillis >= session.expiresAtMillis || nowMillis < session.createdAtMillis)) {
            return PanelBuildResult.Rejected(
                "The session has expired.",
                PanelBuildRejection.SESSION_EXPIRED,
            )
        }

        val resolved = when (session.state) {
            SessionState.CREATED, SessionState.AWAITING_PIN -> {
                if (node != null && node != SurfaceNode.LOCKED) {
                    return PanelBuildResult.Rejected(
                        "The session is locked and cannot open that surface.",
                        PanelBuildRejection.INVALID_STATE,
                    )
                }
                SurfaceNode.LOCKED
            }
            SessionState.SUSPENDED -> {
                return PanelBuildResult.Rejected(
                    "The session is suspended and has no active agent surface.",
                    PanelBuildRejection.INVALID_STATE,
                )
            }
            SessionState.ACTIVE -> {
                if (node == SurfaceNode.LOCKED) {
                    return PanelBuildResult.Rejected(
                        "An active session cannot render the LOCKED surface.",
                        PanelBuildRejection.INVALID_STATE,
                    )
                }
                node ?: SurfaceNode.HUB
            }
            SessionState.EXPIRED -> {
                return PanelBuildResult.Rejected(
                    "The session has expired.",
                    PanelBuildRejection.SESSION_EXPIRED,
                )
            }
            SessionState.COMPLETED, SessionState.REVOKED -> {
                return PanelBuildResult.Rejected(
                    "The session is ended and has no agent surface.",
                    PanelBuildRejection.SESSION_TERMINAL,
                )
            }
        }

        // Enforce pairing challenge non-disclosure on raw inputs across every node before rendering.
        if (containsPairingChallenge(pairingChallenge, capabilityBaseTemplate, session.grant.taskId, lastOutcome, draftSummary)) {
            logger("panel_rejected reason=challenge_non_disclosure node=$resolved")
            return PanelBuildResult.Rejected(
                CHALLENGE_NON_DISCLOSURE_REASON,
                PanelBuildRejection.INVALID_STATE,
            )
        }

        val sanitizedOutcome = sanitizeDynamicField("lastOutcome", lastOutcome, MAX_DYNAMIC_FIELD_BYTES)
        val sanitizedDraft = sanitizeDynamicField("draftSummary", draftSummary, MAX_DYNAMIC_FIELD_BYTES)

        val stateLine = stateLine(session, resolved)
        val taskLine = taskLine(session)
        val draftLine = draftLine(resolved, sanitizedDraft)
        val lastLine = lastLine(sanitizedOutcome)
        val commandsBlock = commandsBlock(resolved, nextSeq)

        val panel = buildString {
            appendBlock("STATE", stateLine)
            appendBlock("TASK", taskLine)
            appendBlock("DRAFT", draftLine)
            appendBlock("LAST", lastLine)
            append("COMMANDS  ")
            append(commandsBlock)
        }

        val bytes = panel.toByteArray(Charsets.UTF_8).size
        if (bytes > maxPanelBytes) {
            return PanelBuildResult.Rejected(
                "The panel exceeds $maxPanelBytes bytes.",
                PanelBuildRejection.INVALID_STATE,
            )
        }

        // Enforce pairing challenge non-disclosure across the entire rendered panel on all nodes.
        if (containsPairingChallenge(pairingChallenge, panel)) {
            logger("panel_rejected reason=challenge_non_disclosure node=$resolved")
            return PanelBuildResult.Rejected(
                CHALLENGE_NON_DISCLOSURE_REASON,
                PanelBuildRejection.INVALID_STATE,
            )
        }

        return PanelBuildResult.Built(panel, resolved)
    }

    /**
     * Convenience entry point that enforces both session expiry and pairing challenge expiry
     * from [record] before building a panel, and wires [SessionRecord.pairingChallenge] for
     * non-disclosure verification.
     */
    fun buildForRecord(
        record: SessionRecord,
        node: SurfaceNode? = null,
        lastOutcome: String? = null,
        draftSummary: String? = null,
        nextSeq: Int = 1,
        nowMillis: Long? = clock?.nowMillis(),
    ): PanelBuildResult {
        if (nowMillis != null &&
            record.session.state == SessionState.AWAITING_PIN &&
            record.challengeExpiresAtMillis > 0L &&
            nowMillis >= record.challengeExpiresAtMillis
        ) {
            return PanelBuildResult.Rejected(
                "The session pairing challenge has expired.",
                PanelBuildRejection.SESSION_EXPIRED,
            )
        }
        return build(
            session = record.session,
            node = node,
            lastOutcome = lastOutcome,
            draftSummary = draftSummary,
            nextSeq = nextSeq,
            pairingChallenge = record.pairingChallenge,
            nowMillis = nowMillis,
        )
    }

    private fun stateLine(session: Session, node: SurfaceNode): String = when (node) {
        SurfaceNode.LOCKED ->
            "LOCKED  pairing pending  task=${session.grant.taskId}"
        SurfaceNode.HUB ->
            "HUB  step 1 of ${session.grant.steps.size.coerceAtLeast(1)}"
        SurfaceNode.DRAFT -> "DRAFT"
        SurfaceNode.PREVIEW -> "PREVIEW"
        SurfaceNode.APPROVAL -> "APPROVAL  awaiting operator"
        SurfaceNode.RESULT -> "RESULT"
        SurfaceNode.WAIT -> "WAIT"
    }

    private fun taskLine(session: Session): String {
        val ops = session.grant.operations
        if (ops.isEmpty()) return "-"
        // Labels only: operation wire names and fixed grant fields. Repository
        // content (paths, commit messages) is never used as a label (B-07).
        val parts = ops.map { op -> "[ ] ${op.wireName}" }
        return parts.joinToString("  ")
    }

    private fun draftLine(node: SurfaceNode, draftSummary: String?): String = when {
        node == SurfaceNode.LOCKED -> "pairing pending — open after operator confirms on device"
        draftSummary != null -> draftSummary
        node == SurfaceNode.HUB || node == SurfaceNode.RESULT || node == SurfaceNode.WAIT -> "-"
        else -> "-"
    }

    private fun lastLine(lastOutcome: String?): String = lastOutcome ?: "-"

    private fun commandsBlock(node: SurfaceNode, nextSeq: Int): String {
        val base = capabilityBaseTemplate
        return buildString {
            append("base = ").append(base).append('\n')
            when (node) {
                SurfaceNode.LOCKED -> {
                    // First open: onboarding + capabilities + status only.
                    // No mutation commands until pairing is confirmed.
                    append("  status   &cmd=status\n")
                    append("  onboarding  grant capabilities listed in TASK; pairing is device-only\n")
                    append("  limit    status is a read; no command sequence advances")
                }
                SurfaceNode.HUB -> {
                    append("  new      &cmd=new&op=<operation>&seq=").append(nextSeq).append('\n')
                    append("  status   &cmd=status\n")
                    append("  cancel   &cmd=cancel&seq=").append(nextSeq).append('\n')
                    append("  limit    data up to 2048 characters; url up to 900")
                }
                SurfaceNode.DRAFT, SurfaceNode.PREVIEW -> {
                    append("  set      &cmd=set&field=<name>&value=<value>&seq=").append(nextSeq).append('\n')
                    append("  append   &cmd=append&field=<name>&enc=text&data=<text>&seq=").append(nextSeq).append('\n')
                    append("  replace  &cmd=replace&part=<id>&enc=text&data=<text>&seq=").append(nextSeq).append('\n')
                    append("  unset    &cmd=unset&field=<name>&seq=").append(nextSeq).append('\n')
                    append("  preview  &cmd=preview&seq=").append(nextSeq).append('\n')
                    append("  show     &cmd=show&field=<name>&page=<n>&seq=").append(nextSeq).append('\n')
                    if (node == SurfaceNode.PREVIEW) {
                        append("  commit   &cmd=commit&hash=<draft digest>&seq=").append(nextSeq).append('\n')
                    }
                    append("  cancel   &cmd=cancel&seq=").append(nextSeq).append('\n')
                    append("  status   &cmd=status\n")
                    append("  limit    data up to 2048 characters; url up to 900")
                }
                SurfaceNode.APPROVAL, SurfaceNode.RESULT, SurfaceNode.WAIT -> {
                    append("  status   &cmd=status\n")
                    if (node == SurfaceNode.RESULT) {
                        append("  new      &cmd=new&op=<operation>&seq=").append(nextSeq).append('\n')
                    }
                    append("  limit    status is rate-limited")
                }
            }
        }
    }

    private fun sanitizeDynamicField(fieldName: String, raw: String?, maxBytes: Int): String? {
        if (raw == null) return null
        var cleaned = CONTROL_CHARS_REGEX.replace(raw, " ")
        cleaned = URL_REGEX.replace(cleaned, REDACTED)
        cleaned = QUERY_STRING_REGEX.replace(cleaned, REDACTED)
        cleaned = DIFF_CONTENT_REGEX.replace(cleaned, REDACTED)
        cleaned = CREDENTIAL_REGEX.replace(cleaned, REDACTED)
        cleaned = PATH_REGEX.replace(cleaned, REDACTED)
        cleaned = FAKE_BLOCK_HEADER_REGEX.replace(cleaned, REDACTED)
        cleaned = WHITESPACE_REGEX.replace(cleaned, " ").trim()
        cleaned = truncateUtf8(cleaned, maxBytes)
        if (cleaned.isEmpty()) cleaned = "-"
        if (cleaned != raw) {
            logger("panel_field_sanitized field=$fieldName sanitized=$cleaned")
        }
        return cleaned
    }

    private fun containsPairingChallenge(pairingChallenge: String?, vararg surfaces: String?): Boolean {
        if (pairingChallenge.isNullOrEmpty() || !PAIRING_CHALLENGE_PATTERN.matches(pairingChallenge)) {
            return false
        }
        val tokenRegex = Regex("(?<![0-9a-fA-F])${Regex.escape(pairingChallenge)}(?![0-9a-fA-F])")
        return surfaces.any { text -> text != null && tokenRegex.containsMatchIn(text) }
    }

    private fun StringBuilder.appendBlock(name: String, content: String) {
        val header = name.padEnd(8)
        val first = content.lines().firstOrNull() ?: "-"
        append(header).append("  ").append(first.take(maxLineLength - 10)).append('\n')
        content.lines().drop(1).forEach { line ->
            append("  ").append(line.take(maxLineLength - 2)).append('\n')
        }
    }

    companion object {
        /**
         * Placeholder base; the real capability is issued per session and
         * substituted by the navigation adapter. Templates never embed a
         * live capability value (B-27, XGN-10 P-08).
         */
        const val DEFAULT_CAPABILITY_BASE =
            "https://relay.example/gitana/nav/v1/s?t=<capability>"

        /** Maximum UTF-8 byte length for sanitized `lastOutcome` and `draftSummary` values. */
        const val MAX_DYNAMIC_FIELD_BYTES = 100

        private const val REDACTED = "[redacted]"
        private const val CHALLENGE_NON_DISCLOSURE_REASON =
            "Panel build rejected: sensitive pairing value is not permitted on agent surfaces."

        private val PAIRING_CHALLENGE_PATTERN = Regex("^\\d{6}$")
        private val CONTROL_CHARS_REGEX = Regex("[\\u0000-\\u001F\\u007F]+")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val URL_REGEX = Regex("(?i)\\b(?:https?|wss?)://\\S+")
        private val QUERY_STRING_REGEX = Regex("(?:\\?\\S*|&[A-Za-z0-9_.-]+=\\S*)")
        private val DIFF_CONTENT_REGEX = Regex("(?i)(?:\\bdiff\\s+--git\\b[^\\s]*(?:\\s+\\S+)*|@@[^@]*@@|(?:^|(?<=\\s))(?:\\+\\+\\+|---)\\s+\\S+)")
        private val CREDENTIAL_REGEX = Regex(
            "(?i)(?:\\b(?:gh[pousr]_[A-Za-z0-9_]+|github_pat_[A-Za-z0-9_]+|cap_[A-Za-z0-9_-]{8,}|glpat-[A-Za-z0-9_-]+|sk-[A-Za-z0-9_-]{12,}|AIza[A-Za-z0-9_-]+)\\b|\\bbearer\\s+\\S+|\\b(?:token|secret|password|passwd|api_key|apikey|credential|auth)=\\S+)",
        )
        private val PATH_REGEX = Regex("(?:[A-Za-z]:\\\\\\S*|\\S*[/\\\\]\\S*)")
        private val FAKE_BLOCK_HEADER_REGEX = Regex("(?i)\\[(?:STATE|TASK|DRAFT|LAST|COMMANDS)\\]")

        /**
         * Truncates [text] to at most [maxBytes] UTF-8 bytes without splitting any multi-byte
         * Unicode code point.
         */
        fun truncateUtf8(text: String, maxBytes: Int): String {
            if (maxBytes <= 0) return ""
            if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
            val sb = StringBuilder()
            var usedBytes = 0
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val charCount = Character.charCount(cp)
                val slice = text.substring(i, i + charCount)
                val cpBytes = slice.toByteArray(Charsets.UTF_8).size
                if (usedBytes + cpBytes > maxBytes) break
                sb.append(slice)
                usedBytes += cpBytes
                i += charCount
            }
            return sb.toString()
        }

        /**
         * Scrubs [pairingChallenge] from an error or status string when present outside hex SHA
         * fragments, never revealing the challenge value.
         */
        fun scrubChallengeFromMessage(message: String, pairingChallenge: String?): String {
            if (pairingChallenge.isNullOrEmpty() || !PAIRING_CHALLENGE_PATTERN.matches(pairingChallenge)) {
                return message
            }
            val tokenRegex = Regex("(?<![0-9a-fA-F])${Regex.escape(pairingChallenge)}(?![0-9a-fA-F])")
            return tokenRegex.replace(message, REDACTED)
        }
    }
}
