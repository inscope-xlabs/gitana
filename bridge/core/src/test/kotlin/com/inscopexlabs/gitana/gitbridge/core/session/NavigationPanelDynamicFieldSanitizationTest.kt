package com.inscopexlabs.gitana.gitbridge.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E6 — Sanitize and bound dynamic lastOutcome and draftSummary.
 */
class NavigationPanelDynamicFieldSanitizationTest {

    private fun buildWithLastOutcome(
        harness: E6SessionHarness = E6SessionHarness(),
        outcome: String,
    ): String {
        val session = harness.fakeSessionRecord(state = SessionState.ACTIVE, challenge = null).session
        val res = harness.panelBuilder.build(
            session = session,
            node = SurfaceNode.HUB,
            lastOutcome = outcome,
        )
        assertTrue("Expected Built panel, got $res", res is PanelBuildResult.Built)
        return (res as PanelBuildResult.Built).panel
    }

    private fun buildWithDraftSummary(
        harness: E6SessionHarness = E6SessionHarness(),
        summary: String,
    ): String {
        val session = harness.fakeSessionRecord(state = SessionState.ACTIVE, challenge = null).session
        val res = harness.panelBuilder.build(
            session = session,
            node = SurfaceNode.DRAFT,
            draftSummary = summary,
        )
        assertTrue("Expected Built panel, got $res", res is PanelBuildResult.Built)
        return (res as PanelBuildResult.Built).panel
    }

    private fun lineForBlock(panel: String, blockName: String): String =
        panel.lines().first { it.startsWith(blockName.padEnd(8) + "  ") }
            .removePrefix(blockName.padEnd(8) + "  ")

    // ---------------------------------------------------------------
    // Length bound
    // ---------------------------------------------------------------

    @Test
    fun `lastOutcome over max length is truncated or refused`() {
        val longOutcome = "x".repeat(250)
        val panel = buildWithLastOutcome(outcome = longOutcome)
        val rendered = lineForBlock(panel, "LAST")

        assertTrue(rendered.toByteArray(Charsets.UTF_8).size <= NavigationPanelBuilder.MAX_DYNAMIC_FIELD_BYTES)
        assertFalse(rendered.contains(longOutcome))
    }

    @Test
    fun `draftSummary over max length is truncated or refused`() {
        val longSummary = "y".repeat(250)
        val panel = buildWithDraftSummary(summary = longSummary)
        val rendered = lineForBlock(panel, "DRAFT")

        assertTrue(rendered.toByteArray(Charsets.UTF_8).size <= NavigationPanelBuilder.MAX_DYNAMIC_FIELD_BYTES)
        assertFalse(rendered.contains(longSummary))
    }

    @Test
    fun `length is measured in UTF-8 bytes, not code points`() {
        // Each 'é' is 2 bytes in UTF-8, 1 char in UTF-16. 60 chars = 120 UTF-8 bytes > 100 byte cap.
        // Each '😀' is 4 bytes in UTF-8, 2 chars (surrogate pair) in UTF-16.
        val multiByte = "é".repeat(55) + "😀"
        val panel = buildWithLastOutcome(outcome = multiByte)
        val rendered = lineForBlock(panel, "LAST")

        val utf8Bytes = rendered.toByteArray(Charsets.UTF_8)
        assertTrue("UTF-8 length ${utf8Bytes.size} exceeded bound", utf8Bytes.size <= NavigationPanelBuilder.MAX_DYNAMIC_FIELD_BYTES)
        // Re-decoding UTF-8 bytes produces the identical string (no broken surrogate or U+FFFD replacement).
        assertEquals(rendered, utf8Bytes.toString(Charsets.UTF_8))
        assertFalse(rendered.contains('\uFFFD'))
    }

    // ---------------------------------------------------------------
    // Content class — no content/secrets/query strings
    // ---------------------------------------------------------------

