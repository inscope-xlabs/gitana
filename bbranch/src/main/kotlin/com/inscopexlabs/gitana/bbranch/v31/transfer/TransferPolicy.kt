package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.v31.V31

/**
 * The policy of the paths that the trusted transfer writes.
 *
 * The transfer writes two kinds of path: the accepted content of the response, and the
 * small trusted ledger that makes the transfer traceable. It writes nothing else. The
 * frozen dossier and the reports of the response are excluded by name, because a report
 * is an untrusted record of the agent and the dossier is immutable after the freeze
 * (section 6.2 of the addendum).
 */
object TransferPolicy {

    /** The namespace of the accepted work of a task. */
    const val ACCEPTED_WORK_ROOT: String = ".build-branch/accepted-work/"

    /** The namespace of the accepted work of one response. */
    const val RESPONSES_ROOT: String = ".build-branch/accepted-work/responses/"

    /** The namespace of the ledger of a task. */
    const val LEDGER_ROOT: String = ".build-branch/accepted-work/ledger/"

    /** Whether the path belongs to the accepted work of a task. */
    fun isAcceptedWorkPath(path: String): Boolean = path.startsWith(ACCEPTED_WORK_ROOT)

    /**
     * The reasons why the path is not transferred.
     *
     * @param path the path of the change.
     * @return the reasons; an empty list means that the path may be transferred.
     */
    fun exclusionReasons(path: String): List<String> {
        val reasons = mutableListOf<String>()
        if (path.startsWith(V31.DOSSIER_NAMESPACE)) {
            reasons += "The path " + path + " lies in the frozen dossier."
        }
        if (path.startsWith(V31.REPORTS_ROOT)) {
            reasons += "The path " + path + " is a report of the response."
        }
        return reasons
    }

    /** The path of the accepted work record of a response. */
    fun responseRecordPath(responseId: String): String = RESPONSES_ROOT + responseId + ".json"

    /** The path of the ledger of a task. */
    fun ledgerPath(taskId: String): String = LEDGER_ROOT + taskId + ".json"
}
