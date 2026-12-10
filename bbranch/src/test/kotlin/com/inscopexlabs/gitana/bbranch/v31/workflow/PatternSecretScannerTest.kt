package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.v31.delivery.SecretScanStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PatternSecretScannerTest {

    private val scanner = PatternSecretScanner(maxFileBytes = 1024)

    private fun files(text: String) = mapOf("a.txt" to text.toByteArray(Charsets.UTF_8))

    @Test
    fun `plain code is clean`() {
        assertEquals(SecretScanStatus.CLEAN, scanner.scan(files("class Gate2 { val x = 1 }")))
    }

    @Test
    fun `a github token is a finding`() {
        val token = "ghp_" + "a".repeat(36)
        assertEquals(SecretScanStatus.FINDINGS, scanner.scan(files("token = $token")))
    }

    @Test
    fun `an aws key id is a finding`() {
        assertEquals(SecretScanStatus.FINDINGS, scanner.scan(files("id AKIA" + "ABCDEFGHIJKLMNOP")))
    }

    @Test
    fun `a private key block is a finding`() {
        assertEquals(SecretScanStatus.FINDINGS, scanner.scan(files("-----BEGIN RSA PRIVATE KEY-----\nxx")))
    }

    @Test
    fun `a quoted credential assignment is a finding`() {
        assertEquals(SecretScanStatus.FINDINGS, scanner.scan(files("api_key = \"" + "Ab1".repeat(10) + "\"")))
    }

    @Test
    fun `a short password value is not a finding`() {
        assertEquals(SecretScanStatus.CLEAN, scanner.scan(files("password = \"short\"")))
    }

    @Test
    fun `a file that is too large is indeterminate and never clean`() {
        val big = mapOf("big.bin" to ByteArray(2048))
        assertEquals(SecretScanStatus.INDETERMINATE, scanner.scan(big))
    }

    @Test
    fun `a finding names the file and the rule and never the secret`() {
        val token = "ghp_" + "b".repeat(36)
        val found = scanner.findings(files("x $token"))
        assertEquals(1, found.size)
        assertEquals("a.txt", found.single().path)
        assertFalse(found.single().toString().contains(token))
    }

    @Test
    fun `no files is clean`() {
        assertEquals(SecretScanStatus.CLEAN, scanner.scan(emptyMap()))
    }
}
