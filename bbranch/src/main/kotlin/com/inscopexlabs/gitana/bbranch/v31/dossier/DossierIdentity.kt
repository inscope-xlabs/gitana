package com.inscopexlabs.gitana.bbranch.v31.dossier

import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord

/**
 * The check of the identity of a frozen dossier.
 *
 * The dossier of a task is immutable after the freeze (section 3.2 of the addendum). The
 * check compares the dossier that is there now with the inventory that the baseline record
 * holds, so that a file that was added, removed or changed after the freeze is detected
 * rather than carried on.
 */
object DossierIdentity {

    /**
     * Checks that a dossier is still the dossier that was frozen.
     *
     * @return the problems of the dossier; an empty list means that the dossier is intact.
     */
    fun verify(baseline: TaskBaselineRecord, dossier: DossierTree): List<String> {
        val problems = mutableListOf<String>()
        val frozen = baseline.dossierFiles.associateBy { file -> file.path }
        val current = dossier.inventory().associateBy { file -> file.path }

        for (file in baseline.dossierFiles) {
            val held = current[file.path]
            if (held == null) {
                problems += "The file " + file.path + " was removed after the freeze."
                continue
            }
            if (held.sha256 != file.sha256) {
                problems += "The file " + file.path + " was changed after the freeze."
            }
        }
        for (file in current.values) {
            if (!frozen.containsKey(file.path)) {
                problems += "The file " + file.path + " was added after the freeze."
            }
        }
        if (TaskBaselineRecord.dossierDigest(dossier.inventory()) != baseline.dossierDigestSha) {
            problems += "The digest of the dossier differs from the digest of the frozen dossier."
        }
        return problems
    }
}
