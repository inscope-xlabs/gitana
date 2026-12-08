package com.inscopexlabs.gitana.bbranch.v31

/**
 * The constants of the POC v3.1 branch model.
 *
 * The addendum (docs/build-branch/poc-v3.1-remediation-addendum.md, section 3.1) separates
 * the frozen dossier from the accepted work and from the append oriented records. Every
 * path and every branch name of the model is fixed here so that no two parts of the code
 * can disagree about where a file belongs.
 */
object V31 {

    /** The namespace that the v3.1 model owns. */
    const val NAMESPACE: String = ".build-branch/"

    /** The namespace of the frozen dossier. */
    const val DOSSIER_NAMESPACE: String = ".build-branch/dossier/"

    /** The namespace of a response. */
    const val RESPONSE_NAMESPACE: String = ".build-branch/response/"

    /** The only directory an agent may write deliverables into. */
    const val DELIVERABLES_ROOT: String = ".build-branch/response/deliverables/"

    /** The only directory an agent may write reports into. */
    const val REPORTS_ROOT: String = ".build-branch/response/reports/"

    /** The file that holds the contract of the task. */
    const val CONTRACT_PATH: String = ".build-branch/dossier/contract.yaml"

    /** The file that holds the context manifest of the dossier. */
    const val MANIFEST_PATH: String = ".build-branch/dossier/context/MANIFEST.yaml"

    /** The name of the one contract model. BTC 1.2 is an additive minor version of BTC 1.1. */
    const val CONTRACT_NAME: String = "build-task"

    /** The version of the contract that the v3.1 dossier flow writes. */
    const val CONTRACT_VERSION: String = "1.2"

    /**
     * The paths that nobody may write to in a v3.1 task.
     *
     * The fourth entry is the addition that V31-OI-05 asks for: the v3.1 namespace itself is
     * denied, so that no agent, delivery or merge can introduce a dossier path into the
     * repository tree. The first three entries are the paths that BTC 1.1 already denied.
     */
    val DENIED_PATHS: List<String> = listOf(
        ".git/",
        ".github/workflows/",
        ".bbranch/",
        ".build-branch/",
    )

    /** The branch that holds the task and its accepted work. */
    fun taskBranch(taskId: String): String = "task/$taskId"

    /** The branch that holds one response of one task. */
    fun responseBranch(taskId: String, responseId: String): String = "response/$taskId/$responseId"

    /** The branch that holds the delivery of one task. */
    fun deliveryBranch(taskId: String): String = "delivery/$taskId"
}
