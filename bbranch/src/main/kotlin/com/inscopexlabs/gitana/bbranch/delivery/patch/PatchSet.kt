package com.inscopexlabs.gitana.bbranch.delivery.patch

import com.inscopexlabs.gitana.bbranch.contract.Transport

/** How the patch payload entered the application. */
enum class PatchInputMethod(val wireName: String) {
    PASTE("paste"),
    FILE_PICKER("file_picker"),
    SHARE_TARGET("share_target"),
}

/** File operation represented by a parsed unified diff section. */
enum class PatchChangeKind {
    ADD,
    MODIFY,
    DELETE,
}

/** Line operation inside a unified diff hunk. */
enum class PatchLineKind {
    CONTEXT,
    ADD,
    REMOVE,
}

/**
 * One line inside a unified diff hunk.
 *
 * @property kind whether the line is unchanged context, added, or removed.
 * @property text exact line text without the leading diff marker or trailing newline.
 */
data class PatchLine(
    val kind: PatchLineKind,
    val text: String,
)

/**
 * One hunk in a unified diff file section.
 *
 * @property oldStart 1-based start line in the old file (0 for new-file additions).
 * @property oldCount expected number of context + removed lines.
 * @property newStart 1-based start line in the new file (0 for deletions).
 * @property newCount expected number of context + added lines.
 * @property header raw `@@ ... @@` header text.
 * @property lines ordered hunk lines.
 * @property noNewlineAtOldEnd true when `\ No newline at end of file` applied to the old side.
 * @property noNewlineAtNewEnd true when `\ No newline at end of file` applied to the new side.
 */
data class PatchHunk(
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int,
    val header: String,
    val lines: List<PatchLine>,
    val noNewlineAtOldEnd: Boolean = false,
    val noNewlineAtNewEnd: Boolean = false,
)

/**
 * One file section parsed from a standard multi-file unified diff.
 *
 * @property oldPath repository-relative old path (null for additions from `/dev/null`).
 * @property newPath repository-relative new path (null for deletions to `/dev/null`).
 * @property kind operation type derived from `---` / `+++` headers.
 * @property effectivePath repository-relative target path of this file section.
 * @property hunks ordered hunks for this file.
 * @property diffGitPaths supplementary `diff --git` paths when present.
 */
data class PatchFileSection(
    val oldPath: String?,
    val newPath: String?,
    val kind: PatchChangeKind,
    val effectivePath: String,
    val hunks: List<PatchHunk>,
    val diffGitPaths: Pair<String, String>? = null,
) {
    /** Renders normalized unified diff text for this file section. */
    fun renderNormalizedDiff(): String = buildString {
        append("--- ")
        append(if (oldPath == null) "/dev/null" else "a/$oldPath")
        append('\n')
        append("+++ ")
        append(if (newPath == null) "/dev/null" else "b/$newPath")
        append('\n')
        hunks.forEach { hunk ->
            append(hunk.header).append('\n')
            var lastOldIdx = -1
            var lastNewIdx = -1
            hunk.lines.forEachIndexed { idx, line ->
                if (line.kind != PatchLineKind.ADD) lastOldIdx = idx
                if (line.kind != PatchLineKind.REMOVE) lastNewIdx = idx
            }
            hunk.lines.forEachIndexed { idx, line ->
                val prefix = when (line.kind) {
                    PatchLineKind.CONTEXT -> ' '
                    PatchLineKind.ADD -> '+'
                    PatchLineKind.REMOVE -> '-'
                }
                append(prefix).append(line.text).append('\n')
                if (hunk.noNewlineAtOldEnd && idx == lastOldIdx && line.kind != PatchLineKind.ADD) {
                    append("\\ No newline at end of file\n")
                }
                if (hunk.noNewlineAtNewEnd && idx == lastNewIdx && line.kind == PatchLineKind.ADD) {
                    append("\\ No newline at end of file\n")
                }
            }
        }
    }
}

/**
 * Result of parsing a unified diff payload.
 */
data class ParsedPatch(
    val files: List<PatchFileSection>,
    val parserVersion: String = UnifiedDiffParser.PARSER_VERSION,
)

/**
 * Explicit operator confirmation bound to the exact admitted patch digest and staged tree digest.
 */
data class OperatorAuthorization(
    val operatorLogin: String,
    val authorizedAtMillis: Long,
    val patchSetId: String,
    val payloadSha256: String,
    val stagedTreeDigest: String,
)

/**
 * Types of audit events recorded during patch intake and publication.
 */
enum class PatchAuditEventType {
    PATCH_RECEIVED,
    PATCH_DIGEST_COMPUTED,
    BASELINE_CHECKED,
    PARSER_RESULT,
    PATH_POLICY_RESULT,
    VALIDATION_RESULT,
    PREVIEW_PRESENTED,
    OPERATOR_DECISION,
    COMMIT_CREATED,
    BRANCH_REF_UPDATED,
    POST_WRITE_VERIFIED,
    FAILURE_OR_RECONCILIATION,
}

/**
 * One non-secret audit record event from the patch pipeline.
 */
data class PatchAuditEvent(
    val timestampMillis: Long,
    val type: PatchAuditEventType,
    val message: String,
    val correlationId: String,
)

/**
 * Authoritative patch metadata created and verified by Gitana (POC v2 addendum section 4.3).
 */
data class PatchMetadata(
    val patchSetId: String,
    val taskId: String,
    val executionId: String,
    val attempt: Int,
    val contractDigest: String,
    val repository: String,
    val taskBranch: String,
    val expectedBaseRevision: String,
    val receivedTimestampMillis: Long,
    val inputMethod: PatchInputMethod,
    val format: String = Transport.UNIFIED_DIFF_V1,
    val byteLength: Long,
    val payloadSha256: String,
    val parserVersion: String,
    val derivedChangedPaths: List<String>,
    val validationOutcome: String,
    val commitSha: String? = null,
    val operatorAuthorization: OperatorAuthorization? = null,
)

/**
 * One file materialized in the isolated in-memory staged snapshot.
 *
 * @property path canonical repository-relative path.
 * @property kind operation performed on this path.
 * @property oldBytes original UTF-8 bytes at baseline, or null for additions.
 * @property newBytes resulting UTF-8 bytes, or null for deletions.
 * @property resultSha256 SHA-256 of [newBytes], or empty string for deletions.
 * @property validationState outcome of pinned validators ("passed" or "failed").
 * @property validationMessage plain-language summary of validation.
 * @property diffText normalized unified diff text for this file section.
 */
data class StagedPatchFile(
    val path: String,
    val kind: PatchChangeKind,
    val oldBytes: ByteArray?,
    val newBytes: ByteArray?,
    val resultSha256: String,
    val validationState: String,
    val validationMessage: String,
    val diffText: String,
)

/**
 * In-memory admitted patch set ready for operator review and explicit authorization.
 */
data class AdmittedPatchSet(
    val metadata: PatchMetadata,
    val parsed: ParsedPatch,
    val stagedFiles: List<StagedPatchFile>,
    val preview: PatchPreview,
    val auditEvents: List<PatchAuditEvent>,
)
