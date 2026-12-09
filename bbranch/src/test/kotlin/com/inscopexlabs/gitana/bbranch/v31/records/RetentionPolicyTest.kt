package com.inscopexlabs.gitana.bbranch.v31.records

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the `V31-OI-13` finite retention schedule.
 */
class RetentionPolicyTest {

    @Test
    fun `default retention schedule covers every category with finite windows`() {
        val policy = RetentionPolicy.DEFAULT
        assertEquals(emptyList<String>(), policy.violations())
        assertEquals(30, policy.ruleFor(RetentionCategory.TASK_BRANCH)!!.durationDays)
        assertEquals(7, policy.ruleFor(RetentionCategory.RESPONSE_BRANCH)!!.durationDays)
        assertEquals(90, policy.ruleFor(RetentionCategory.DOSSIER_CONTENT)!!.durationDays)
        assertEquals(90, policy.ruleFor(RetentionCategory.AGENT_REPORTS)!!.durationDays)
        assertEquals(365, policy.ruleFor(RetentionCategory.PROVENANCE_RECORDS)!!.durationDays)
        assertEquals(90, policy.ruleFor(RetentionCategory.VALIDATION_ARTIFACTS)!!.durationDays)
        assertEquals(30, policy.ruleFor(RetentionCategory.RAW_RUNNER_LOGS)!!.durationDays)
        assertEquals(24, policy.ruleFor(RetentionCategory.ACTIVE_CREDENTIAL_SECRET)!!.maxTtlHours)
        assertEquals(365, policy.ruleFor(RetentionCategory.CREDENTIAL_AUDIT_RECORDS)!!.durationDays)
        assertFalse(policy.ruleFor(RetentionCategory.PROVENANCE_RECORDS)!!.cascadeDeleteFromBranch)
    }

    @Test
    fun `indefinite or missing retention periods are rejected`() {
        val broken = RetentionPolicy(
            RetentionPolicy.DEFAULT.rules.toMutableMap().apply {
                put(
                    RetentionCategory.PROVENANCE_RECORDS,
                    RetentionRule(RetentionCategory.PROVENANCE_RECORDS, durationDays = 0, cascadeDeleteFromBranch = true),
                )
            },
        )
        val violations = broken.violations()
        assertTrue(violations.any { it.contains("PROVENANCE_RECORDS") })
    }

    @Test
    fun `expiry timestamp advances by exact days or secret TTL hours`() {
        val branchExpiry = RetentionPolicy.DEFAULT
            .ruleFor(RetentionCategory.TASK_BRANCH)!!
            .expiresAt("2026-12-08T00:00:00Z")
        assertEquals("2027-01-07T00:00:00Z", branchExpiry)

        val secretExpiry = RetentionPolicy.DEFAULT
            .ruleFor(RetentionCategory.ACTIVE_CREDENTIAL_SECRET)!!
            .expiresAt("2026-12-08T12:00:00Z")
        assertEquals("2026-12-09T12:00:00Z", secretExpiry)
    }
}
