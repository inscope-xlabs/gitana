package com.inscopexlabs.gitana.gitbridge.local.mapping

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.ResponseEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCategory
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.error.ExecutionState
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalEnvelopeMapperTest {
    private val mapper = LocalEnvelopeMapper()

    @Test
    fun parsesValidListBranchesAndReadFile() {
        val listBody = """
            {
              "contract_version": "1.0",
              "request_id": "req-list-001",
              "issued_at": "2026-11-28T00:00:00Z",
              "expires_at": "2026-11-28T00:05:00Z",
              "principal": {"id": "local-agent", "transport": "localhost"},
              "operation": "list_branches",
              "arguments": {"repo": "example-org/sandbox", "page": 1, "per_page": 20}
            }
        """.trimIndent()
        val listParsed = mapper.parseRequest("list_branches", listBody)
        assertTrue(listParsed is LocalEnvelopeMapper.ParseResult.Ok)
        val listEnv = (listParsed as LocalEnvelopeMapper.ParseResult.Ok).envelope
        assertEquals(ToolOperation.LIST_BRANCHES, listEnv.operation)
        assertEquals(ListBranchesArgs("example-org/sandbox", 1, 20), listEnv.arguments)

        val readBody = """
            {
              "contract_version": "1.0",
              "request_id": "req-read-001",
              "issued_at": "2026-11-28T00:00:00Z",
              "expires_at": "2026-11-28T00:05:00Z",
              "principal": {"id": "local-agent", "transport": "localhost"},
              "operation": "read_file",
              "arguments": {"repo": "example-org/sandbox", "path": "README.md", "ref": "main"}
            }
        """.trimIndent()
        val readParsed = mapper.parseRequest("read_file", readBody)
        assertTrue(readParsed is LocalEnvelopeMapper.ParseResult.Ok)
        val readEnv = (readParsed as LocalEnvelopeMapper.ParseResult.Ok).envelope
        assertEquals(ToolOperation.READ_FILE, readEnv.operation)
        assertEquals(ReadFileArgs("example-org/sandbox", "README.md", "main"), readEnv.arguments)
    }

    @Test
    fun rejectsPathOperationMismatch() {
        val body = """
            {
              "contract_version": "1.0",
              "request_id": "req-mismatch-001",
              "issued_at": "2026-11-28T00:00:00Z",
              "expires_at": "2026-11-28T00:05:00Z",
              "principal": {"id": "local-agent", "transport": "localhost"},
              "operation": "read_file",
              "arguments": {"repo": "example-org/sandbox", "path": "README.md", "ref": "main"}
            }
        """.trimIndent()
        val parsed = mapper.parseRequest("list_branches", body)
        assertTrue(parsed is LocalEnvelopeMapper.ParseResult.Fail)
        assertEquals(ErrorCode.VALIDATION_FAILED, (parsed as LocalEnvelopeMapper.ParseResult.Fail).error.code)
    }

    @Test
    fun rejectsUnknownEnvelopeField() {
        val body = """
            {
              "contract_version": "1.0",
              "request_id": "req-unknown-001",
              "issued_at": "2026-11-28T00:00:00Z",
              "expires_at": "2026-11-28T00:05:00Z",
              "principal": {"id": "local-agent", "transport": "localhost"},
              "operation": "list_branches",
              "arguments": {"repo": "example-org/sandbox"},
              "unexpected": true
            }
        """.trimIndent()
        val parsed = mapper.parseRequest("list_branches", body)
        assertTrue(parsed is LocalEnvelopeMapper.ParseResult.Fail)
        assertEquals(ErrorCode.VALIDATION_FAILED, (parsed as LocalEnvelopeMapper.ParseResult.Fail).error.code)
    }

    @Test
    fun rejectsInvalidRfc3339Timestamp() {
        val body = """
            {
              "contract_version": "1.0",
              "request_id": "req-time-001",
              "issued_at": "2026-11-28 00:00:00",
              "expires_at": "2026-11-28T00:05:00Z",
              "principal": {"id": "local-agent", "transport": "localhost"},
              "operation": "list_branches",
              "arguments": {"repo": "example-org/sandbox"}
            }
        """.trimIndent()
        val parsed = mapper.parseRequest("list_branches", body)
        assertTrue(parsed is LocalEnvelopeMapper.ParseResult.Fail)
        assertEquals(ErrorCode.VALIDATION_FAILED, (parsed as LocalEnvelopeMapper.ParseResult.Fail).error.code)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsSucceededResponseWithError() {
        mapper.toResponseJson(
            ResponseEnvelope(
                requestId = "req-bad-001",
                state = RequestState.SUCCEEDED,
                result = ToolResult.BranchList(listOf("main"), hasMore = false),
                error = BridgeError(
                    ErrorCode.INTERNAL,
                    ErrorCategory.INTERNAL,
                    500,
                    false,
                    ExecutionState.FAILED,
                    "contradiction",
                ),
            ),
        )
    }

    @Test
    fun acceptsOnlySixCanonicalOperations() {
        val unknown = mapper.parseRequest("run_shell", "{}")
        assertTrue(unknown is LocalEnvelopeMapper.ParseResult.Fail)
        assertEquals(ErrorCode.VALIDATION_FAILED, (unknown as LocalEnvelopeMapper.ParseResult.Fail).error.code)

        val caps = mapper.toCapabilitiesJson()
        ToolOperation.entries.forEach { op ->
            assertTrue("missing ${op.wireName}", "\"${op.wireName}\"" in caps)
        }
        assertEquals(6, ToolOperation.entries.size)
    }

    @Test
    fun wrongJsonTypesAreValidationErrorsNotExceptions() {
        val broken = listOf(
            envelope().replace("\"1.0\"", "1.0"),
            envelope().replace("\"req-strict-001\"", "12345678"),
            envelope().replace("\"2026-11-28T00:00:00Z\"", "null"),
            envelope().replace(PRINCIPAL, "\"local-agent\""),
            envelope().replace("\"local-agent\"", "7"),
            envelope().replace("\"operation\":\"write_file\"", "\"operation\":[]"),
            envelope(arguments = "[]"),
            envelope(arguments = WRITE_ARGS.replace("\"hello\"", "5")),
            envelope(arguments = WRITE_ARGS.replace("\"hello\"", "null")),
            envelope(arguments = WRITE_ARGS.replace("\"hello\"", "{}")),
        )
        broken.forEach { assertInvalid("write_file", it) }
    }

    @Test
    fun integersAreNeverCoercedAndStayInRange() {
        fun list(extra: String) = envelope("list_branches", """{"repo":"example-org/sandbox",$extra}""")
        listOf(
            "\"page\":\"2\"", "\"page\":1.5", "\"page\":0", "\"page\":null",
            "\"page\":4294967297", "\"per_page\":101", "\"per_page\":true",
        ).forEach { assertInvalid("list_branches", list(it)) }
        assertTrue(mapper.parseRequest("list_branches", list("\"per_page\":100")) is LocalEnvelopeMapper.ParseResult.Ok)
    }

    @Test
    fun onlyOneStrictJsonObjectIsAccepted() {
        assertTrue(mapper.parseRequest("write_file", envelope()) is LocalEnvelopeMapper.ParseResult.Ok)
        listOf(
            envelope() + "{}",
            envelope() + " trailing",
            envelope().replace("\"hello\"", "'hello'"),
            "/* note */" + envelope(),
            envelope().replaceFirst("{", "{\"operation\":\"read_file\","),
            "{\"a\":" + "[".repeat(100_000),
            "",
        ).forEach { assertInvalid("write_file", it) }
    }

    @Test
    fun argumentsMustMeetTheirSchemaBounds() {
        listOf(
            WRITE_ARGS.replace("example-org/sandbox", "https://example.com/x"),
            WRITE_ARGS.replace("\"feature\"", "\"bad branch\""),
            WRITE_ARGS.replace("\"README.md\"", "\"\""),
            WRITE_ARGS.replace("README.md", "a\\u0000b"),
            WRITE_ARGS.replace("\"msg\"", "\"\""),
            WRITE_ARGS.replace("msg", "m".repeat(2_049)),
        ).forEach { assertInvalid("write_file", envelope(arguments = it)) }
        assertInvalid(
            "create_pull_request",
            envelope(
                "create_pull_request",
                """{"repo":"example-org/sandbox","head":"feature","base":"main","title":"${"t".repeat(257)}"}""",
            ),
        )
    }

    @Test
    fun bytesThatAreNotUtf8AreRefused() {
        val bytes = envelope().toByteArray()
        bytes[envelope().indexOf("hello")] = 0xFF.toByte()
        val parsed = mapper.parseRequest("write_file", bytes)
        assertEquals(ErrorCode.VALIDATION_FAILED, (parsed as LocalEnvelopeMapper.ParseResult.Fail).error.code)
    }

    @Test
    fun contentTypeMustBeJson() {
        assertNull(mapper.checkContentType(listOf("application/json")))
        assertNull(mapper.checkContentType(listOf("Application/JSON; charset=UTF-8")))
        listOf(
            emptyList(),
            listOf("text/plain"),
            listOf("application/json; charset=utf-16"),
            listOf("application/json", "application/json"),
        ).forEach { assertEquals(ErrorCode.VALIDATION_FAILED, mapper.checkContentType(it)?.code) }
    }

    @Test
    fun errorMessagesStayWithinTheirBound() {
        val body = envelope().replaceFirst("{", "{\"${"k".repeat(5_000)}\":1,")
        val parsed = mapper.parseRequest("write_file", body) as LocalEnvelopeMapper.ParseResult.Fail
        assertTrue(parsed.error.message.length <= 1_024)
    }

    private fun assertInvalid(operation: String, body: String) {
        val parsed = mapper.parseRequest(operation, body)
        assertTrue(body.take(300), parsed is LocalEnvelopeMapper.ParseResult.Fail)
        assertEquals(ErrorCode.VALIDATION_FAILED, (parsed as LocalEnvelopeMapper.ParseResult.Fail).error.code)
    }

    private fun envelope(operation: String = "write_file", arguments: String = WRITE_ARGS): String =
        """{"contract_version":"1.0","request_id":"req-strict-001","issued_at":"2026-11-28T00:00:00Z",""" +
            """"expires_at":"2026-11-28T00:05:00Z","principal":$PRINCIPAL,""" +
            """"operation":"$operation","arguments":$arguments}"""

    private companion object {
        const val PRINCIPAL = """{"id":"local-agent","transport":"localhost"}"""
        const val WRITE_ARGS =
            """{"repo":"example-org/sandbox","path":"README.md","content":"hello","branch":"feature","message":"msg"}"""
    }
}
