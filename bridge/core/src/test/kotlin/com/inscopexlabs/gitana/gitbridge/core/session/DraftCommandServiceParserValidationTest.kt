package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * E7 — Parser validation: duplicates, unknown params, malformed percent-encoding,
 * UTF-8 byte count, encoded/decoded size, supported enc, URL length limits.
 */
class DraftCommandServiceParserValidationTest {

    private fun service() = E7Fixture.newServiceUnderTest()

    private fun parse(input: String): CommandParseResult = service().parseUrlQuery(input)

    // ---------------------------------------------------------------
    // Duplicate / unknown parameters
    // ---------------------------------------------------------------

    @Test
    fun `duplicate parameter key with same value is refused`() {
        val res = parse("https://relay.example/s?t=cap&cmd=status&cmd=status")
        assertTrue(res is CommandParseResult.Rejected)
        assertEquals(ErrorCode.VALIDATION_FAILED, (res as CommandParseResult.Rejected).errorCode)
    }

    @Test
    fun `duplicate parameter key with different value is refused`() {
        val res = parse("https://relay.example/s?t=cap&cmd=new&op=write_file&op=read_file&seq=1")
        assertTrue(res is CommandParseResult.Rejected)
        assertEquals(ErrorCode.VALIDATION_FAILED, (res as CommandParseResult.Rejected).errorCode)
    }

    @Test
    fun `unknown parameter key is refused`() {
        val res = parse("https://relay.example/s?t=cap&cmd=status&zzz=2")
        assertTrue(res is CommandParseResult.Rejected)
        assertEquals(ErrorCode.VALIDATION_FAILED, (res as CommandParseResult.Rejected).errorCode)
    }

    @Test
    fun `unknown operation is refused`() {
        val svc = service()
        val session = E7Fixture.fakeSession()
        val res = svc.handleUrl(session, "https://relay.example/s?t=cap&cmd=new&op=unknown_op&seq=1")
        assertTrue(res is CommandResult.Refused)
        assertEquals(CommandRejection.UNKNOWN_OPERATION, (res as CommandResult.Refused).kind)
    }

    @Test
    fun `unknown field within a known operation is refused`() {
        val svc = service()
        val session = E7Fixture.fakeSession()
        svc.handle(session, command = "new", seq = 1, op = ToolOperation.READ_FILE.wireName)

        val res = svc.handleUrl(
            session,
            "https://relay.example/s?t=cap&cmd=set&field=unknownfield&value=x&seq=2",
        )
        assertTrue(res is CommandResult.Refused)
        assertEquals(CommandRejection.UNKNOWN_FIELD, (res as CommandResult.Refused).kind)
    }

    // ---------------------------------------------------------------
    // Percent-encoding
    // ---------------------------------------------------------------

    @Test
    fun `malformed percent-encoding bare percent is refused`() {
        val res = parse("https://relay.example/s?t=cap&cmd=set&field=path&value=%&seq=2")
        assertTrue(res is CommandParseResult.Rejected)
        assertEquals(ErrorCode.VALIDATION_FAILED, (res as CommandParseResult.Rejected).errorCode)
    }

    @Test
    fun `malformed percent-encoding percent Z is refused`() {
        val res = parse("https://relay.example/s?t=cap&cmd=set&field=path&value=%Z0&seq=2")
        assertTrue(res is CommandParseResult.Rejected)
        assertEquals(ErrorCode.VALIDATION_FAILED, (res as CommandParseResult.Rejected).errorCode)
    }

    @Test
    fun `truncated percent-encoding percent 1 is refused`() {
        val res = parse("https://relay.example/s?t=cap&cmd=set&field=path&value=%1&seq=2")
        assertTrue(res is CommandParseResult.Rejected)
        assertEquals(ErrorCode.VALIDATION_FAILED, (res as CommandParseResult.Rejected).errorCode)
    }

    @Test
    fun `plus sign vs percent-20 is handled per contract`() {
        // Strict RFC 3986 URI percent-decoding preserves '+' literally and decodes '%20' as space.
        val res = parse("https://relay.example/s?t=cap&cmd=set&field=path&value=a+b%20c&seq=2")
        assertTrue(res is CommandParseResult.Parsed)
        assertEquals("a+b c", (res as CommandParseResult.Parsed).value)
    }

