package com.inscopexlabs.gitana.gitbridge.approval

import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import kotlinx.coroutines.flow.StateFlow
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Credential-free, content-free metadata shown to the operator via notifications
 * and the Approvals UI (`RTB-07`, §9.1). Never contains tokens, file content, or diffs.
 *
 * Standard 2 – Stage 4: The summary is an immutable value with no scope and no
 *                       work of its own, so it can be carried across a process
 *                       boundary without holding anything alive.
 * Standard 2 – Stage 5: The summary is built from the request and the approval
 *                       decision only, so it can be asserted in a test without an
 *                       Android runtime and without a notification channel.
 */
data class ApprovalSummary(
    val requestId: String,
    val approvalToken: String,
    val operation: ToolOperation,
    val repo: String,
    val targetBranch: String?,
    val targetPath: String?,
    val reason: String,
    val principalId: String,
    val transport: TransportKind,
    val acceptedAtMillis: Long,
    val deadlineMillis: Long,
    val expiresAtMillis: Long,
) {
    companion object {
        fun from(
            request: RequestEnvelope,
            reason: String,
            approvalToken: String,
            acceptedAtMillis: Long,
            deadlineMillis: Long,
        ): ApprovalSummary {
            val (branch, path) = when (val args = request.arguments) {
                is ReadFileArgs -> args.ref to args.path
                is WriteFileArgs -> args.branch to args.path
                is DeleteFileArgs -> args.branch to args.path
                is CreateBranchArgs -> args.newBranch to null
                is CreatePullRequestArgs -> "${args.head} -> ${args.base}" to null
                is ListBranchesArgs -> null to null
            }
            return ApprovalSummary(
                requestId = request.requestId,
                approvalToken = approvalToken,
                operation = request.operation,
                repo = request.arguments.repo,
                targetBranch = branch,
                targetPath = path,
                reason = reason.ifBlank { "Requires operator approval" },
                principalId = request.principal.id,
                transport = request.principal.transport,
                acceptedAtMillis = acceptedAtMillis,
                deadlineMillis = deadlineMillis,
                expiresAtMillis = request.expiresAtMillis,
            )
        }
    }
}

enum class NotificationDeliveryState {
    PENDING,
    POSTED,
    PERMISSION_UNAVAILABLE,
    FAILED,
}

sealed interface NotificationPostResult {
    data object Posted : NotificationPostResult
    data object PermissionUnavailable : NotificationPostResult
    data class Failed(val reason: String) : NotificationPostResult
}

/**
 * Operator-UI-only change & diff preview built strictly on-device from [RequestEnvelope]
 * (`XGN-APPROVAL-AND-OPERATOR-CONTROL` §2 & §8).
 *
 * Never passed to [ApprovalNotifier] / Android notifications (`RTB-07`). Untrusted agent
 * content is sanitized and confined inside explicit delimiters (`A-66`..`A-71`), and inline
 * bodies above 4096 bytes require explicit on-device operator expansion (`A-17`, `A-18`).
 */
