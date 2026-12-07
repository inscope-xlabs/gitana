package com.inscopexlabs.gitana.bbranch.delivery.patch

import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Outcome of parsing a unified diff payload.
 */
sealed class PatchParseResult {
    data class Success(val patch: ParsedPatch) : PatchParseResult()
    data class Failure(val rejections: List<PatchRejection>) : PatchParseResult()
}

/**
 * Strict, fail-closed parser for standard multi-file unified diffs (`unified_diff_v1`).
 *
 * Documented parser policy:
 * - Input bytes must be valid UTF-8 with no malformed byte sequences.
 * - Line endings on diff transport lines normalize `\r\n` to `\n`; trailing file newlines
 *   are preserved and controlled by `\ No newline at end of file`.
 * - `---` / `+++` headers and hunk bodies are authoritative. `diff --git` headers are
 *   accepted only as supplementary metadata and must agree with `---` / `+++`.
 * - Rejects `git format-patch` email series, binary patches, symlinks (`120000`),
 *   submodules (`160000`), file mode/executable changes, Git rename/copy headers without
 *   explicit delete+add hunks, truncated hunks, and duplicate/case-colliding file sections.
 */
object UnifiedDiffParser {

    /** Version identifier recorded on every parsed patch manifest. */
    const val PARSER_VERSION: String = "unified_diff_v1/1.0"

