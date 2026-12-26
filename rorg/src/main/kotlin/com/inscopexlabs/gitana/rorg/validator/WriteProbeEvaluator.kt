package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import org.json.JSONException
import org.json.JSONObject

/**
 * Specification and fail-closed evaluator for the candidate non-mutating write
 * probes defined in `rorg-credential-and-authorization-model-v1.md` §4.2
 * (`RIR-006`, `ADD-RORG-001` §4).
 *
 * IMPORTANT: These probes are **NOT** executed automatically during normal
 * credential entry. Per P1.3 §4.2, they must first be verified against real
 * read-only and write-capable tokens on a disposable repository, alongside the
 * repository-scope tests in P1.3 §4.3.
 */
object WriteProbeEvaluator {

    const val EXPLICIT_PAT_REFUSAL_MESSAGE =
        "Resource not accessible by personal access token"

    /** A single candidate non-mutating write probe specification. */
    data class ProbeSpec(
        val capability: String,
        val method: String,
        val relativePath: String,
        val jsonBody: String,
    )

    /** Raw HTTP observation from executing a single [ProbeSpec]. */
    data class ProbeObservation(
        val capability: String,
        val httpCode: Int?,
        val responseBody: String = "",
        val rateLimitRemaining: String? = null,
        val retryAfter: String? = null,
        val networkError: Boolean = false,
    )

    /** Outcome for a single probe evaluation. */
    data class SingleProbeOutcome(
        val capability: String,
        val status: ProbeStatus,
        val detail: String,
    )

    /** Aggregate fail-closed decision across all candidate probes. */
    data class SuiteOutcome(
        val overallStatus: ProbeStatus,
        val outcomes: List<SingleProbeOutcome>,
    ) {
        /** True only when every single required probe returned an explicit PAT refusal. */
        val allPassed: Boolean
            get() = overallStatus == ProbeStatus.PASSED &&
                outcomes.isNotEmpty() &&
                outcomes.all { it.status == ProbeStatus.PASSED }
    }

    /** Candidate probes from P1.3 §4.2 (for disposable-repo validation). */
    val CANDIDATE_PROBES: List<ProbeSpec> = listOf(
        ProbeSpec(
            capability = "contents:write",
            method = "POST",
            relativePath = "/git/refs",
            jsonBody = """{"ref":"refs/heads/rorg-probe","sha":"0000000000000000000000000000000000000000"}""",
        ),
        ProbeSpec(
            capability = "pull_requests:write",
            method = "POST",
            relativePath = "/pulls",
            jsonBody = "{}",
        ),
        ProbeSpec(
            capability = "issues:write",
            method = "POST",
            relativePath = "/issues",
            jsonBody = "{}",
        ),
        ProbeSpec(
            capability = "administration:write",
            method = "POST",
            relativePath = "/keys",
            jsonBody = "{}",
        ),
        ProbeSpec(
            capability = "webhooks:write",
            method = "POST",
            relativePath = "/hooks",
            jsonBody = """{"name":"rorg-invalid"}""",
        ),
        ProbeSpec(
            capability = "actions_variables:write",
            method = "POST",
            relativePath = "/actions/variables",
            jsonBody = "{}",
        ),
    )

    /**
     * Evaluate a single probe observation using fail-closed P1.3 §4.1/§4.2 rules:
     * - ONLY `403` with GitHub's explicit PAT refusal message and no rate-limit
     *   signal is accepted as [ProbeStatus.PASSED].
     * - `2xx` or `422` validation errors indicate potential write capability
     *   ([ProbeStatus.FAILED_WRITE_CAPABLE]).
     * - Everything else (`401`, `404`, `403` rate-limited/other, `429`, `5xx`,
     *   network error) is refused as [ProbeStatus.AMBIGUOUS_REFUSED].
     */
    fun evaluate(observation: ProbeObservation): SingleProbeOutcome {
        if (observation.networkError || observation.httpCode == null) {
            return SingleProbeOutcome(
                capability = observation.capability,
                status = ProbeStatus.AMBIGUOUS_REFUSED,
                detail = "Network failure prevented explicit permission refusal.",
            )
        }
        val code = observation.httpCode
        if (observation.rateLimitRemaining == "0" || observation.retryAfter != null || code == 429) {
            return SingleProbeOutcome(
                capability = observation.capability,
                status = ProbeStatus.AMBIGUOUS_REFUSED,
                detail = "Rate limit signal present on HTTP $code.",
            )
        }
        if (code in 200..299 || code == 422) {
            return SingleProbeOutcome(
                capability = observation.capability,
                status = ProbeStatus.FAILED_WRITE_CAPABLE,
                detail = "HTTP $code indicates write capability or validation reached.",
            )
        }
        if (code == 403 && containsExplicitPatRefusal(observation.responseBody)) {
            return SingleProbeOutcome(
                capability = observation.capability,
                status = ProbeStatus.PASSED,
                detail = "Explicit fine-grained PAT permission refusal.",
            )
        }
        return SingleProbeOutcome(
            capability = observation.capability,
            status = ProbeStatus.AMBIGUOUS_REFUSED,
            detail = "HTTP $code did not provide explicit PAT permission refusal.",
        )
    }

    /** Evaluate a complete set of probe observations fail-closed. */
    fun evaluateSuite(observations: List<ProbeObservation>): SuiteOutcome {
        val requiredCapabilities = CANDIDATE_PROBES.map { it.capability }.toSet()
        val outcomes = observations.map(::evaluate)
        val observedCapabilities = outcomes.map { it.capability }.toSet()

        val overall = when {
            outcomes.any { it.status == ProbeStatus.FAILED_WRITE_CAPABLE } ->
                ProbeStatus.FAILED_WRITE_CAPABLE
            !observedCapabilities.containsAll(requiredCapabilities) ->
                ProbeStatus.AMBIGUOUS_REFUSED
            outcomes.all { it.status == ProbeStatus.PASSED } ->
                ProbeStatus.PASSED
            else ->
                ProbeStatus.AMBIGUOUS_REFUSED
        }
        return SuiteOutcome(overallStatus = overall, outcomes = outcomes)
    }

    private fun containsExplicitPatRefusal(body: String): Boolean = try {
        val message = JSONObject(body).optString("message", "")
        message.contains(EXPLICIT_PAT_REFUSAL_MESSAGE, ignoreCase = true)
    } catch (_: JSONException) {
        false
    }
}
