package com.inscopexlabs.gitana.rorg.validator

import com.inscopexlabs.gitana.rorg.model.FormatErrorReason
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import com.inscopexlabs.gitana.rorg.model.ValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PatFormatValidatorTest {

    private val validFineGrained =
        "github_pat_" + "A".repeat(40)

    @Test
    fun `empty token is rejected`() {
        val result = PatFormatValidator.validateGitHubPat("")
        assertTrue(result is ValidationResult.FormatError)
        assertEquals(
            FormatErrorReason.EMPTY,
            (result as ValidationResult.FormatError).reason
        )
    }

    @Test
    fun `classic ghp token is rejected`() {
        val result = PatFormatValidator.validateGitHubPat("ghp_" + "x".repeat(36))
        assertTrue(result is ValidationResult.FormatError)
        assertEquals(
            FormatErrorReason.CLASSIC_PAT_REJECTED,
            (result as ValidationResult.FormatError).reason
        )
    }

    @Test
    fun `classic oauth gho token is rejected`() {
        val result = PatFormatValidator.validateGitHubPat("gho_" + "x".repeat(36))
        assertTrue(result is ValidationResult.FormatError)
        assertEquals(
            FormatErrorReason.CLASSIC_PAT_REJECTED,
            (result as ValidationResult.FormatError).reason
        )
    }

    @Test
    fun `unknown prefix is rejected`() {
        val result = PatFormatValidator.validateGitHubPat("not_a_pat_" + "x".repeat(36))
        assertTrue(result is ValidationResult.FormatError)
        assertEquals(
            FormatErrorReason.PAT_PREFIX_INVALID,
            (result as ValidationResult.FormatError).reason
        )
    }

    @Test
    fun `too short fine grained pat is rejected`() {
        val result = PatFormatValidator.validateGitHubPat("github_pat_abc")
        assertTrue(result is ValidationResult.FormatError)
        assertEquals(
            FormatErrorReason.PAT_TOO_SHORT,
            (result as ValidationResult.FormatError).reason
        )
    }

    @Test
    fun `valid fine grained pat passes format checks`() {
        val result = PatFormatValidator.validateGitHubPat(validFineGrained)
        assertTrue(result is ValidationResult.Valid)
        assertEquals(
            ProbeStatus.NOT_RUN,
            (result as ValidationResult.Valid).probeStatus
        )
    }

    @Test
    fun `repo id requires owner and name`() {
        assertTrue(PatFormatValidator.validateRepoId("owner/repo") is ValidationResult.Valid)
        assertTrue(PatFormatValidator.validateRepoId("owner") is ValidationResult.FormatError)
        assertTrue(PatFormatValidator.validateRepoId("owner/") is ValidationResult.FormatError)
        assertTrue(PatFormatValidator.validateRepoId("/repo") is ValidationResult.FormatError)
        assertTrue(PatFormatValidator.validateRepoId("a/b/c") is ValidationResult.FormatError)
        assertTrue(PatFormatValidator.validateRepoId(null) is ValidationResult.FormatError)
    }

    @Test
    fun `empty cloudflare token is rejected`() {
        val result = PatFormatValidator.validateCloudflareToken("")
        assertTrue(result is ValidationResult.FormatError)
        assertEquals(
            FormatErrorReason.CLOUDFLARE_TOKEN_EMPTY,
            (result as ValidationResult.FormatError).reason
        )
    }

    @Test
    fun `non-empty cloudflare token passes format checks`() {
        val result = PatFormatValidator.validateCloudflareToken("cf-token-abc-123")
        assertTrue(result is ValidationResult.Valid)
    }
}