    private val HUNK_HEADER_REGEX = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(.*)$""")
    private val FORMAT_PATCH_FROM_REGEX = Regex("""^From [0-9a-fA-F]{40} .*""")
    private val INDEX_HEADER_REGEX = Regex("""^index [0-9a-fA-F]+\.\.[0-9a-fA-F]+(?: ([0-9]{6}))?$""")

    /**
     * Validates UTF-8 encoding of [bytes] and parses the unified diff.
     */
    fun parse(bytes: ByteArray, correlationId: String): PatchParseResult {
        if (bytes.isEmpty()) {
            return PatchParseResult.Failure(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_EMPTY,
                        correlationId,
                        "The patch payload is empty.",
                        retryable = true,
                    ),
                ),
            )
        }
        val text = decodeStrictUtf8(bytes)
            ?: return PatchParseResult.Failure(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_INVALID_UTF8,
                        correlationId,
                        "The patch payload contains invalid UTF-8 bytes.",
                        retryable = true,
                    ),
                ),
            )
        return parse(text, correlationId)
    }

    /**
     * Parses unified diff [text].
     */
    fun parse(text: String, correlationId: String): PatchParseResult {
        if (text.isBlank()) {
            return PatchParseResult.Failure(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_EMPTY,
                        correlationId,
                        "The patch text is empty.",
                        retryable = true,
                    ),
                ),
            )
        }

        val rawLines = splitTransportLines(text)
        val sections = mutableListOf<PatchFileSection>()
        val seenKeys = mutableSetOf<String>()
        var index = 0

        while (index < rawLines.size) {
            val current = rawLines[index]
            if (current.isBlank()) {
                index++
                continue
            }

            if (isFormatPatchHeader(rawLines, index)) {
                return PatchParseResult.Failure(
                    listOf(
                        rejection(
                            PatchRejectionCode.PATCH_FORMAT_UNSUPPORTED,
                            correlationId,
                            "Git format-patch email series are not supported in POC v2; supply a standard unified diff.",
                            line = index + 1,
                        ),
                    ),
                )
            }

            if (isBinaryMarker(current)) {
                return PatchParseResult.Failure(
                    listOf(
                        rejection(
                            PatchRejectionCode.PATCH_BINARY_UNSUPPORTED,
                            correlationId,
                            "Binary patches are not supported; only regular UTF-8 text files may be patched.",
                            line = index + 1,
                        ),
                    ),
                )
            }

            var diffGitLine: String? = null
            var diffGitLineNumber: Int? = null
            if (current.startsWith("diff ")) {
                if (!current.startsWith("diff --git ")) {
                    return PatchParseResult.Failure(
                        listOf(
                            rejection(
                                PatchRejectionCode.PATCH_FORMAT_UNSUPPORTED,
                                correlationId,
                                "Unsupported diff header at line ${index + 1}; use standard unified diff headers.",
                                line = index + 1,
                            ),
                        ),
                    )
                }
                if (current.removePrefix("diff --git ").startsWith("\"")) {
                    return PatchParseResult.Failure(
                        listOf(
                            rejection(
                                PatchRejectionCode.PATCH_MALFORMED,
                                correlationId,
                                "Quoted paths in `diff --git` header are not supported at line ${index + 1}.",
                                line = index + 1,
                            ),
                        ),
                    )
                }
                diffGitLine = current
                diffGitLineNumber = index + 1
                index++

                while (index < rawLines.size && !rawLines[index].startsWith("--- ")) {
                    val meta = rawLines[index]
                    if (meta.isBlank() || meta.startsWith("diff ")) {
                        return PatchParseResult.Failure(
                            listOf(
                                rejection(
                                    PatchRejectionCode.PATCH_TRUNCATED,
                                    correlationId,
                                    "File section starting with `diff --git` ended before `---` / `+++` headers.",
                                    line = index + 1,
                                ),
                            ),
                        )
                    }
                    val metaFailure = checkGitMetadataLine(meta, diffGitLine, correlationId, index + 1)
                    if (metaFailure != null) {
                        return PatchParseResult.Failure(listOf(metaFailure))
                    }
                    index++
                }
            }

            if (index >= rawLines.size || !rawLines[index].startsWith("--- ")) {
                val msg = if (diffGitLine != null) {
                    "Missing `---` header after `diff --git` at line ${diffGitLineNumber ?: (index + 1)}."
                } else {
                    "Unexpected text outside unified diff file section at line ${index + 1}."
                }
                val code = if (diffGitLine != null) {
                    PatchRejectionCode.PATCH_TRUNCATED
                } else {
                    PatchRejectionCode.PATCH_MALFORMED
                }
                return PatchParseResult.Failure(
                    listOf(rejection(code, correlationId, msg, line = index + 1)),
                )
            }

            val oldHeaderLine = rawLines[index]
            val oldHeaderLineNumber = index + 1
            index++
            if (index >= rawLines.size || !rawLines[index].startsWith("+++ ")) {
                return PatchParseResult.Failure(
                    listOf(
                        rejection(
                            PatchRejectionCode.PATCH_TRUNCATED,
                            correlationId,
                            "Expected `+++` header after `---` at line $oldHeaderLineNumber.",
                            line = oldHeaderLineNumber,
                        ),
                    ),
                )
            }
            val newHeaderLine = rawLines[index]
            val newHeaderLineNumber = index + 1
            index++

            val oldParsed = parseHeaderPath(oldHeaderLine.removePrefix("--- "), expectedPrefix = "a/")
                ?: return PatchParseResult.Failure(
                    listOf(
                        rejection(
                            PatchRejectionCode.PATCH_MALFORMED,
                            correlationId,
                            "Malformed or unprefixed `---` file header at line $oldHeaderLineNumber.",
                            line = oldHeaderLineNumber,
                        ),
                    ),
                )
            val newParsed = parseHeaderPath(newHeaderLine.removePrefix("+++ "), expectedPrefix = "b/")
                ?: return PatchParseResult.Failure(
                    listOf(
                        rejection(
                            PatchRejectionCode.PATCH_MALFORMED,
                            correlationId,
                            "Malformed or unprefixed `+++` file header at line $newHeaderLineNumber.",
                            line = newHeaderLineNumber,
                        ),
                    ),
                )
            val oldPath = oldParsed.path
            val newPath = newParsed.path

            if (oldPath == null && newPath == null) {
                return PatchParseResult.Failure(
                    listOf(
                        rejection(
                            PatchRejectionCode.PATCH_MALFORMED,
                            correlationId,
                            "Both `---` and `+++` cannot be `/dev/null`.",
                            line = oldHeaderLineNumber,
                        ),
                    ),
                )
            }

            val kind = when {
                oldPath == null -> PatchChangeKind.ADD
                newPath == null -> PatchChangeKind.DELETE
                else -> {
                    if (PathPolicy.canonical(oldPath) != PathPolicy.canonical(newPath)) {
                        return PatchParseResult.Failure(
                            listOf(
                                rejection(
                                    PatchRejectionCode.PATCH_FORMAT_UNSUPPORTED,
                                    correlationId,
                                    "In-place path mismatch between `$oldPath` and `$newPath`; represent renames as separate delete and add sections.",
                                    path = newPath,
                                    line = newHeaderLineNumber,
                                ),
                            ),
                        )
                    }
                    PatchChangeKind.MODIFY
                }
            }

            val effectivePath = newPath ?: oldPath!!
            var diffGitPaths: Pair<String, String>? = null
            if (diffGitLine != null) {
                val expectedOld = oldPath ?: effectivePath
                val expectedNew = newPath ?: effectivePath
                val parsedGit = parseDiffGitHeader(diffGitLine, expectedOld, expectedNew)
                    ?: return PatchParseResult.Failure(
                        listOf(
                            rejection(
                                PatchRejectionCode.PATCH_MALFORMED,
                                correlationId,
                                "`diff --git` header does not match `---`/`+++` headers for `$effectivePath`.",
                                path = effectivePath,
                                line = diffGitLineNumber ?: oldHeaderLineNumber,
                            ),
                        ),
                    )
                diffGitPaths = parsedGit
            }

            val duplicateKey = PathPolicy.duplicateKey(effectivePath)
            if (!seenKeys.add(duplicateKey)) {
                return PatchParseResult.Failure(
                    listOf(
                        rejection(
                            PatchRejectionCode.PATCH_DUPLICATE_OR_CONFLICTING_FILE,
                            correlationId,
                            "Duplicate or case-colliding file section for `$effectivePath`.",
                            path = effectivePath,
                            line = oldHeaderLineNumber,
                        ),
                    ),
                )
            }

            // Parse hunks for this file section.
            val hunks = mutableListOf<PatchHunk>()
            while (index < rawLines.size) {
                val line = rawLines[index]
                if (line.startsWith("diff ") || line.startsWith("--- ")) {
                    break
                }
                if (line.isBlank()) {
                    // Blank line outside a hunk ends the section unless another hunk follows after blank lines.
                    var probe = index + 1
                    while (probe < rawLines.size && rawLines[probe].isBlank()) {
                        probe++
                    }
                    if (probe >= rawLines.size || rawLines[probe].startsWith("diff ") || rawLines[probe].startsWith("--- ")) {
                        index = probe
                        break
                    }
                    return PatchParseResult.Failure(
                        listOf(
                            rejection(
                                PatchRejectionCode.PATCH_MALFORMED,
                                correlationId,
                                "Unexpected blank line inside file section for `$effectivePath` at line ${index + 1}.",
                                path = effectivePath,
                                line = index + 1,
                            ),
                        ),
                    )
                }
                if (isBinaryMarker(line)) {
                    return PatchParseResult.Failure(
                        listOf(
                            rejection(
                                PatchRejectionCode.PATCH_BINARY_UNSUPPORTED,
                                correlationId,
                                "Binary patches are not supported (`$effectivePath`).",
                                path = effectivePath,
                                line = index + 1,
                            ),
                        ),
                    )
                }
                if (!line.startsWith("@@ ")) {
                    return PatchParseResult.Failure(
                        listOf(
                            rejection(
                                PatchRejectionCode.PATCH_MALFORMED,
                                correlationId,
                                "Expected hunk header `@@ ... @@` for `$effectivePath` at line ${index + 1}.",
                                path = effectivePath,
                                line = index + 1,
                            ),
                        ),
                    )
                }
                val hunkResult = parseHunk(rawLines, index, effectivePath, hunks.size + 1, correlationId)
                when (hunkResult) {
                    is HunkParseResult.Failure -> return PatchParseResult.Failure(listOf(hunkResult.rejection))
                    is HunkParseResult.Success -> {
                        hunks += hunkResult.hunk
                        index = hunkResult.nextIndex
                    }
                }
            }

            if (hunks.isEmpty()) {
                return PatchParseResult.Failure(
                    listOf(
                        rejection(
                            PatchRejectionCode.PATCH_TRUNCATED,
                            correlationId,
                            "File section for `$effectivePath` has no hunks.",
                            path = effectivePath,
                            line = newHeaderLineNumber,
                        ),
                    ),
                )
            }

            val semanticError = validateSectionSemantics(kind, effectivePath, hunks, correlationId, oldHeaderLineNumber)
            if (semanticError != null) {
                return PatchParseResult.Failure(listOf(semanticError))
            }

            sections += PatchFileSection(
                oldPath = oldPath,
                newPath = newPath,
                kind = kind,
                effectivePath = effectivePath,
                hunks = hunks,
                diffGitPaths = diffGitPaths,
            )
        }

        if (sections.isEmpty()) {
            return PatchParseResult.Failure(
                listOf(
                    rejection(
                        PatchRejectionCode.PATCH_EMPTY,
                        correlationId,
                        "No unified diff file sections were found.",
                        retryable = true,
                    ),
                ),
            )
        }

        return PatchParseResult.Success(ParsedPatch(files = sections))
    }

    private sealed class HunkParseResult {
        data class Success(val hunk: PatchHunk, val nextIndex: Int) : HunkParseResult()
        data class Failure(val rejection: PatchRejection) : HunkParseResult()
    }

    private fun parseHunk(
        lines: List<String>,
        startIndex: Int,
        path: String,
        hunkNumber: Int,
        correlationId: String,
    ): HunkParseResult {
        val header = lines[startIndex]
        val match = HUNK_HEADER_REGEX.matchEntire(header)
            ?: return HunkParseResult.Failure(
                rejection(
                    PatchRejectionCode.PATCH_MALFORMED,
                    correlationId,
                    "Malformed hunk header `$header` in `$path`.",
                    path = path,
                    hunkIndex = hunkNumber,
                    line = startIndex + 1,
                ),
            )

        val oldStart = match.groupValues[1].toIntOrNull()
        val oldCount = if (match.groupValues[2].isEmpty()) 1 else match.groupValues[2].toIntOrNull()
        val newStart = match.groupValues[3].toIntOrNull()
        val newCount = if (match.groupValues[4].isEmpty()) 1 else match.groupValues[4].toIntOrNull()
        if (oldStart == null || oldCount == null || newStart == null || newCount == null ||
            (oldCount == 0 && newCount == 0)
        ) {
            return HunkParseResult.Failure(
                rejection(
                    PatchRejectionCode.PATCH_MALFORMED,
                    correlationId,
                    "Invalid line range in hunk header `$header` of `$path`.",
                    path = path,
                    hunkIndex = hunkNumber,
                    line = startIndex + 1,
                ),
            )
        }

        var remainingOld = oldCount
        var remainingNew = newCount
        val body = mutableListOf<PatchLine>()
        var noNewlineAtOldEnd = false
        var noNewlineAtNewEnd = false
        var lastKind: PatchLineKind? = null
        var cursor = startIndex + 1

        while (cursor < lines.size && (remainingOld > 0 || remainingNew > 0)) {
            val raw = lines[cursor]
            if (raw.startsWith("diff ") || raw.startsWith("--- ") || raw.startsWith("@@ ")) {
                return HunkParseResult.Failure(
                    rejection(
                        PatchRejectionCode.PATCH_TRUNCATED,
                        correlationId,
                        "Hunk $hunkNumber of `$path` is truncated before reaching its declared line counts.",
                        path = path,
                        hunkIndex = hunkNumber,
                        line = cursor + 1,
                    ),
                )
            }
            if (raw == "\\ No newline at end of file") {
                if (lastKind == null) {
                    return HunkParseResult.Failure(
                        rejection(
                            PatchRejectionCode.PATCH_MALFORMED,
                            correlationId,
                            "Unexpected `\\ No newline at end of file` marker at start of hunk $hunkNumber in `$path`.",
                            path = path,
                            hunkIndex = hunkNumber,
                            line = cursor + 1,
                        ),
                    )
                }
                when (lastKind) {
                    PatchLineKind.ADD -> noNewlineAtNewEnd = true
                    PatchLineKind.REMOVE -> noNewlineAtOldEnd = true
                    PatchLineKind.CONTEXT -> {
                        noNewlineAtOldEnd = true
                        noNewlineAtNewEnd = true
                    }
                }
                cursor++
                continue
            }
            if (raw.isEmpty()) {
                return HunkParseResult.Failure(
                    rejection(
                        PatchRejectionCode.PATCH_TRUNCATED,
                        correlationId,
                        "Hunk $hunkNumber of `$path` contains an unprefixed empty line at line ${cursor + 1}.",
                        path = path,
                        hunkIndex = hunkNumber,
                        line = cursor + 1,
                    ),
                )
            }
            when (raw[0]) {
                ' ' -> {
                    body += PatchLine(PatchLineKind.CONTEXT, raw.substring(1))
                    remainingOld--
                    remainingNew--
                    lastKind = PatchLineKind.CONTEXT
                }
                '-' -> {
                    body += PatchLine(PatchLineKind.REMOVE, raw.substring(1))
                    remainingOld--
                    lastKind = PatchLineKind.REMOVE
                }
                '+' -> {
                    body += PatchLine(PatchLineKind.ADD, raw.substring(1))
                    remainingNew--
                    lastKind = PatchLineKind.ADD
                }
                else -> {
                    return HunkParseResult.Failure(
                        rejection(
                            PatchRejectionCode.PATCH_MALFORMED,
                            correlationId,
                            "Unexpected hunk line prefix `${raw[0]}` in hunk $hunkNumber of `$path` at line ${cursor + 1}.",
                            path = path,
                            hunkIndex = hunkNumber,
                            line = cursor + 1,
                        ),
                    )
                }
            }
            if (remainingOld < 0 || remainingNew < 0) {
                return HunkParseResult.Failure(
                    rejection(
                        PatchRejectionCode.PATCH_MALFORMED,
                        correlationId,
                        "Hunk $hunkNumber of `$path` has more lines than declared in `$header`.",
                        path = path,
                        hunkIndex = hunkNumber,
                        line = cursor + 1,
                    ),
                )
            }
            cursor++
        }

        if (remainingOld != 0 || remainingNew != 0) {
            return HunkParseResult.Failure(
                rejection(
                    PatchRejectionCode.PATCH_TRUNCATED,
                    correlationId,
                    "Hunk $hunkNumber of `$path` ended before its declared line counts were satisfied.",
                    path = path,
                    hunkIndex = hunkNumber,
                    line = cursor,
                ),
            )
        }

        // Consume trailing `\ No newline at end of file` markers right after the final hunk line.
        while (cursor < lines.size && lines[cursor] == "\\ No newline at end of file") {
            when (lastKind) {
                PatchLineKind.ADD -> noNewlineAtNewEnd = true
                PatchLineKind.REMOVE -> noNewlineAtOldEnd = true
                PatchLineKind.CONTEXT -> {
                    noNewlineAtOldEnd = true
                    noNewlineAtNewEnd = true
                }
                null -> {}
            }
            cursor++
        }

        // Reject stray diff body lines immediately following a completed hunk.
        if (cursor < lines.size) {
            val next = lines[cursor]
            if (next.isNotEmpty() &&
                (next[0] == '+' || next[0] == '-' || next[0] == ' ') &&
                !next.startsWith("--- ")
            ) {
                return HunkParseResult.Failure(
                    rejection(
                        PatchRejectionCode.PATCH_MALFORMED,
                        correlationId,
                        "Hunk $hunkNumber of `$path` has extra lines beyond its declared count.",
                        path = path,
                        hunkIndex = hunkNumber,
                        line = cursor + 1,
                    ),
                )
            }
        }

        return HunkParseResult.Success(
            hunk = PatchHunk(
                oldStart = oldStart,
                oldCount = oldCount,
                newStart = newStart,
                newCount = newCount,
                header = header,
                lines = body,
                noNewlineAtOldEnd = noNewlineAtOldEnd,
                noNewlineAtNewEnd = noNewlineAtNewEnd,
            ),
            nextIndex = cursor,
        )
    }

    private fun validateSectionSemantics(
        kind: PatchChangeKind,
        path: String,
        hunks: List<PatchHunk>,
        correlationId: String,
        headerLine: Int,
    ): PatchRejection? {
        when (kind) {
            PatchChangeKind.ADD -> {
                if (hunks.size != 1) {
                    return rejection(
                        PatchRejectionCode.PATCH_MALFORMED,
                        correlationId,
                        "Addition of `$path` must contain exactly one hunk.",
                        path = path,
                        line = headerLine,
                    )
                }
                val hunk = hunks.first()
                if (hunk.oldCount != 0 || hunk.lines.any { it.kind != PatchLineKind.ADD }) {
                    return rejection(
                        PatchRejectionCode.PATCH_MALFORMED,
                        correlationId,
                        "Addition of `$path` may only contain added lines (`+`) with old count 0.",
                        path = path,
                        hunkIndex = 1,
                        line = headerLine,
                    )
                }
            }
            PatchChangeKind.DELETE -> {
                if (hunks.size != 1) {
                    return rejection(
                        PatchRejectionCode.PATCH_MALFORMED,
                        correlationId,
                        "Deletion of `$path` must contain exactly one hunk.",
                        path = path,
                        line = headerLine,
                    )
                }
                val hunk = hunks.first()
                if (hunk.newCount != 0 || hunk.lines.any { it.kind != PatchLineKind.REMOVE }) {
                    return rejection(
                        PatchRejectionCode.PATCH_MALFORMED,
                        correlationId,
                        "Deletion of `$path` may only contain removed lines (`-`) with new count 0.",
                        path = path,
                        hunkIndex = 1,
                        line = headerLine,
                    )
                }
            }
            PatchChangeKind.MODIFY -> {
                var minStart = 1
                hunks.forEachIndexed { index, hunk ->
                    if (hunk.oldStart < minStart) {
                        return rejection(
                            PatchRejectionCode.PATCH_MALFORMED,
                            correlationId,
                            "Hunks in `$path` are overlapping or out of order at hunk ${index + 1}.",
                            path = path,
                            hunkIndex = index + 1,
                            line = headerLine,
                        )
                    }
                    minStart = hunk.oldStart + hunk.oldCount
                }
            }
        }
        return null
    }

    private fun checkGitMetadataLine(
        line: String,
        path: String,
        correlationId: String,
        lineNumber: Int,
    ): PatchRejection? {
        if (isBinaryMarker(line)) {
            return rejection(
                PatchRejectionCode.PATCH_BINARY_UNSUPPORTED,
                correlationId,
                "Binary patches are not supported (`$path`).",
                path = path,
                line = lineNumber,
            )
        }
        return when {
            line.startsWith("old mode ") || line.startsWith("new mode ") ->
                rejection(
                    PatchRejectionCode.PATCH_MODE_UNSUPPORTED,
                    correlationId,
                    "File mode changes are not supported (`$path`).",
                    path = path,
                    line = lineNumber,
                )
            line.startsWith("new file mode ") -> {
                val mode = line.removePrefix("new file mode ").trim()
                if (mode != REGULAR_FILE_MODE) {
                    rejection(
                        PatchRejectionCode.PATCH_MODE_UNSUPPORTED,
                        correlationId,
                        "Unsupported file mode `$mode` on new file `$path`; only regular text file mode $REGULAR_FILE_MODE is supported.",
                        path = path,
                        line = lineNumber,
                    )
                } else {
                    null
                }
            }
            line.startsWith("deleted file mode ") -> {
                val mode = line.removePrefix("deleted file mode ").trim()
                if (mode != REGULAR_FILE_MODE) {
                    rejection(
                        PatchRejectionCode.PATCH_MODE_UNSUPPORTED,
                        correlationId,
                        "Unsupported file mode `$mode` on deleted file `$path`; only regular text file mode $REGULAR_FILE_MODE is supported.",
                        path = path,
                        line = lineNumber,
                    )
                } else {
                    null
                }
            }
            line.startsWith("index ") -> {
                val match = INDEX_HEADER_REGEX.matchEntire(line)
                    ?: return rejection(
                        PatchRejectionCode.PATCH_MALFORMED,
                        correlationId,
                        "Malformed git `index` header on `$path`.",
                        path = path,
                        line = lineNumber,
                    )
                val mode = match.groupValues[1]
                if (mode.isNotEmpty() && mode != REGULAR_FILE_MODE) {
                    rejection(
                        PatchRejectionCode.PATCH_MODE_UNSUPPORTED,
                        correlationId,
                        "Unsupported file mode `$mode` in `index` header of `$path`.",
                        path = path,
                        line = lineNumber,
                    )
                } else {
                    null
                }
            }
            line.startsWith("Subproject commit ") ->
                rejection(
                    PatchRejectionCode.PATCH_MODE_UNSUPPORTED,
                    correlationId,
                    "Submodule changes are not supported (`$path`).",
                    path = path,
                    line = lineNumber,
                )
            line.startsWith("rename from ") ||
                line.startsWith("rename to ") ||
                line.startsWith("copy from ") ||
                line.startsWith("copy to ") ||
                line.startsWith("similarity index ") ||
                line.startsWith("dissimilarity index ") ->
                rejection(
                    PatchRejectionCode.PATCH_FORMAT_UNSUPPORTED,
                    correlationId,
                    "Git rename/copy headers are not supported (`$path`); represent renames as explicit delete plus add sections.",
                    path = path,
                    line = lineNumber,
                )
            else ->
                rejection(
                    PatchRejectionCode.PATCH_FORMAT_UNSUPPORTED,
                    correlationId,
                    "Unsupported metadata line `$line` in `$path`.",
                    path = path,
                    line = lineNumber,
                )
        }
    }

    private fun parseDiffGitHeader(
        line: String,
        expectedOld: String,
        expectedNew: String,
    ): Pair<String, String>? {
        val rest = line.removePrefix("diff --git ")
        if (rest.startsWith("\"") || rest.contains("\"")) {
            return null
        }
        val expectedCanonical = "a/${PathPolicy.canonical(expectedOld)} b/${PathPolicy.canonical(expectedNew)}"
        val expectedRaw = "a/$expectedOld b/$expectedNew"
        if (rest != expectedRaw && PathPolicy.canonical(rest) != expectedCanonical) {
            return null
        }
        return expectedOld to expectedNew
    }

    private fun parseHeaderPath(rawHeader: String, expectedPrefix: String): ParsedHeaderPath? {
        val token = rawHeader.substringBefore('\t').trimEnd()
        if (token.isEmpty() || token.startsWith("\"")) {
            return null
        }
        if (token == "/dev/null") {
            return ParsedHeaderPath(null)
        }
        if (!token.startsWith(expectedPrefix)) {
            return null
        }
        val rel = token.removePrefix(expectedPrefix)
        if (rel.isEmpty()) {
            return null
        }
        return ParsedHeaderPath(rel)
    }

    @JvmInline
    private value class ParsedHeaderPath(val path: String?)

    private fun isFormatPatchHeader(lines: List<String>, index: Int): Boolean {
        val line = lines[index]
        if (FORMAT_PATCH_FROM_REGEX.matches(line)) {
            return true
        }
        if (line.startsWith("From: ") && index + 1 < lines.size &&
            (lines[index + 1].startsWith("Date: ") || lines[index + 1].startsWith("Subject: "))
        ) {
            return true
        }
        return false
    }

    private fun isBinaryMarker(line: String): Boolean =
        line == "GIT binary patch" ||
            (line.startsWith("Binary files ") && line.endsWith(" differ")) ||
            (line.startsWith("Files ") && line.endsWith(" differ"))

    private fun splitTransportLines(text: String): List<String> {
        val normalized = text.replace("\r\n", "\n")
        val lines = normalized.split("\n")
        return if (normalized.endsWith("\n")) lines.dropLast(1) else lines
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun rejection(
        code: PatchRejectionCode,
        correlationId: String,
        message: String,
        path: String? = null,
        hunkIndex: Int? = null,
        line: Int? = null,
        retryable: Boolean = false,
    ): PatchRejection = PatchRejection(
        code = code,
        component = "parser",
        operation = "parse",
        retryable = retryable,
        correlationId = correlationId,
        message = message,
        path = path,
        hunkIndex = hunkIndex,
        line = line,
    )

    private const val REGULAR_FILE_MODE = "100644"
}
