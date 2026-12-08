package com.inscopexlabs.gitana.bbranch.v31

import com.inscopexlabs.gitana.bbranch.v31.freeze.SecretPreflight
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the pre-flight secret scanner.
 */
class SecretPreflightTest {

    @Test
    fun `a GitHub token is found`() {
        val findings = SecretPreflight.scanText("token ghp_012345678901234567890123456789012345")
        assertTrue(findings.isNotEmpty())
    }

    @Test
    fun `a fine grained GitHub token is found`() {
        // A shape that matches the pattern, not a real credential: a real one never
        // belongs in a repository, and the push protection of the provider would say so.
        val findings = SecretPreflight.scanText(
            "github_pat_" + "A".repeat(24) + "B".repeat(24),
        )
        assertTrue(findings.isNotEmpty())
    }

    @Test
    fun `an Amazon key is found`() {
        val findings = SecretPreflight.scanText("AKIAIOSFODNN7EXAMPLE")
        assertTrue(findings.isNotEmpty())
    }

    @Test
    fun `a private key is found`() {
        val findings = SecretPreflight.scanText("-----BEGIN RSA PRIVATE KEY-----")
        assertTrue(findings.isNotEmpty())
    }

    @Test
    fun `an assigned credential is found`() {
        val findings = SecretPreflight.scanText("api_key = 8f2Kd91LmZ0aQz7Yp3Xr6Tn4Bv5Cs9W")
        assertTrue(findings.isNotEmpty())
    }

    @Test
    fun `ordinary text is not flagged`() {
        val findings = SecretPreflight.scanText(
            "The task repairs the gate of the v3.1 model.\n" +
                "The agent may not merge and may not change the policy.\n",
        )
        assertTrue(findings.isEmpty())
    }

    @Test
    fun `the entropy of a credential is higher than the entropy of a word`() {
        assertTrue(SecretPreflight.shannonEntropy("8f2Kd91LmZ0aQz7Yp3Xr6Tn4Bv5Cs9W") >
            SecretPreflight.shannonEntropy("password"))
    }
}
