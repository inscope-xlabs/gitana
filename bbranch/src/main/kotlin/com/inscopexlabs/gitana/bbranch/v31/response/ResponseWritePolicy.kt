package com.inscopexlabs.gitana.bbranch.v31.response

import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierIdentity
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord

/**
 * The paths that an agent may write in a response branch.
 *
 * The agent may write the deliverables and the reports of its response, and nothing else
 * (section 4.1 of the addendum). The rule is a closed list of roots, and every path is
 * compared by segments, so that a path cannot leave a root by naming it in another shape.
 */
object ResponseWritePolicy {

    /** The roots that an agent may write in. */
    val WRITABLE_ROOTS: List<String> = listOf(V31.DELIVERABLES_ROOT, V31.REPORTS_ROOT)

    /**
     * Reports whether a path lies inside one of the roots.
     *
     * @param path the path of the change.
     */
    fun isWritable(path: String): Boolean {
        if (path.startsWith("/")) {
            return false
        }
        val segments = path.split("/").filter { segment -> segment.isNotEmpty() }
        if (segments.isEmpty()) {
            return false
        }
        // A path that names a parent or a current directory cannot be checked by segments
        // alone, so it is refused before the comparison.
        if (segments.any { segment -> segment == "." || segment == ".." }) {
            return false
        }
        return WRITABLE_ROOTS.any { root ->
            val target = root.split("/").filter { segment -> segment.isNotEmpty() }
            segments.size > target.size && segments.subList(0, target.size) == target
        }
    }

    /**
     * The reasons why a set of paths may not be written.
     *
     * @param paths the paths of the change.
     * @return the reasons; an empty list means that the paths may be written.
     */
    fun refusals(paths: List<String>): List<String> = paths.filterNot { path -> isWritable(path) }
        .map { path -> "The path " + path + " lies outside the roots that the response may write in." }

    /**
     * The reasons why the inherited dossier of a response is not the dossier that was frozen.
     *
     * The inherited dossier is compared with the identity of the frozen dossier, so that a
     * change of the dossier in a response branch is detected at the moment of the write and
     * refused at the submission.
     *
     * @param dossier the dossier that the response branch carries.
     * @param baseline the baseline record of the task.
     */
    fun dossierRefusals(dossier: DossierTree, baseline: TaskBaselineRecord): List<String> =
        DossierIdentity.verify(baseline, dossier)
}
