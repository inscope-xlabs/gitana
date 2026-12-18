package com.inscopexlabs.gitana.bbranch.ledger

/**
 * What kind of fact an [AuditEntry] records.
 *
 * The categories follow the scope of the Build Branch audit ledger: every stage, step,
 * process, major event, state change, user action and notification of a task.
 */
enum class LedgerCategory(val wireName: String) {
    /** The task itself: created, opened, edited, copied, closed, deleted. */
    LIFECYCLE("lifecycle"),

    /** A stage of the workflow was entered or left. */
    STAGE("stage"),

    /** One step inside a stage. */
    STEP("step"),

    /** An external or long-running process: a GitHub operation, a patch application, a delivery. */
    PROCESS("process"),

    /** A recorded change of state, with the old and the new value in the detail. */
    STATE_CHANGE("state_change"),

    /** Something the operator did: a button, a paste, a confirmation. */
    USER_ACTION("user_action"),

    /** A notice, warning or failure that was shown to the operator. */
    NOTIFICATION("notification"),

    /** An entry that no other category fits, including entries imported from earlier records. */
    SYSTEM("system"),
    ;

    companion object {
        /** The category with the wire name, or [SYSTEM] when it is unknown. */
        fun fromWire(value: String?): LedgerCategory =
            entries.firstOrNull { it.wireName == value } ?: SYSTEM
    }
}

/**
 * One row of the audit ledger of a task.
 *
 * @property sequence the order of the entry inside the task; later entries have a larger value.
 * @property taskId the task that the entry belongs to.
 * @property recordedAtMillis when the entry was recorded, in epoch milliseconds.
 * @property category the kind of fact.
 * @property event a short machine name of the fact, such as `primary_action`.
 * @property actor who or what caused the fact: [ACTOR_USER], [ACTOR_SYSTEM] or a service name.
 * @property summary one line that the operator reads.
 * @property detail more text, or null.
 * @property prevHash the hash of the previous chained entry of the task, or null for the first one.
 * @property hash the hash of this entry, or null when the entry predates the ledger (see [chained]).
 */
data class AuditEntry(
    val sequence: Long,
    val taskId: String,
    val recordedAtMillis: Long,
    val category: LedgerCategory,
    val event: String,
    val actor: String,
    val summary: String,
    val detail: String? = null,
    val prevHash: String? = null,
    val hash: String? = null,
) {

    /** True when the entry carries a hash and so takes part in the chain. */
    val chained: Boolean get() = hash != null

    companion object {
        /** The operator caused the fact. */
        const val ACTOR_USER: String = "user"

        /** The application caused the fact. */
        const val ACTOR_SYSTEM: String = "system"
    }
}

/**
 * The outcome of checking the hash chain of one task.
 *
 * @property checked how many chained entries were checked.
 * @property unchained how many entries predate the ledger and so cannot be checked.
 * @property brokenAtSequence the sequence of the first entry whose hash or link does not hold, or null.
 */
data class LedgerVerification(
    val checked: Int,
    val unchained: Int,
    val brokenAtSequence: Long? = null,
) {

    /** True when every chained entry holds. */
    val intact: Boolean get() = brokenAtSequence == null
}
