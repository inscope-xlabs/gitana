package com.inscopexlabs.gitana.bbranch.contract

import java.text.Normalizer

/**
 * The canonical handling of the paths of a task.
 *
 * The same policy decides at publish time, at the intake of a delivery and at the check of
 * the changes that an agent pushed (spec v3, section 5.5). A path that cannot be
 * canonicalised is refused, and the refusal never depends on where the check happens.
 *
 * The policy normalises the separator, refuses an absolute path, refuses a parent
 * traversal, refuses a path that is not in the normalised Unicode form, refuses an encoded
 * path, refuses a control character and refuses a drive letter or a stream name.
 *
 * Standard 1, Stage 3: every way a path can be broken is refused with a reason that says
 * what is wrong, and the refusal is the same wherever the check happens.
 */
object PathPolicy {

    /** The longest path that is accepted. */
    const val MAX_PATH_LENGTH: Int = 512

    /**
     * Checks the path.
     *
     * @param path the path to check.
     * @param allowDirectory true when a path may name a directory.
     * @return null when the path is acceptable, otherwise the reason why it is not.
     */
    fun rejectionReason(path: String, allowDirectory: Boolean = false): String? {
        if (path.isBlank()) {
            return "The path is empty."
        }
        if (path.length > MAX_PATH_LENGTH) {
            return "The path is longer than " + MAX_PATH_LENGTH + " characters."
        }
        if (path.any { it.code < 0x20 || it.code == 0x7F }) {
            return "The path contains a control character."
        }
        if (path.contains('%')) {
            return "The path contains an encoded sequence."
        }
        val normalized = canonical(path)
        if (normalized.startsWith("/")) {
            return "The path is absolute."
        }
        if (normalized.contains(":")) {
            return "The path contains a drive letter or a stream name."
        }
        if (Normalizer.normalize(normalized, Normalizer.Form.NFC) != normalized) {
            return "The path is not in the normalised Unicode form."
        }
        val namesDirectory = normalized.endsWith("/")
        val body = if (namesDirectory) normalized.dropLast(1) else normalized
        val segments = body.split("/")
        for (segment in segments) {
            when {
                segment == ".." -> return "The path traverses to a parent directory."
                segment == "." -> return "The path is not canonical."
                segment.isEmpty() -> return "The path is not canonical."
            }
        }
        if (namesDirectory && !allowDirectory) {
            return "The path names a directory and not a file."
        }
        return null
    }

    /**
     * The canonical form of a path: the separator is normalised and nothing else is changed.
     */
    fun canonical(path: String): String = path.replace("\\", "/")

    /**
     * The key that two paths share when they name the same file.
     *
     * The comparison ignores the case, because the repository of the provider may be case
     * insensitive and a difference in the case must not create a second file.
     */
    fun duplicateKey(path: String): String = canonical(path).lowercase()

    /**
     * Reports whether the path is one of the approved paths, or lies inside one of them.
     *
     * An approved path that ends with a separator is a directory, and every file below it
     * is approved. Every other approved path is the one exact file, so that the approved
     * write paths of a task can be exactly the files that the task declares (addendum,
     * stage 2: the approved write paths are derived narrowly from the deliverables).
     */
    fun isWithinApproved(path: String, approvedWritePaths: List<String>): Boolean {
        val candidate = canonical(path)
        return approvedWritePaths.any { root ->
            val normalized = canonical(root)
            if (normalized.endsWith("/")) {
                candidate.startsWith(normalized)
            } else {
                candidate == normalized
            }
        }
    }

    /**
     * Reports whether the path lies inside one of the denied paths.
     *
     * A denied path can name a file or a directory. A denied directory denies everything
     * below it, and it denies it wherever the directory stands in the path: a file under
     * a nested ".git" directory is refused like a file under the ".git" directory of the
     * root. The comparison ignores the case, because the repository of the provider may be
     * case insensitive.
     */
    fun isDenied(path: String, deniedPaths: List<String>): Boolean {
        val candidate = segmentsOf(path)
        return deniedPaths.any { denied ->
            val target = segmentsOf(denied)
            target.isNotEmpty() && containsSegments(candidate, target)
        }
    }

    /** The segments of a path, in lower case, without the empty ones. */
    private fun segmentsOf(path: String): List<String> =
        canonical(path).split("/").filter { it.isNotEmpty() }.map { it.lowercase() }

    /** Reports whether [target] stands in [candidate] as a block of neighbouring segments. */
    private fun containsSegments(candidate: List<String>, target: List<String>): Boolean {
        if (target.size > candidate.size) {
            return false
        }
        for (start in 0..candidate.size - target.size) {
            if (candidate.subList(start, start + target.size) == target) {
                return true
            }
        }
        return false
    }

    /**
     * Reports whether the path names a symlink.
     *
     * The provider reports the mode of a tree entry. A symlink is a mode of 120000.
     */
    fun isSymlink(mode: String): Boolean = mode == "120000"

    /**
     * Reports whether the path names a submodule.
     *
     * The provider reports the mode of a tree entry. A submodule is a mode of 160000.
     */
    fun isSubmodule(mode: String): Boolean = mode == "160000"
}
