package com.inscopexlabs.gitana.bbranch.v31.patch

import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchFileSection
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchHunk
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchLineKind
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchChangeKind
import com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch

/**
 * The result of the application of a patch.
 *
 * @property tree the tree that the patch produced.
 * @property changedPaths the paths that the patch changed.
 */
data class AppliedPatch(val tree: Map<String, ByteArray>, val changedPaths: List<String>)

/**
 * The application of a patch in memory.
 *
 * The response gate applies the patch of a response to the tree of the revision that the
 * response is based on, in memory and in a disposable place, so that the result can be
 * inspected before anything is transferred (section 5.5 of the addendum). Nothing is
 * written to the repository, and the tree that the patch produces never leaves this
 * function.
 *
 * A patch that does not apply cleanly, or that applies to a file that is not there, or
 * that expects a context that is not there, is refused. A patch that applies cleanly is
 * not yet evidence that it is authorised: the policy checks the result afterwards.
 */
object InMemoryPatchApplier {

    /**
     * Applies a patch to a tree.
     *
     * @param base the tree of the revision that the patch is based on.
     * @param patch the parsed patch.
     * @return the tree that the patch produced, or the reason why it does not apply.
     */
    fun apply(base: Map<String, ByteArray>, patch: ParsedPatch): Result<AppliedPatch> {
        val tree = base.toMutableMap()
        val changed = mutableListOf<String>()
        for (section in patch.files) {
            when (section.kind) {
                PatchChangeKind.ADD -> {
                    if (tree.containsKey(section.effectivePath)) {
                        return Result.failure(
                            IllegalArgumentException(
                                "The patch adds " + section.effectivePath + ", which the base already holds.",
                            ),
                        )
                    }
                    val content = applyHunks(emptyList(), section)
                        .getOrElse { return Result.failure(it) }
                    tree[section.effectivePath] = content.toByteArray(Charsets.UTF_8)
                    changed += section.effectivePath
                }

                PatchChangeKind.MODIFY -> {
                    val original = tree[section.effectivePath]
                        ?: return Result.failure(
                            IllegalArgumentException(
                                "The patch changes " + section.effectivePath + ", which the base does not hold.",
                            ),
                        )
                    val lines = original.toString(Charsets.UTF_8).split("\n").toMutableList()
                    if (lines.isNotEmpty() && lines.last().isEmpty()) {
                        lines.removeAt(lines.size - 1)
                    }
                    val content = applyHunks(lines, section)
                        .getOrElse { return Result.failure(it) }
                    tree[section.effectivePath] = content.toByteArray(Charsets.UTF_8)
                    changed += section.effectivePath
                }

                PatchChangeKind.DELETE -> {
                    if (!tree.containsKey(section.effectivePath)) {
                        return Result.failure(
                            IllegalArgumentException(
                                "The patch removes " + section.effectivePath + ", which the base does not hold.",
                            ),
                        )
                    }
                    tree.remove(section.effectivePath)
                    changed += section.effectivePath
                }
            }
        }
        return Result.success(AppliedPatch(tree, changed.distinct()))
    }

    /** Applies the hunks of a file section to the lines of the file. */
    private fun applyHunks(original: List<String>, section: PatchFileSection): Result<String> {
        val result = mutableListOf<String>()
        var index = 0
        for (hunk in section.hunks) {
            val applied = applyHunk(original, result, index, hunk)
                .getOrElse { return Result.failure(it) }
            index = applied
        }
        while (index < original.size) {
            result += original[index]
            index++
        }
        val text = result.joinToString("\n")
        val endsWithNewline = section.hunks.lastOrNull()?.noNewlineAtNewEnd != true
        return Result.success(if (endsWithNewline && text.isNotEmpty()) text + "\n" else text)
    }

    /** Applies one hunk and returns the position in the original content. */
    private fun applyHunk(
        original: List<String>,
        result: MutableList<String>,
        start: Int,
        hunk: PatchHunk,
    ): Result<Int> {
        var index = start
        val cursor = if (hunk.oldStart <= 0) index else hunk.oldStart - 1
        if (cursor < index) {
            return Result.failure(IllegalArgumentException("The hunks of the patch are out of order."))
        }
        while (index < cursor && index < original.size) {
            result += original[index]
            index++
        }
        var oldLines = 0
        var newLines = 0
        for (line in hunk.lines) {
            when (line.kind) {
                PatchLineKind.CONTEXT -> {
                    if (index >= original.size || original[index] != line.text) {
                        return Result.failure(
                            IllegalArgumentException("The context of the patch does not match the base."),
                        )
                    }
                    result += line.text
                    index++
                    oldLines++
                    newLines++
                }

                PatchLineKind.REMOVE -> {
                    if (index >= original.size || original[index] != line.text) {
                        return Result.failure(
                            IllegalArgumentException("The context of the patch does not match the base."),
                        )
                    }
                    index++
                    oldLines++
                }

                PatchLineKind.ADD -> {
                    result += line.text
                    newLines++
                }
            }
        }
        if (oldLines != hunk.oldCount || newLines != hunk.newCount) {
            return Result.failure(IllegalArgumentException("The hunk does not have the expected shape."))
        }
        return Result.success(index)
    }
}
