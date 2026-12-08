package com.inscopexlabs.gitana.bbranch.v31.response

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.schema.V31Schemas
import com.inscopexlabs.gitana.bbranch.v31.yaml.StrictYaml

/**
 * The exit report of a response.
 *
 * The report is written by the agent and it is an untrusted claim: it says what the
 * agent believes it did. The gate of the response reads it, checks it against the
 * normative schema, and then proves the claims itself. The agent never supplies the
 * digest of its own deliverable; Gitana computes it (section 8 of the Phase 0
 * specification).
 */
class ExitReport(val document: JsonValue.Obj) {

    /** The state that the agent reports. */
    val status: String?
        get() = document.string("status")

    /** The transport that the agent used. */
    val transport: String?
        get() = document.string("transport")

    /** The summary that the agent wrote. */
    val summary: String?
        get() = document.string("summary")

    /** The task that the response belongs to. */
    val taskId: String?
        get() = document.string("task_id")

    /** The response that the report belongs to. */
    val responseId: String?
        get() = document.string("response_id")

    /** The assignment that the response carries out. */
    val assignmentId: String?
        get() = document.string("assignment_id")

    /** The digest of the contract that the agent was given. */
    val contractSha: String?
        get() = document.string("contract_sha")

    /** The revision that the agent was based on. */
    val issueBaseSha: String?
        get() = document.string("issue_base_sha")

    /** The moment that the agent wrote the report. */
    val generatedAt: String?
        get() = document.string("generated_at")

    /** The deliverables that the agent names. */
    val deliverables: List<String>
        get() = document.array("deliverables")?.mapNotNull { entry ->
            (entry as? JsonValue.Obj)?.string("deliverable_path")
        } ?: emptyList()

    companion object {

        /**
         * Reads a report from its authored bytes.
         *
         * @throws IllegalArgumentException when the document breaks the safe profile.
         */
        fun parse(text: String): ExitReport {
            val parsed = StrictYaml.parseStrict(text)
            val document = parsed as? JsonValue.Obj
                ?: throw IllegalArgumentException("An exit report must be a document.")
            return ExitReport(document)
        }

        /**
         * The reasons why a report does not satisfy the normative schema.
         *
         * @param report the report of the agent.
         */
        fun violations(report: ExitReport): List<String> =
            V31Schemas.load(V31Schemas.EXIT_REPORT).validate(report.document).map { violation ->
                violation.path + ": " + violation.message
            }
    }
}