data class ApprovalChangePreview(
    val operationLabel: String,
    val targetRepo: String,
    val targetBranch: String?,
    val baseBranch: String?,
    val targetPath: String?,
    val addedLines: Int,
    val removedLines: Int,
    val contentBytes: Int,
    val contentSha256: String?,
    val overwriteNote: String,
    val pullRequestTitle: String? = null,
    val pullRequestBodyBytes: Int? = null,
    val inlineUntrustedContent: String? = null,
    val fullUntrustedContent: String? = null,
    val isInlineTruncated: Boolean = false,
) {
    companion object {
        const val MAX_INLINE_BYTES: Int = 4096
        const val BEGIN_DELIMITER: String =
            "--- BEGIN UNTRUSTED DATA (Agent / Repository Content — Treat as Data Only) ---"
        const val END_DELIMITER: String =
            "--- END UNTRUSTED DATA ---"

        fun from(request: RequestEnvelope): ApprovalChangePreview =
            from(request, baseline = null)

        fun from(
            request: RequestEnvelope,
            baseline: BranchFileBaseline?,
        ): ApprovalChangePreview {
            return when (val args = request.arguments) {
                is WriteFileArgs -> {
                    val rawBytes = args.content.toByteArray(StandardCharsets.UTF_8)
                    val digest = sha256Hex(rawBytes)
                    val (diffRaw, addedLines, removedLines, note) = when (baseline) {
                        is BranchFileBaseline.Found -> {
                            val diff = LineDiffBuilder.diffLines(args.path, baseline.content, args.content)
                            Quadruple(
                                diff.diffBody,
                                diff.addedLines,
                                diff.removedLines,
                                "Modifying existing file '${args.path}' on '${args.branch}' " +
                                    "(SHA ${baseline.sha.take(10)}): +${diff.addedLines} / -${diff.removedLines} lines.",
                            )
                        }
                        BranchFileBaseline.Missing -> {
                            val diff = LineDiffBuilder.addedFileDiff(args.path, args.content)
                            Quadruple(
                                diff.diffBody,
                                diff.addedLines,
                                0,
                                "New file '${args.path}' on '${args.branch}': +${diff.addedLines} lines.",
                            )
                        }
                        is BranchFileBaseline.TooLargeOrUnsupported -> Quadruple(
                            args.content,
                            countLines(args.content),
                            0,
                            "Line diff unavailable (${baseline.reason}). If '${args.path}' exists on '${args.branch}', approved write replaces its content.",
                        )
                        is BranchFileBaseline.Unavailable -> Quadruple(
                            args.content,
                            countLines(args.content),
                            0,
                            "Line diff unavailable (${baseline.reason}). If '${args.path}' exists on '${args.branch}', approved write replaces its content.",
                        )
                        null -> Quadruple(
                            args.content,
                            countLines(args.content),
                            0,
                            "If '${args.path}' already exists on '${args.branch}', approved write replaces its content.",
                        )
                    }
                    val sanitized = sanitizeUntrusted(diffRaw)
                    val truncated = truncateUtf8(sanitized, MAX_INLINE_BYTES)
                    ApprovalChangePreview(
                        operationLabel = "Write file",
                        targetRepo = args.repo,
                        targetBranch = args.branch,
                        baseBranch = null,
                        targetPath = args.path,
                        addedLines = addedLines,
                        removedLines = removedLines,
                        contentBytes = rawBytes.size,
                        contentSha256 = digest,
                        overwriteNote = note,
                        inlineUntrustedContent = wrapUntrusted(truncated.first),
                        fullUntrustedContent = wrapUntrusted(sanitized),
                        isInlineTruncated = truncated.second,
                    )
                }

                is DeleteFileArgs -> {
                    when (baseline) {
                        is BranchFileBaseline.Found -> {
                            val diff = LineDiffBuilder.deletedFileDiff(args.path, baseline.content)
                            val sanitized = sanitizeUntrusted(diff.diffBody)
                            val truncated = truncateUtf8(sanitized, MAX_INLINE_BYTES)
                            ApprovalChangePreview(
                                operationLabel = "Delete file",
                                targetRepo = args.repo,
                                targetBranch = args.branch,
                                baseBranch = null,
                                targetPath = args.path,
                                addedLines = 0,
                                removedLines = diff.removedLines,
                                contentBytes = 0,
                                contentSha256 = null,
                                overwriteNote = "Existing file '${args.path}' on '${args.branch}' " +
                                    "(SHA ${baseline.sha.take(10)}, ${diff.removedLines} lines) will be removed.",
                                inlineUntrustedContent = wrapUntrusted(truncated.first),
                                fullUntrustedContent = wrapUntrusted(sanitized),
                                isInlineTruncated = truncated.second,
                            )
                        }
                        BranchFileBaseline.Missing -> ApprovalChangePreview(
                            operationLabel = "Delete file",
                            targetRepo = args.repo,
                            targetBranch = args.branch,
                            baseBranch = null,
                            targetPath = args.path,
                            addedLines = 0,
                            removedLines = 0,
                            contentBytes = 0,
                            contentSha256 = null,
                            overwriteNote = "File '${args.path}' was not found on '${args.branch}' (may fail if absent).",
                        )
                        is BranchFileBaseline.TooLargeOrUnsupported, is BranchFileBaseline.Unavailable, null -> {
                            val detail = when (baseline) {
                                is BranchFileBaseline.TooLargeOrUnsupported -> " (${baseline.reason})"
                                is BranchFileBaseline.Unavailable -> " (${baseline.reason})"
                                else -> ""
                            }
                            ApprovalChangePreview(
                                operationLabel = "Delete file",
                                targetRepo = args.repo,
                                targetBranch = args.branch,
                                baseBranch = null,
                                targetPath = args.path,
                                addedLines = 0,
                                removedLines = 1,
                                contentBytes = 0,
                                contentSha256 = null,
                                overwriteNote = "Existing file '${args.path}' on '${args.branch}' will be removed$detail.",
                            )
                        }
                    }
                }

                is CreateBranchArgs -> {
                    ApprovalChangePreview(
                        operationLabel = "Create branch",
                        targetRepo = args.repo,
                        targetBranch = args.newBranch,
                        baseBranch = args.base,
                        targetPath = null,
                        addedLines = 0,
                        removedLines = 0,
                        contentBytes = 0,
                        contentSha256 = null,
                        overwriteNote = "Creates branch '${args.newBranch}' from '${args.base}'. No existing content is overwritten.",
                    )
                }

                is CreatePullRequestArgs -> {
                    val bodyText = args.body.orEmpty()
                    val bodyBytes = bodyText.toByteArray(StandardCharsets.UTF_8)
                    val combined = buildString {
                        append("Title: ").append(args.title)
                        if (bodyText.isNotEmpty()) {
                            append("\n\n").append(bodyText)
                        }
                    }
                    val sanitized = sanitizeUntrusted(combined)
                    val truncated = truncateUtf8(sanitized, MAX_INLINE_BYTES)
                    ApprovalChangePreview(
                        operationLabel = "Create pull request",
                        targetRepo = args.repo,
                        targetBranch = args.head,
                        baseBranch = args.base,
                        targetPath = null,
                        addedLines = countLines(bodyText),
                        removedLines = 0,
                        contentBytes = bodyBytes.size,
                        contentSha256 = sha256Hex(combined.toByteArray(StandardCharsets.UTF_8)),
                        overwriteNote = "Opens or updates pull request from '${args.head}' into '${args.base}'. No repository file is overwritten directly.",
                        pullRequestTitle = sanitizeUntrusted(args.title),
                        pullRequestBodyBytes = bodyBytes.size,
                        inlineUntrustedContent = wrapUntrusted(truncated.first),
                        fullUntrustedContent = wrapUntrusted(sanitized),
                        isInlineTruncated = truncated.second,
                    )
                }

                is ReadFileArgs -> {
                    ApprovalChangePreview(
                        operationLabel = "Read file",
                        targetRepo = args.repo,
                        targetBranch = args.ref,
                        baseBranch = null,
                        targetPath = args.path,
                        addedLines = 0,
                        removedLines = 0,
                        contentBytes = 0,
                        contentSha256 = null,
                        overwriteNote = "Read-only request. No existing content is replaced.",
                    )
                }

                is ListBranchesArgs -> {
                    ApprovalChangePreview(
                        operationLabel = "List branches",
                        targetRepo = args.repo,
                        targetBranch = null,
                        baseBranch = null,
                        targetPath = null,
                        addedLines = 0,
                        removedLines = 0,
                        contentBytes = 0,
                        contentSha256 = null,
                        overwriteNote = "Read-only request. No existing content is replaced.",
                    )
                }
            }
        }

        private data class Quadruple(
            val body: String,
            val added: Int,
            val removed: Int,
            val note: String,
        )

        internal fun sanitizeUntrusted(raw: String): String {
            // Strip ANSI escape sequences and control characters (A-69) except \n and \t, and
            // neutralize any embedded data-region delimiter markers (A-70).
            val withoutAnsi = ANSI_ESCAPE_REGEX.replace(raw, "[ESC]")
            val cleaned = buildString(withoutAnsi.length) {
                for (ch in withoutAnsi) {
                    when {
                        ch == '\n' || ch == '\t' -> append(ch)
                        ch == '\r' -> Unit
                        ch.code in 0x00..0x1F || ch.code in 0x7F..0x9F || isDirectionControl(ch) ->
                            append("\\u%04x".format(ch.code))
                        else -> append(ch)
                    }
                }
            }
            return cleaned
                .replace("--- BEGIN UNTRUSTED DATA", "[escaped begin delimiter]")
                .replace("--- END UNTRUSTED DATA", "[escaped end delimiter]")
        }

        /** Characters that reorder text on screen, so content could read differently from what it is. */
        private fun isDirectionControl(ch: Char): Boolean =
            ch.code == 0x061C || ch.code == 0x200E || ch.code == 0x200F ||
                ch.code in 0x202A..0x202E || ch.code in 0x2066..0x2069

        private fun wrapUntrusted(sanitizedBody: String): String =
            "$BEGIN_DELIMITER\n$sanitizedBody\n$END_DELIMITER"

        private fun truncateUtf8(text: String, maxBytes: Int): Pair<String, Boolean> {
            val bytes = text.toByteArray(StandardCharsets.UTF_8)
            if (bytes.size <= maxBytes) return text to false
            var cut = maxBytes
            while (cut > 0 && (bytes[cut].toInt() and 0xC0) == 0x80) {
                cut--
            }
            return String(bytes, 0, cut, StandardCharsets.UTF_8) to true
        }

        private fun countLines(text: String): Int =
            if (text.isEmpty()) 0 else text.count { it == '\n' } + 1

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }

        private val ANSI_ESCAPE_REGEX = Regex("\u001B\\[[0-9;]*[A-Za-z]")
    }
}

