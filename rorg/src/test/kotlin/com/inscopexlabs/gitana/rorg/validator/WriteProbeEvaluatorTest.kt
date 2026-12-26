package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WriteProbeEvaluatorTest {

    private val refusalBody = """{"message":"Resource not accessible by personal access token"}"""

    @Test
    fun `defines all six candidate probes from P1_3 section 4_2`() {
        val caps = WriteProbeEvaluator.CANDIDATE_PROBES.map { it.capability }.toSet()
        assertEquals(6, WriteProbeEvaluator.CANDIDATE_PROBES.size)
        assertTrue(caps.contains("contents:write"))
        assertTrue(caps.contains("pull_requests:write"))
        assertTrue(caps.contains("issues:write"))
        assertTrue(caps.contains("administration:write"))
        assertTrue(caps.contains("webhooks:write"))
        assertTrue(caps.contains("actions_variables:write"))
    }

    @Test
    fun `explicit 403 PAT refusal without rate limit passes`() {
        val obs = WriteProbeEvaluator.ProbeObservation(
            capability = "contents:write",
            httpCode = 403,
            responseBody = refusalBody,
            rateLimitRemaining = "4999",
        )
        val outcome = WriteProbeEvaluator.evaluate(obs)
        assertEquals(ProbeStatus.PASSED, outcome.status)
    }

    @Test
    fun `2xx and 422 validation errors fail as write capable`() {
        val created = WriteProbeEvaluator.evaluate(
            WriteProbeEvaluator.ProbeObservation("issues:write", 201, "{}"),
        )
        val validationErr = WriteProbeEvaluator.evaluate(
            WriteProbeEvaluator.ProbeObservation("pulls:write", 422, """{"message":"Validation Failed"}"""),
        )
        assertEquals(ProbeStatus.FAILED_WRITE_CAPABLE, created.status)
        assertEquals(ProbeStatus.FAILED_WRITE_CAPABLE, validationErr.status)
    }

    @Test
    fun `403 with rate limit or generic message fails closed as ambiguous`() {
        val rateLimited = WriteProbeEvaluator.evaluate(
            WriteProbeEvaluator.ProbeObservation(
                capability = "contents:write",
                httpCode = 403,
                responseBody = refusalBody,
                rateLimitRemaining = "0",
            ),
        )
        val retryAfter = WriteProbeEvaluator.evaluate(
            WriteProbeEvaluator.ProbeObservation(
                capability = "contents:write",
                httpCode = 403,
                responseBody = refusalBody,
                retryAfter = "60",
            ),
        )
        val generic403 = WriteProbeEvaluator.evaluate(
            WriteProbeEvaluator.ProbeObservation(
                capability = "contents:write",
                httpCode = 403,
                responseBody = """{"message":"Forbidden"}""",
            ),
        )
        assertEquals(ProbeStatus.AMBIGUOUS_REFUSED, rateLimited.status)
        assertEquals(ProbeStatus.AMBIGUOUS_REFUSED, retryAfter.status)
        assertEquals(ProbeStatus.AMBIGUOUS_REFUSED, generic403.status)
    }

    @Test
    fun `404, 429, 500, and network error fail closed as ambiguous`() {
        assertEquals(
            ProbeStatus.AMBIGUOUS_REFUSED,
            WriteProbeEvaluator.evaluate(
                WriteProbeEvaluator.ProbeObservation("keys:write", 404, "{}"),
            ).status,
        )
        assertEquals(
            ProbeStatus.AMBIGUOUS_REFUSED,
            WriteProbeEvaluator.evaluate(
                WriteProbeEvaluator.ProbeObservation("keys:write", 429, "{}"),
            ).status,
        )
        assertEquals(
            ProbeStatus.AMBIGUOUS_REFUSED,
            WriteProbeEvaluator.evaluate(
                WriteProbeEvaluator.ProbeObservation("keys:write", 500, "{}"),
            ).status,
        )
        assertEquals(
            ProbeStatus.AMBIGUOUS_REFUSED,
            WriteProbeEvaluator.evaluate(
                WriteProbeEvaluator.ProbeObservation("keys:write", null, networkError = true),
            ).status,
        )
    }

    @Test
    fun `suite passes only when all six candidate probes explicitly refuse`() {
        val allRefused = WriteProbeEvaluator.CANDIDATE_PROBES.map {
            WriteProbeEvaluator.ProbeObservation(it.capability, 403, refusalBody, "4990")
        }
        val pass = WriteProbeEvaluator.evaluateSuite(allRefused)
        assertTrue(pass.allPassed)
        assertEquals(ProbeStatus.PASSED, pass.overallStatus)

        val missingOne = allRefused.drop(1)
        val incomplete = WriteProbeEvaluator.evaluateSuite(missingOne)
        assertFalse(incomplete.allPassed)
        assertEquals(ProbeStatus.AMBIGUOUS_REFUSED, incomplete.overallStatus)

        val oneWriteCapable = allRefused.drop(1) + WriteProbeEvaluator.ProbeObservation(
            capability = allRefused.first().capability,
            httpCode = 422,
            responseBody = """{"message":"Validation Failed"}""",
        )
        val failed = WriteProbeEvaluator.evaluateSuite(oneWriteCapable)
        assertFalse(failed.allPassed)
        assertEquals(ProbeStatus.FAILED_WRITE_CAPABLE, failed.overallStatus)
    }
}
