package com.inscopexlabs.gitana.bbranch.v31.records

import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * The artifact and record categories covered by section 10.4 of the addendum (`V31-OI-13`).
 */
enum class RetentionCategory {
    TASK_BRANCH,
    RESPONSE_BRANCH,
    DOSSIER_CONTENT,
    AGENT_REPORTS,
    PROVENANCE_RECORDS,
    VALIDATION_ARTIFACTS,
    RAW_RUNNER_LOGS,
    ACTIVE_CREDENTIAL_SECRET,
    CREDENTIAL_AUDIT_RECORDS,
}

/**
 * A finite retention rule for one category.
 *
 * Per section 10.4 of the addendum, "retain indefinitely" is prohibited as a default; every
 * category carries a bounded lifetime measured from its trigger event (task or response
 * terminal state, revocation, or issuance).
 *
 * @property category the category governed by this rule.
 * @property durationDays the finite retention window in days (`0` for immediate purge on trigger).
 * @property maxTtlHours optional upper TTL in hours for active secrets.
 * @property cascadeDeleteFromBranch whether deleting a Git branch may delete these records early.
 * @property governanceHoldReason optional explicit, scoped hold suspending expiry deletion.
 */
data class RetentionRule(
    val category: RetentionCategory,
    val durationDays: Int,
    val maxTtlHours: Int? = null,
    val cascadeDeleteFromBranch: Boolean = false,
    val governanceHoldReason: String? = null,
) {

    /** Computes the UTC RFC 3339 expiry timestamp from [triggerAt]. */
    fun expiresAt(triggerAt: String): String {
        val instant = Instant.parse(triggerAt)
        val shifted = if (maxTtlHours != null && durationDays == 0) {
            instant.plus(maxTtlHours.toLong(), ChronoUnit.HOURS)
        } else {
            instant.plus(durationDays.toLong(), ChronoUnit.DAYS)
        }
        return shifted.toString()
    }
}

/**
 * The approved finite retention schedule (`V31-OI-13`, 2026-12-08).
 *
 * Branch deletion never cascades to remove independently retained audit records before their
 * category TTL expires.
 */
data class RetentionPolicy(val rules: Map<RetentionCategory, RetentionRule>) {

    /** Returns validation failures if any rule is missing, non-finite, or allows cascade audit loss. */
    fun violations(): List<String> {
        val problems = mutableListOf<String>()
        for (category in RetentionCategory.entries) {
            val rule = rules[category]
            if (rule == null) {
                problems += "Missing finite retention rule for category " + category.name + "."
                continue
            }
            if (category == RetentionCategory.ACTIVE_CREDENTIAL_SECRET) {
                if (rule.durationDays != 0 || rule.maxTtlHours == null || rule.maxTtlHours <= 0 ||
                    rule.maxTtlHours > CREDENTIAL_MAX_TTL_HOURS
                ) {
                    problems += "Active credentials must expire within $CREDENTIAL_MAX_TTL_HOURS hours and purge immediately on revocation."
                }
            } else if (rule.durationDays <= 0 || rule.durationDays > MAX_FINITE_RETENTION_DAYS) {
                problems += "Category " + category.name + " must define a finite retention period in 1..$MAX_FINITE_RETENTION_DAYS days."
            }
            if (rule.cascadeDeleteFromBranch &&
                category != RetentionCategory.TASK_BRANCH &&
                category != RetentionCategory.RESPONSE_BRANCH
            ) {
                problems += "Deleting a branch must not cascade-delete " + category.name + "."
            }
        }
        return problems
    }

    /** Returns the rule for [category]. */
    fun ruleFor(category: RetentionCategory): RetentionRule? = rules[category]

    companion object {

        /** Task branch retention after task terminal state (`complete` or `aborted`). */
        const val TASK_BRANCH_DAYS: Int = 30

        /** Response branch retention after response terminal state (capped at task cap). */
        const val RESPONSE_BRANCH_DAYS: Int = 7

        /** Hard cap for response branch retention post-task terminal state. */
        const val RESPONSE_BRANCH_MAX_DAYS: Int = 30

        /** Frozen dossier content retention after task terminal state. */
        const val DOSSIER_DAYS: Int = 90

        /** Agent report retention after task terminal state. */
        const val REPORTS_DAYS: Int = 90

        /** Hash-chained provenance, sign-off, transfer, and delivery record retention. */
        const val PROVENANCE_RECORDS_DAYS: Int = 365

        /** Gate summary and validation artifact retention after task terminal state. */
        const val VALIDATION_ARTIFACTS_DAYS: Int = 90

        /** Verbose raw runner log retention when signed digest summaries are preserved. */
        const val RAW_LOGS_DAYS: Int = 30

        /** Maximum lifetime in hours for an active response credential. */
        const val CREDENTIAL_MAX_TTL_HOURS: Int = 24

        /** Non-secret grant and revocation audit record retention after expiry/revocation. */
        const val CREDENTIAL_AUDIT_DAYS: Int = 365

        /** Upper bound preventing implicit "retain indefinitely" settings in the POC. */
        const val MAX_FINITE_RETENTION_DAYS: Int = 3650

        /** The operator-approved default retention policy for POC v3.1 (`V31-OI-13`). */
        val DEFAULT: RetentionPolicy = RetentionPolicy(
            rules = mapOf(
                RetentionCategory.TASK_BRANCH to RetentionRule(
                    category = RetentionCategory.TASK_BRANCH,
                    durationDays = TASK_BRANCH_DAYS,
                ),
                RetentionCategory.RESPONSE_BRANCH to RetentionRule(
                    category = RetentionCategory.RESPONSE_BRANCH,
                    durationDays = RESPONSE_BRANCH_DAYS,
                ),
                RetentionCategory.DOSSIER_CONTENT to RetentionRule(
                    category = RetentionCategory.DOSSIER_CONTENT,
                    durationDays = DOSSIER_DAYS,
                ),
                RetentionCategory.AGENT_REPORTS to RetentionRule(
                    category = RetentionCategory.AGENT_REPORTS,
                    durationDays = REPORTS_DAYS,
                ),
                RetentionCategory.PROVENANCE_RECORDS to RetentionRule(
                    category = RetentionCategory.PROVENANCE_RECORDS,
                    durationDays = PROVENANCE_RECORDS_DAYS,
                ),
                RetentionCategory.VALIDATION_ARTIFACTS to RetentionRule(
                    category = RetentionCategory.VALIDATION_ARTIFACTS,
                    durationDays = VALIDATION_ARTIFACTS_DAYS,
                ),
                RetentionCategory.RAW_RUNNER_LOGS to RetentionRule(
                    category = RetentionCategory.RAW_RUNNER_LOGS,
                    durationDays = RAW_LOGS_DAYS,
                ),
                RetentionCategory.ACTIVE_CREDENTIAL_SECRET to RetentionRule(
                    category = RetentionCategory.ACTIVE_CREDENTIAL_SECRET,
                    durationDays = 0,
                    maxTtlHours = CREDENTIAL_MAX_TTL_HOURS,
                ),
                RetentionCategory.CREDENTIAL_AUDIT_RECORDS to RetentionRule(
                    category = RetentionCategory.CREDENTIAL_AUDIT_RECORDS,
                    durationDays = CREDENTIAL_AUDIT_DAYS,
                ),
            ),
        )
    }
}
