package com.inscopexlabs.gitana.gitbridge.core.audit

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation

/**
 * Checks an [AuditEvent] against `audit-event.v1.json` and the metadata-only rule (plan task F2).
 *
 * Standard 1 – Stage 1: [violations] lists every field that breaks the schema's patterns, lengths
 *                       and enumerations.
 * Standard 1 – Stage 2: a stateless object, so the sink, the factory and the tests use the same
 *                       rules.
 * Standard 1 – Stage 3: a value shaped like a credential or a capability, a free-text `decision`
 *                       or `outcome`, and an over-long or multi-line value are all refused, so
 *                       file content, a token or a body cannot be carried in an event (RTB-09,
 *                       RTB-54). A violation names the field only, never the value.
 * Standard 2 – Stage 4: pure stateless functions; thread-safe and allocation-bounded.
 * Standard 2 – Stage 5: pure JVM object requiring no Android or Room setup.
 *
 * The schema is `additionalProperties: false`; [AuditEvent] has no field that could carry
 * content, and this validator closes the string fields that could.
 */
object AuditEventValidator {

    private val REQUEST_ID = Regex("^[A-Za-z0-9._:-]{8,128}$")
    private val REPOSITORY = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,38}/[A-Za-z0-9_.-]{1,100}$")
    private val BRANCH = Regex(
        "^(?!/)(?!.*//)(?!.*\\.\\.)(?!.*@\\{)(?!.*[\\x00-\\x20\\x7f~^:?*\\[\\\\])" +
            "(?!.*(?:^|/)\\.)(?!.*\\.lock(?:/|$))(?!.*[/.]$)(?!@$).+$",
    )
    private val PATH = Regex("^[^\\x00-\\x1f\\x7f]+$")
    private val SHA = Regex("^[0-9a-f]{40}$")

    /** A label such as `denied`, `outcome_unknown` or `2xx`; never free text. */
    private val LABEL = Regex("^[A-Za-z0-9_.:-]{1,64}$")

    /**
     * A value shaped like a GitHub token, a Gitana capability or a bearer credential. A capability
     * is exactly `cap_` and 22 characters (`credential.v1.json`) standing on its own, so a word
     * that merely contains `cap_`, such as `handicap_...`, is not one.
     */
    private val CREDENTIAL_SHAPE = Regex(
        "(gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|" +
            "(?<![A-Za-z0-9])cap_[A-Za-z0-9_-]{22}(?![A-Za-z0-9_-])|" +
            "(?i:bearer)\\s+\\S{10,})",
    )

    private val OPERATIONS: Set<String> = ToolOperation.values().map { it.wireName }.toSet()

    fun looksLikeCredential(value: String): Boolean = CREDENTIAL_SHAPE.containsMatchIn(value)
    fun isValidRequestId(value: String): Boolean = REQUEST_ID.matches(value)
    fun isValidCommitSha(value: String): Boolean = SHA.matches(value)
    fun isValidRepository(value: String): Boolean = REPOSITORY.matches(value)
    fun isValidBranch(value: String): Boolean = value.length <= 255 && BRANCH.matches(value)
    fun isValidPath(value: String): Boolean = value.length <= 4096 && PATH.matches(value)

    /** The names of the fields of [event] that are refused; empty when the event is acceptable. */
    fun violations(event: AuditEvent): List<String> {
        val found = mutableListOf<String>()
        if (event.timestampMillis < 0) found += "timestamp"
        if (!REQUEST_ID.matches(event.requestId)) found += "request_id"
        if (event.principalId.isEmpty() || event.principalId.length > 128) found += "principal_id"
        event.repo?.let { if (!isValidRepository(it)) found += "repo" }
        event.operation?.let { if (it !in OPERATIONS) found += "operation" }
        event.branch?.let { if (!isValidBranch(it)) found += "branch" }
        event.path?.let { if (!isValidPath(it)) found += "path" }
        if (!LABEL.matches(event.decision)) found += "decision"
        if (!LABEL.matches(event.outcome)) found += "outcome"
        event.upstreamStatusCategory?.let { if (!LABEL.matches(it)) found += "upstream_status_category" }
        event.commitSha?.let { if (!SHA.matches(it)) found += "commit_sha" }
        event.pullRequestNumber?.let { if (it < 1) found += "pull_request_number" }

        val texts = mapOf(
            "request_id" to event.requestId,
            "principal_id" to event.principalId,
            "repo" to event.repo,
            "branch" to event.branch,
            "path" to event.path,
            "decision" to event.decision,
            "outcome" to event.outcome,
            "upstream_status_category" to event.upstreamStatusCategory,
        )
        for ((name, text) in texts) {
            if (text != null && looksLikeCredential(text) && name !in found) found += name
        }
        return found
    }
}
