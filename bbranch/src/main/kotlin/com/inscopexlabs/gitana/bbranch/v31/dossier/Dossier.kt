package com.inscopexlabs.gitana.bbranch.v31.dossier

import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.v31.contract.DossierFileRef

/**
 * One file of a dossier.
 *
 * The file is not a data class because it holds bytes: two files with the same content are
 * not the same file, and the identity of a dossier file is its path.
 */
class DossierFile(val path: String, val bytes: ByteArray) {

    /** The digest of the content of the file. */
    val sha256: String by lazy { sha256Hex(bytes) }

    /** The size of the file in octets. */
    val sizeBytes: Int get() = bytes.size

    /** The reference that the contract and the baseline record declare. */
    fun reference(): DossierFileRef = DossierFileRef(path, sha256, sizeBytes)
}

/**
 * The tree of a dossier.
 *
 * The tree is the logical view of the dossier that the freeze gate reads: the files that
 * the task branch holds under the dossier namespace. Git does not track empty directories,
 * so a category is declared by the contract and never by the presence of a directory.
 */
class DossierTree(files: List<DossierFile>) {

    /** The files of the tree, ordered by path. */
    val files: List<DossierFile> = files.sortedBy { file -> file.path }

    private val byPath: Map<String, DossierFile> = files.associateBy { file -> file.path }

    /** The file at the given path, or null when the tree holds no such file. */
    fun file(path: String): DossierFile? = byPath[path]

    /** The files that lie under the given prefix. */
    fun filesUnder(prefix: String): List<DossierFile> =
        files.filter { file -> file.path.startsWith(prefix) }

    /** The total size of the files that lie under the given prefix. */
    fun totalBytes(prefix: String): Int =
        filesUnder(prefix).sumOf { file -> file.sizeBytes }

    /** The inventory of the tree: every file with its digest and its size. */
    fun inventory(): List<DossierFileRef> = files.map { file -> file.reference() }

    companion object {

        /**
         * Builds a tree from a map of paths and content.
         *
         * @throws IllegalArgumentException when two paths are the same.
         */
        fun of(content: Map<String, ByteArray>): DossierTree {
            val files = content.map { (path, bytes) -> DossierFile(path, bytes) }
            val duplicates = files.groupBy { file -> file.path }.filter { it.value.size > 1 }.keys
            if (duplicates.isNotEmpty()) {
                throw IllegalArgumentException("The tree holds the path " + duplicates.first() + " twice.")
            }
            return DossierTree(files)
        }
    }
}

/**
 * The categories of a dossier and the paths that they own.
 */
object DossierCategories {

    /** The prefix of the specification. */
    const val SPEC: String = ".build-branch/dossier/spec/"

    /** The prefix of the checkable invariants. */
    const val INVARIANTS_CHECKABLE: String = ".build-branch/dossier/invariants/checkable/"

    /** The prefix of the prose invariants. */
    const val INVARIANTS_PROSE: String = ".build-branch/dossier/invariants/prose/"

    /** The prefix of the invariants as a whole. */
    const val INVARIANTS: String = ".build-branch/dossier/invariants/"

    /** The prefix of the instructions. */
    const val INSTRUCTIONS: String = ".build-branch/dossier/instructions/"

    /** The prefix of the policy. */
    const val POLICY: String = ".build-branch/dossier/policy/"

    /** The prefix of the context files. */
    const val CONTEXT_FILES: String = ".build-branch/dossier/context/files/"

    /** The prefix of the whole context category. */
    const val CONTEXT: String = ".build-branch/dossier/context/"

    /** The prefix of the handoff. */
    const val HANDOFF: String = ".build-branch/dossier/handoff/"

    /**
     * The prefix that the files of a category live under.
     *
     * @param name the name of the category as the contract declares it.
     */
    fun prefixOf(name: String): String = when (name) {
        "spec" -> SPEC
        "invariants_checkable" -> INVARIANTS_CHECKABLE
        "invariants_prose" -> INVARIANTS_PROSE
        "instructions" -> INSTRUCTIONS
        "policy" -> POLICY
        "context" -> CONTEXT
        else -> ""
    }

    /** The names of the categories that the contract declares. */
    val NAMES: List<String> = listOf(
        "spec",
        "invariants_checkable",
        "invariants_prose",
        "instructions",
        "policy",
        "context",
    )
}
