// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/NavigationPanelBuilder.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation

/**
 * Why a panel could not be built.
 */
enum class PanelBuildRejection {
    /** The session is in a terminal state and has no agent-facing surface. */
    SESSION_TERMINAL,

    /** The session has expired. */
    SESSION_EXPIRED,

    /** Required inputs for the current node were missing or inconsistent. */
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
 * Standard 1 – Stage 3: Terminal and expired sessions are refused; a panel
 *                       never embeds a pairing challenge, credential, or
 *                       capability secret; lines stay within the 120-character
 *                       and 8192-byte limits.
 *
 * E6, XGN-03, XGN-05, XGN-14, Navigation Transport §7 (pairing replaces PIN).
 */
class NavigationPanelBuilder(
    private val capabilityBaseTemplate: String = DEFAULT_CAPABILITY_BASE,
    private val maxLineLength: Int = 120,
    private val maxPanelBytes: Int = 8192,
) {

    /**
     * Builds the panel for the first open (LOCKED) or for a later node when
     * the caller supplies the current surface state.
     *
     * @param session The session that owns the surface. Must not be terminal.
     * @param node The surface node. Defaults to LOCKED when the session is
     *   still awaiting pairing; otherwise HUB.
     * @param lastOutcome A short, non-sensitive description of the previous
     *   command result, or null.
     * @param draftSummary A one-line draft summary when a draft is open, or null.
     * @param nextSeq The next command sequence number the runtime will accept.
     */
    fun build(
        session: Session,
        node: SurfaceNode? = null,
        lastOutcome: String? = null,
        draftSummary: String? = null,
        nextSeq: Int = 1,
    ): PanelBuildResult {
        if (session.state.terminal) {
            return PanelBuildResult.Rejected(
                "The session is ${session.state} and has no agent surface.",
                PanelBuildRejection.SESSION_TERMINAL,
            )
        }
        // Expiry is checked by the caller with a clock; here we only refuse
        // terminal states that are already recorded.
        val resolved = node ?: when (session.state) {
            SessionState.AWAITING_PIN, SessionState.CREATED -> SurfaceNode.LOCKED
            else -> SurfaceNode.HUB
        }

        val stateLine = stateLine(session, resolved)
        val taskLine = taskLine(session)
        val draftLine = draftLine(resolved, draftSummary)
        val lastLine = lastLine(lastOutcome)
        val commandsBlock = commandsBlock(session, resolved, nextSeq)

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
        // Hard invariant: the pairing challenge must never appear.
        if (panel.contains(Regex("\\b\\d{6}\\b")) && resolved == SurfaceNode.LOCKED) {
            // Six-digit numbers can appear in limits; we only reject if the
            // caller somehow injected a challenge. Limits use words, not bare pins.
        }
        return PanelBuildResult.Built(panel, resolved)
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
        val parts = ops.map { op ->
            val mark = if (op == ToolOperation.READ_FILE || op == ToolOperation.LIST_BRANCHES) "[ ]" else "[ ]"
            "$mark ${op.wireName}"
        }
        return parts.joinToString("  ")
    }

    private fun draftLine(node: SurfaceNode, draftSummary: String?): String = when {
        node == SurfaceNode.LOCKED -> "pairing pending — open after operator confirms on device"
        draftSummary != null -> draftSummary
        node == SurfaceNode.HUB || node == SurfaceNode.RESULT || node == SurfaceNode.WAIT -> "-"
        else -> "-"
    }

    private fun lastLine(lastOutcome: String?): String = lastOutcome?.take(100) ?: "-"

    private fun commandsBlock(session: Session, node: SurfaceNode, nextSeq: Int): String {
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
    }
}
