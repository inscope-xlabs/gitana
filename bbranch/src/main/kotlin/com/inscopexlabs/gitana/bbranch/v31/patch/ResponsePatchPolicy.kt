package com.inscopexlabs.gitana.bbranch.v31.patch

import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch
import com.inscopexlabs.gitana.bbranch.v31.freeze.SecretPreflight

/**
 * The policy of the changes that a response may carry.
 *
 * The policy is applied to the result of the patch, not to the text of the patch: a
 * patch that names a forbidden path is refused after it has been applied, so that the
 * decision is made on the tree that the response really produces (section 5.4 of the
 * addendum).
 */
object ResponsePatchPolicy {

    /** The largest patch that one response may carry, in bytes. */
    const val MAX_PATCH_BYTES: Int = 2097152

    /** The largest number of distinct paths that one response may change. */
    const val MAX_DISTINCT_PATHS: Int = 40

    /**
     * The reasons why the paths of a response are not authorised.
     *
     * @param paths the paths that the response changes.
     * @param approvedWritePaths the roots that the task may write in.
     * @param deniedPaths the paths that nobody may write to.
     */
    fun pathRefusals(paths: List<String>, approvedWritePaths: List<String>, deniedPaths: List<String>): List<String> {
        val refusals = mutableListOf<String>()
        for (path in paths) {
            val rejection = PathPolicy.rejectionReason(path)
            if (rejection != null) {
                refusals += "The path " + path + " is unsafe: " + rejection
                continue
            }
            if (PathPolicy.isDenied(path, deniedPaths)) {
                refusals += "The path " + path + " lies inside a denied path."
                continue
            }
            if (!PathPolicy.isWithinApproved(path, approvedWritePaths)) {
                refusals += "The path " + path + " lies outside the approved write paths."
            }
        }
        return refusals
    }

    /**
     * The reasons why a patch is refused by its size or by the number of its paths.
     *
     * @param bytes the size of the patch.
     * @param patch the parsed patch.
     */
    fun limitRefusals(bytes: Int, patch: ParsedPatch): List<String> {
        val refusals = mutableListOf<String>()
        if (bytes > MAX_PATCH_BYTES) {
            refusals += "The patch holds " + bytes + " bytes but the limit is " + MAX_PATCH_BYTES + "."
        }
        val paths = patch.files.map { section -> section.effectivePath }.distinct()
        if (paths.size > MAX_DISTINCT_PATHS) {
            refusals += "The patch changes " + paths.size + " paths but the limit is " + MAX_DISTINCT_PATHS + "."
        }
        return refusals
    }

    /**
     * The reasons why a patch carries a credential.
     *
     * @param bytes the content of the patch.
     */
    fun secretRefusals(bytes: ByteArray): List<String> =
        SecretPreflight.scan(bytes).map { finding -> "The patch carries " + finding + "." }

    /**
     * The paths that the patch changes, both the old and the new ones.
     *
     * A rename that moves a file into a forbidden path is caught here, because the old
     * path and the new path are both inspected.
     *
     * @param patch the parsed patch.
     */
    fun touchedPaths(patch: ParsedPatch): List<String> {
        val paths = mutableListOf<String>()
        for (section in patch.files) {
            section.oldPath?.let { path -> paths += path }
            section.newPath?.let { path -> paths += path }
            paths += section.effectivePath
        }
        return paths.distinct()
    }
}
