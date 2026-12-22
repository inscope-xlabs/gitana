package com.inscopexlabs.gitana.bbranch.ledger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies credential scrubbing rules before text enters the audit ledger or task events (Q14 A).
 */
class LedgerRedactorTest {

    @Test
    fun redactsGitHubTokensAndHeaders() {
        val classic = "ghp_1234567890abcdefghijklmnopABCDEFGHIJ"
        val fineGrained = "github_pat_11ABCDEFG_0123456789abcdefghijklmnopqrstuvwxyz"
        val input = "HTTP 401 for Authorization: Bearer $classic and token=$fineGrained"

        val redacted = LedgerRedactor.redact(input)

        assertFalse(redacted.contains(classic))
        assertFalse(redacted.contains(fineGrained))
        assertTrue(redacted.contains(LedgerRedactor.REDACTED))
        assertTrue(redacted.contains("HTTP 401"))
    }

    @Test
    fun redactsEmbeddedUrlCredentialsAndQueryTokens() {
        val url = "Failed cloning https://x-access-token:supersecretvalue@github.com/org/repo.git?access_token=tok123456789&ref=main"
        val redacted = LedgerRedactor.redact(url)

        assertFalse(redacted.contains("supersecretvalue"))
        assertFalse(redacted.contains("tok123456789"))
        assertTrue(redacted.contains("github.com/org/repo.git"))
        assertTrue(redacted.contains("ref=main"))
    }

    @Test
    fun redactsExplicitSessionSecretsAndPrivateKeys() {
        val custom = "custom-session-opaque-value-998877"
        val pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIEowIBAAKCAQE...\n-----END RSA PRIVATE KEY-----"
        val input = "error using $custom; key=$pem"

        val redacted = LedgerRedactor.redact(input, explicitSecrets = listOf(custom))

        assertFalse(redacted.contains(custom))
        assertFalse(redacted.contains("MIIEowIBAAKCAQE"))
        assertTrue(redacted.contains("error using ${LedgerRedactor.REDACTED}"))
    }

    @Test
    fun redactsCloudTokensAndJwtsAndIsIdempotent() {
        val aws = "AKIAIOSFODNN7EXAMPLE"
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U"
        val input = "aws=$aws jwt=$jwt"

        val once = LedgerRedactor.redact(input)
        val twice = LedgerRedactor.redact(once)

        assertFalse(once.contains(aws))
        assertFalse(once.contains(jwt))
        assertEquals(once, twice)
    }

    @Test
    fun preservesNormalDiagnosticText() {
        val input = "Branch bbranch/task-42 head mismatch: expected abcdef0123, observed 9876543210"
        assertEquals(input, LedgerRedactor.redact(input))
    }
}
