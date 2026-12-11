package com.inscopexlabs.gitana.gitbridge.core.audit

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.core.ports.AuditSinkPort
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Plan task F2: an audit event is metadata only, and content, a token or a body cannot be attached (RTB-09, RTB-54). */
class AuditEventValidatorF2Test {

    private val sha = "0123456789abcdef0123456789abcdef01234567"
    private val token = "ghp_" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4"

    private fun event(
        requestId: String = "req-f2-audit-1",
        principalId: String = "local-agent",
        repo: String? = "example-org/sandbox",
        branch: String? = "task/t1",
        path: String? = "docs/hello.md",
        decision: String = "allowed",
        outcome: String = "succeeded",
        upstream: String? = "2xx",
        commit: String? = sha,
    ) = AuditEvent(
        timestampMillis = 1_798_761_600_000L,
        requestId = requestId,
        principalId = principalId,
        transport = TransportKind.LOCALHOST,
        repo = repo,
        operation = "write_file",
        branch = branch,
        path = path,
        decision = decision,
        outcome = outcome,
        upstreamStatusCategory = upstream,
        commitSha = commit,
        pullRequestNumber = null,
    )

    @Test
    fun `a metadata-only event is accepted`() {
        assertEquals(emptyList<String>(), AuditEventValidator.violations(event()))
    }

    @Test
    fun `a token in any text field is refused and named by field, not by value`() = runTest {
        assertEquals(listOf("principal_id"), AuditEventValidator.violations(event(principalId = token)))
        assertEquals(listOf("branch"), AuditEventValidator.violations(event(branch = "task/$token")))
        assertEquals(listOf("path"), AuditEventValidator.violations(event(path = "docs/$token.md")))

        val sink = ValidatingAuditSink(object : AuditSinkPort {
            override suspend fun record(event: AuditEvent) = fail("A refused event must not reach the store")
        })
        try {
            sink.record(event(branch = "task/$token"))
            fail("Expected the event to be refused")
        } catch (refused: AuditRejectedException) {
            assertEquals(listOf("branch"), refused.fields)
            assertFalse(refused.message!!.contains(token))
        }
    }

    @Test
    fun `file content or a body in the decision or outcome is refused`() {
        val body = "SECRET_FILE_CONTENT line one\nline two"
        assertEquals(listOf("outcome"), AuditEventValidator.violations(event(outcome = body)))
        assertEquals(listOf("decision"), AuditEventValidator.violations(event(decision = "aGVsbG8gd29ybGQ=")))
        assertEquals(listOf("upstream_status_category"), AuditEventValidator.violations(event(upstream = "{\"message\":\"Bad credentials\"}")))
    }

    @Test
    fun `a multi-line body in the path is refused`() {
        assertEquals(listOf("path"), AuditEventValidator.violations(event(path = "docs/a.md\nSECRET")))
    }

    @Test
    fun `malformed identifiers are refused`() {
        assertTrue("request_id" in AuditEventValidator.violations(event(requestId = "short")))
        assertTrue("repo" in AuditEventValidator.violations(event(repo = "not a repo")))
        assertTrue("commit_sha" in AuditEventValidator.violations(event(commit = "abc")))
    }

    @Test
    fun `the wire keys match the properties of audit-event schema exactly`() {
        val schema = AuditEventValidatorF2Test::class.java
            .getResourceAsStream("/schemas/audit-event.v1.json")!!.bufferedReader().use { JSONObject(it.readText()) }
        val definition = schema.getJSONObject("\$defs").getJSONObject("AuditEvent")
        val properties = definition.getJSONObject("properties").keySet().toSet()
        val required = definition.getJSONArray("required").map { it.toString() }.toSet()
        assertEquals(false, definition.getBoolean("additionalProperties"))

        val full = event().copy(pullRequestNumber = 7)
        val wire = AuditEventWire.toMap(full).keys
        assertEquals(properties, wire)

        val minimal = AuditEventWire.toMap(event(repo = null, branch = null, path = null, upstream = null, commit = null).copy(operation = null)).keys
        assertTrue(minimal.containsAll(required))
        assertTrue(properties.containsAll(minimal))
        assertEquals("localhost", AuditEventWire.toMap(full)["transport"])
        assertEquals("2027-01-01T00:00:00Z", AuditEventWire.toMap(full)["timestamp"])
    }

    @Test
    fun `WriteFileArgs masks its content when printed`() {
        val args = WriteFileArgs("example-org/sandbox", "docs/a.md", "SECRET_FILE_CONTENT", "task/t1", "msg")
        assertFalse(args.toString().contains("SECRET_FILE_CONTENT"))
        assertTrue(args.toString().contains("<redacted>"))
    }
}