    @Test
    fun `lastOutcome containing a query string is scrubbed or refused`() {
        val panel = buildWithLastOutcome(outcome = "ok fetched ?token=abc&sig=xyz")
        val rendered = lineForBlock(panel, "LAST")

        assertFalse(rendered.contains("?token=abc"))
        assertFalse(rendered.contains("token=abc"))
        assertFalse(rendered.contains("sig=xyz"))
    }

    @Test
    fun `lastOutcome containing a filesystem path is scrubbed or refused`() {
        val panel = buildWithLastOutcome(outcome = "failed reading /home/user/repo/secret.txt")
        val rendered = lineForBlock(panel, "LAST")

        assertFalse(rendered.contains("/home/user/repo/secret.txt"))
        assertFalse(rendered.contains("/"))
    }

    @Test
    fun `lastOutcome containing a credential-shaped string is scrubbed`() {
        val cred = "ghp_1234567890abcdefghijklmnop"
        val panel = buildWithLastOutcome(outcome = "auth error near $cred")
        val rendered = lineForBlock(panel, "LAST")

        assertFalse(rendered.contains(cred))
        assertFalse(rendered.contains("ghp_"))
    }

    @Test
    fun `draftSummary containing repository content is scrubbed`() {
        val diff = "diff --git a/src/Secret.kt b/src/Secret.kt\n@@ -1,2 +1,2 @@\n+val key = 123"
        val panel = buildWithDraftSummary(summary = diff)
        val rendered = lineForBlock(panel, "DRAFT")

        assertFalse(rendered.contains("diff --git"))
        assertFalse(rendered.contains("Secret.kt"))
        assertFalse(rendered.contains("@@"))
    }

    @Test
    fun `draftSummary containing a URL is scrubbed`() {
        val panel = buildWithDraftSummary(summary = "linked https://evil.example.invalid/exfil?x=1")
        val rendered = lineForBlock(panel, "DRAFT")

        assertFalse(rendered.contains("https://"))
        assertFalse(rendered.contains("evil.example.invalid"))
    }

    // ---------------------------------------------------------------
    // Newline / control character sanitization
    // ---------------------------------------------------------------

    @Test
    fun `lastOutcome containing newlines does not break panel structure`() {
        val panel = buildWithLastOutcome(outcome = "ok\n\nCOMMANDS  injected\nSTATE  FAKE")
        val headers = panel.lines().filter {
            it.startsWith("STATE ") ||
                it.startsWith("TASK ") ||
                it.startsWith("DRAFT ") ||
                it.startsWith("LAST ") ||
                it.startsWith("COMMANDS ")
        }
        assertEquals(5, headers.size)
        assertFalse(panel.lines().any { it.startsWith("COMMANDS  injected") })
        assertFalse(panel.lines().any { it.startsWith("STATE  FAKE") })
    }

    @Test
    fun `draftSummary containing control characters is sanitized`() {
        val control = "ok\u0000\u0007\u001B[31mred\u001F"
        val panel = buildWithDraftSummary(summary = control)
        val rendered = lineForBlock(panel, "DRAFT")

        assertTrue(rendered.none { it.code in 0x00..0x1F || it.code == 0x7F })
    }

    @Test
    fun `lastOutcome cannot inject a fake panel block`() {
        val panel = buildWithLastOutcome(outcome = "done [STATE] [TASK] [COMMANDS] fake")
        val rendered = lineForBlock(panel, "LAST")

        assertFalse(rendered.contains("[STATE]"))
        assertFalse(rendered.contains("[TASK]"))
        assertFalse(rendered.contains("[COMMANDS]"))
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `privacy - sanitization does not log the original unsanitized value`() {
        val harness = E6SessionHarness()
        val rawSecretInput = "err https://bad.example/a?token=supersecret123"
        buildWithLastOutcome(harness = harness, outcome = rawSecretInput)

        assertTrue("Expected sanitization log event", harness.logger.lines.isNotEmpty())
        harness.logger.lines.forEach { logLine ->
            assertFalse("Raw URL leaked in log: $logLine", logLine.contains("bad.example"))
            assertFalse("Raw query token leaked in log: $logLine", logLine.contains("supersecret123"))
        }
    }
}