    @Test
    fun `non-ASCII UTF-8 percent-encoding decodes correctly`() {
        // U+20AC Euro sign = E2 82 AC in UTF-8
        val res = parse("https://relay.example/s?t=cap&cmd=set&field=message&value=price%E2%82%AC10&seq=2")
        assertTrue(res is CommandParseResult.Parsed)
        assertEquals("price€10", (res as CommandParseResult.Parsed).value)
    }

    // ---------------------------------------------------------------
    // UTF-8 byte counting
    // ---------------------------------------------------------------

    @Test
    fun `value at UTF-8 byte limit is accepted`() {
        // 682 * 3-byte CJK chars (2046 UTF-8 bytes) + "ab" (2 bytes) = 2048 bytes, URL length < 900.
        val payload = "中".repeat(682) + "ab"
        assertEquals(2_048, payload.toByteArray(Charsets.UTF_8).size)
        val url = "https://relay.example/s?t=cap&cmd=set&field=message&value=$payload&seq=2"
        assertTrue(url.length <= SessionDraft.MAX_URL_CHARS)

        val res = parse(url)
        assertTrue("Expected 2048-byte UTF-8 value to parse, got $res", res is CommandParseResult.Parsed)
    }

    @Test
    fun `value at UTF-8 byte limit +1 is refused`() {
        val payload = "中".repeat(682) + "abc"
        assertEquals(2_049, payload.toByteArray(Charsets.UTF_8).size)
        val url = "https://relay.example/s?t=cap&cmd=set&field=message&value=$payload&seq=2"
        assertTrue(url.length <= SessionDraft.MAX_URL_CHARS)

        val res = parse(url)
        assertTrue(res is CommandParseResult.Rejected)
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, (res as CommandParseResult.Rejected).errorCode)
    }

    @Test
    fun `multi-byte characters are counted in bytes, not chars`() {
        // 4 supplementary emoji chars = 8 UTF-16 chars, 16 UTF-8 bytes; verify draft & command check UTF-8 bytes.
        val svc = service()
        val session = E7Fixture.fakeSession()
        svc.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        val fourEmoji = "\uD83C\uDF89".repeat(4)
        assertEquals(16, fourEmoji.toByteArray(Charsets.UTF_8).size)
        svc.handle(session, command = "append", seq = 2, field = "content", enc = "text", data = fourEmoji)
        assertEquals(16, svc.currentDraft(session.id)?.sizeBytes())

        // 512 * 4-byte emoji = 2048 bytes accepted; 513 * 4-byte = 2052 bytes refused (< 2048 UTF-16 chars).
        val atLimit = "\uD83C\uDF89".repeat(512)
        val overLimit = "\uD83C\uDF89".repeat(513)
        assertTrue(overLimit.length < SessionDraft.MAX_ENCODED_DATA_PER_COMMAND)
        assertTrue(svc.handle(session, command = "append", seq = 3, field = "content", enc = "text", data = atLimit) is CommandResult.Accepted)
        val refused = svc.handle(session, command = "append", seq = 4, field = "content", enc = "text", data = overLimit)
        assertTrue(refused is CommandResult.Refused)
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, (refused as CommandResult.Refused).errorCode)
    }

    @Test
    fun `encoded size and decoded size are both checked`() {
        val svc = service()
        val session = E7Fixture.fakeSession()
        svc.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        // Base64 encoded size = 2052 bytes (> 2048 limit), while decoded size = 1539 bytes (< 2048 limit).
        val raw = ByteArray(1_539) { 0x41 }
        val encoded = Base64.getEncoder().encodeToString(raw)
        assertEquals(2_052, encoded.toByteArray(Charsets.UTF_8).size)
        val encodedTooLarge = svc.handle(
            session,
            command = "append",
            seq = 2,
            field = "content",
            enc = "base64",
            data = encoded,
        )
        assertTrue(encodedTooLarge is CommandResult.Refused)
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, (encodedTooLarge as CommandResult.Refused).errorCode)

        // Also verify URL-layer raw encoded byte check vs URL char length:
        // 683 * '中' = 2049 raw UTF-8 bytes in URL query (< 900 chars total URL).
        val urlEncodedOverflow = "https://relay.example/s?t=cap&cmd=set&field=message&value=${"中".repeat(683)}&seq=2"
        assertTrue(urlEncodedOverflow.length <= SessionDraft.MAX_URL_CHARS)
        val parsed = parse(urlEncodedOverflow)
        assertTrue(parsed is CommandParseResult.Rejected)
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, (parsed as CommandParseResult.Rejected).errorCode)
    }

    // ---------------------------------------------------------------
    // enc parameter
    // ---------------------------------------------------------------

    @Test
    fun `supported enc value is accepted`() {
        val textRes = parse("https://relay.example/s?t=cap&cmd=append&field=content&enc=text&data=hello&seq=2")
        val b64Res = parse("https://relay.example/s?t=cap&cmd=append&field=content&enc=base64&data=aGVsbG8=&seq=2")
        assertTrue(textRes is CommandParseResult.Parsed)
        assertEquals("text", (textRes as CommandParseResult.Parsed).enc)
        assertTrue(b64Res is CommandParseResult.Parsed)
        assertEquals("base64", (b64Res as CommandParseResult.Parsed).enc)
    }

    @Test
    fun `unsupported enc value is refused`() {
        val res = parse("https://relay.example/s?t=cap&cmd=append&field=content&enc=latin-1&data=hello&seq=2")
        assertTrue(res is CommandParseResult.Rejected)
        assertEquals(ErrorCode.VALIDATION_FAILED, (res as CommandParseResult.Rejected).errorCode)
    }

    @Test
    fun `missing enc defaults per contract or is refused`() {
        // Missing enc parses with enc=null and defaults to UTF-8 "text" decoding in DraftCommandService.
        val parsed = parse("https://relay.example/s?t=cap&cmd=append&field=content&data=hello&seq=2")
        assertTrue(parsed is CommandParseResult.Parsed)
        val svc = service()
        val session = E7Fixture.fakeSession()
        svc.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
        val accepted = svc.handleUrl(session, "https://relay.example/s?t=cap&cmd=append&field=content&data=hello&seq=2")
        assertTrue(accepted is CommandResult.Accepted)
        val content = svc.currentDraft(session.id)?.get("content") as DraftFieldValue.Parts
        assertEquals("hello", content.concatenated().toString(Charsets.UTF_8))
    }

    // ---------------------------------------------------------------
    // URL length
    // ---------------------------------------------------------------

    @Test
    fun `URL at contract length limit is accepted`() {
        val prefix = "https://relay.example/s?t=cap&cmd=set&field=message&seq=2&value="
        val padding = "a".repeat(SessionDraft.MAX_URL_CHARS - prefix.length)
        val url = prefix + padding
        assertEquals(SessionDraft.MAX_URL_CHARS, url.length)

        val res = parse(url)
        assertTrue(res is CommandParseResult.Parsed)
    }

    @Test
    fun `URL at contract length limit +1 is refused`() {
        val prefix = "https://relay.example/s?t=cap&cmd=set&field=message&seq=2&value="
        val padding = "a".repeat(SessionDraft.MAX_URL_CHARS - prefix.length + 1)
        val url = prefix + padding
        assertEquals(SessionDraft.MAX_URL_CHARS + 1, url.length)

        val res = parse(url)
        assertTrue(res is CommandParseResult.Rejected)
        assertEquals(ErrorCode.PAYLOAD_TOO_LARGE, (res as CommandParseResult.Rejected).errorCode)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `parser refusal does not echo parameter values`() {
        val secret = "SECRET_VALUE_%Z_98765"
        val res = parse("https://relay.example/s?t=cap&cmd=set&field=path&value=$secret&seq=2") as CommandParseResult.Rejected
        assertFalse(res.reason.contains("SECRET_VALUE"))
        assertFalse(res.reason.contains("98765"))
    }
}
