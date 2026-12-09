package com.inscopexlabs.gitana.gitbridge.approval

/**
 * Outcome of reading an existing file on the target branch before presenting an
 * approval diff preview (`IR-014`, plan task F5).
 */
sealed interface BranchFileBaseline {
    data class Found(val content: String, val sha: String) : BranchFileBaseline
    data object Missing : BranchFileBaseline
    data class TooLargeOrUnsupported(val reason: String) : BranchFileBaseline
    data class Unavailable(val reason: String) : BranchFileBaseline
}

/**
 * Strictly read-only baseline fetcher used by [ApprovalCoordinator] to display a line
 * difference against the current branch file without blocking or failing approval if the
 * upstream lookup is unavailable (`IR-014`).
 */
fun interface BranchFileBaselineReader {
    suspend fun readFile(repo: String, path: String, branch: String): BranchFileBaseline
}

/**
 * Deterministic bounded line-diff generator for operator approval cards.
 *
 * All repository and agent lines MUST pass through [ApprovalChangePreview.sanitizeUntrusted]
 * before being placed on screen (`A-66`..`A-71`).
 */
object LineDiffBuilder {

    data class LineDiffResult(
        val diffBody: String,
        val addedLines: Int,
        val removedLines: Int,
    )

    fun diffLines(path: String, oldContent: String, newContent: String): LineDiffResult {
        val oldLines = splitLines(oldContent)
        val newLines = splitLines(newContent)

        var prefix = 0
        while (prefix < oldLines.size && prefix < newLines.size && oldLines[prefix] == newLines[prefix]) {
            prefix++
        }
        var oldEnd = oldLines.size
        var newEnd = newLines.size
        while (oldEnd > prefix && newEnd > prefix && oldLines[oldEnd - 1] == newLines[newEnd - 1]) {
            oldEnd--
            newEnd--
        }

        val midOld = oldLines.subList(prefix, oldEnd)
        val midNew = newLines.subList(prefix, newEnd)

        val ops = mutableListOf<DiffOp>()
        for (i in 0 until prefix) {
            ops += DiffOp(DiffKind.CONTEXT, oldLines[i])
        }

        if (midOld.size.toLong() * midNew.size.toLong() <= MAX_LCS_CELLS) {
            ops += lcsDiff(midOld, midNew)
        } else {
            midOld.forEach { ops += DiffOp(DiffKind.REMOVE, it) }
            midNew.forEach { ops += DiffOp(DiffKind.ADD, it) }
        }

        for (i in oldEnd until oldLines.size) {
            ops += DiffOp(DiffKind.CONTEXT, oldLines[i])
        }

        val added = ops.count { it.kind == DiffKind.ADD }
        val removed = ops.count { it.kind == DiffKind.REMOVE }

        val rendered = formatUnifiedHunks(path, ops)
        return LineDiffResult(
            diffBody = rendered,
            addedLines = added,
            removedLines = removed,
        )
    }

    fun addedFileDiff(path: String, newContent: String): LineDiffResult {
        val lines = splitLines(newContent)
        val rendered = buildString {
            append("--- /dev/null\n")
            append("+++ b/").append(path)
            lines.forEach { line ->
                append("\n+ ").append(line)
            }
        }
        return LineDiffResult(diffBody = rendered, addedLines = lines.size, removedLines = 0)
    }

    fun deletedFileDiff(path: String, oldContent: String): LineDiffResult {
        val lines = splitLines(oldContent)
        val rendered = buildString {
            append("--- a/").append(path).append('\n')
            append("+++ /dev/null")
            lines.forEach { line ->
                append("\n- ").append(line)
            }
        }
        return LineDiffResult(diffBody = rendered, addedLines = 0, removedLines = lines.size)
    }

    private enum class DiffKind { CONTEXT, ADD, REMOVE }
    private data class DiffOp(val kind: DiffKind, val line: String)

    private fun lcsDiff(a: List<String>, b: List<String>): List<DiffOp> {
        val m = a.size
        val n = b.size
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }
        val out = ArrayList<DiffOp>(m + n)
        var i = 0
        var j = 0
        while (i < m && j < n) {
            when {
                a[i] == b[j] -> {
                    out += DiffOp(DiffKind.CONTEXT, a[i])
                    i++
                    j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    out += DiffOp(DiffKind.REMOVE, a[i])
                    i++
                }
                else -> {
                    out += DiffOp(DiffKind.ADD, b[j])
                    j++
                }
            }
        }
        while (i < m) {
            out += DiffOp(DiffKind.REMOVE, a[i++])
        }
        while (j < n) {
            out += DiffOp(DiffKind.ADD, b[j++])
        }
        return out
    }

    private fun formatUnifiedHunks(path: String, ops: List<DiffOp>): String {
        val header = "--- a/$path\n+++ b/$path"
        if (ops.none { it.kind != DiffKind.CONTEXT }) {
            return "$header\n  (no line differences)"
        }
        val keep = BooleanArray(ops.size)
        for (idx in ops.indices) {
            if (ops[idx].kind != DiffKind.CONTEXT) {
                val start = maxOf(0, idx - CONTEXT_RADIUS)
                val end = minOf(ops.lastIndex, idx + CONTEXT_RADIUS)
                for (k in start..end) keep[k] = true
            }
        }
        return buildString {
            append(header)
            var skipping = false
            for (idx in ops.indices) {
                if (!keep[idx]) {
                    if (!skipping) {
                        append("\n@@ ...")
                        skipping = true
                    }
                    continue
                }
                skipping = false
                val op = ops[idx]
                when (op.kind) {
                    DiffKind.CONTEXT -> append("\n  ").append(op.line)
                    DiffKind.ADD -> append("\n+ ").append(op.line)
                    DiffKind.REMOVE -> append("\n- ").append(op.line)
                }
            }
        }
    }

    private fun splitLines(text: String): List<String> =
        if (text.isEmpty()) emptyList() else text.replace("\r\n", "\n").split('\n')

    private const val MAX_LCS_CELLS: Long = 64_000L
    private const val CONTEXT_RADIUS: Int = 3
}
