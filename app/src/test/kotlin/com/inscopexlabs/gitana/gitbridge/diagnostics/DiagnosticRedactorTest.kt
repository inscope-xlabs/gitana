package com.inscopexlabs.gitana.gitbridge.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** No credential survives redaction, and ordinary text is left alone. */
class DiagnosticRedactorTest {

    private val classic = "ghp_" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8"
    private val fineGrained = "github_pat_" + "11ABCDEFG0abcdefghijkl_mnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOP"

    @Test
    fun githubTokensAreRemovedWhereverTheyAppear() {
        val all = listOf(classic, fineGrained, "gho_" + "x".repeat(36), "ghu_" + "y".repeat(36),
            "ghs_" + "z".repeat(36), "ghr_" + "w".repeat(36))
        all.forEach { token ->
            val out = DiagnosticRedactor.redact("failed for https://x@api.github.com/?t=$token&a=1 end")
            assertFalse(out, out.contains(token))
            assertTrue(out, out.contains(DiagnosticRedactor.REDACTED))
        }
    }

    @Test
    fun authorizationHeadersKeepTheirNameAndLoseTheValue() {
        val out = DiagnosticRedactor.redact("Authorization: Bearer abcdef123456\nnext line")
        assertEquals("Authorization: ${DiagnosticRedactor.REDACTED}\nnext line", out)
        assertFalse(DiagnosticRedactor.redact("authorization=token abc123xyz").contains("abc123xyz"))
    }

    @Test
    fun keyedSecretsLoseTheirValue() {
        listOf(
            "token=hunter2secret" to "hunter2secret",
            "access_token: abc.def-123" to "abc.def-123",
            "{\"password\": \"correct-horse\"}" to "correct-horse",
            "api_key=K3Y-VALUE&x=1" to "K3Y-VALUE",
            "client_secret=s3cr3tvalue" to "s3cr3tvalue",
        ).forEach { (input, secret) ->
            val out = DiagnosticRedactor.redact(input)
            assertFalse(out, out.contains(secret))
        }
        assertEquals("api_key=${DiagnosticRedactor.REDACTED}&x=1", DiagnosticRedactor.redact("api_key=K3Y-VALUE&x=1"))
    }

    @Test
    fun aBareBearerValueIsRemoved() {
        assertFalse(DiagnosticRedactor.redact("sent Bearer abcdefghij0123 upstream").contains("abcdefghij0123"))
    }

    @Test
    fun ordinaryTextAndEmptyTextAreUnchanged() {
        val plain = "java.lang.IllegalStateException: graph exploded at TaskViewModel.kt:42"
        assertEquals(plain, DiagnosticRedactor.redact(plain))
        assertEquals("", DiagnosticRedactor.redact(""))
    }

    @Test
    fun redactingTwiceChangesNothingMore() {
        val once = DiagnosticRedactor.redact("token=$classic Authorization: Bearer abcdef123456")
        assertEquals(once, DiagnosticRedactor.redact(once))
    }
}