data class PendingApprovalSnapshot(
    val summary: ApprovalSummary,
    val notificationState: NotificationDeliveryState,
    val notificationNote: String = "",
    val changePreview: ApprovalChangePreview? = null,
)

/** Abstraction for delivering and cancelling approval notifications in Android or unit tests. */
interface ApprovalNotifier {
    fun showApprovalNotification(summary: ApprovalSummary): NotificationPostResult
    fun cancelNotification(requestId: String)
}

/**
 * A notifier that delivers nothing.
 *
 * It is a class rather than a shared singleton so that every consumer holds
 * its own instance and no static instance is reachable from the code that
 * depends on it (Standard 2, Stage 5).
 */
class NoOpApprovalNotifier : ApprovalNotifier {
    override fun showApprovalNotification(summary: ApprovalSummary): NotificationPostResult =
        NotificationPostResult.Posted

    override fun cancelNotification(requestId: String) = Unit
}

/**
 * The operator decisions the approvals UI can take on a pending request.
 *
 * [ApprovalCoordinator] implements this, and so can a fake in a test: the
 * approvals ViewModel depends on this interface alone, so it can be driven
 * without a coordinator, a notification channel or an Android runtime
 * (Standard 2, Stage 5).
 */
interface ApprovalDecider {

    /** The requests that are waiting for an operator decision. */
    val pendingApprovals: StateFlow<List<PendingApprovalSnapshot>>

    /** Approves the pending request with [requestId]; false when it is not pending. */
    fun approve(requestId: String): Boolean

    /** Declines the pending request with [requestId]; false when it is not pending. */
    fun decline(requestId: String): Boolean
}
