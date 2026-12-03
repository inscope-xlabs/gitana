package com.inscopexlabs.gitana.gitbridge.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretBufferTest {

    @Test
    fun `use exposes the plaintext and wipes afterwards`() {
        val chars = "s3cret-value".toCharArray()
        val buffer = SecretBuffer(chars)
        var seen: CharArray? = null
        val result = buffer.use { seen = it; it.size }
        assertEquals(chars.size, result)
        assertArrayEquals(chars, seen)
        assertTrue(buffer.isWiped)
    }

    @Test
    fun `use wipes even when the block throws`() {
        val buffer = SecretBuffer("s3cret-value".toCharArray())
        try {
            buffer.use { error("boom") }
            throw AssertionError("expected the block's exception")
        } catch (expected: IllegalStateException) {
            assertEquals("boom", expected.message)
        }
        assertTrue(buffer.isWiped)
    }

    @Test
    fun `wipe is idempotent and use after wipe is rejected`() {
        val buffer = SecretBuffer("s3cret-value".toCharArray())
        buffer.wipe()
        buffer.wipe()
        assertTrue(buffer.isWiped)
        try {
            buffer.use { it }
            throw AssertionError("expected use after wipe to fail")
        } catch (expected: IllegalStateException) {
            // Expected: fail closed rather than return stale or empty plaintext.
        }
    }

    @Test
    fun `toString never contains the plaintext`() {
        val secret = "s3cret-value"
        val fresh = SecretBuffer(secret.toCharArray())
        val wiped = SecretBuffer(secret.toCharArray()).also { it.wipe() }
        assertFalse(fresh.toString().contains(secret))
        assertFalse(wiped.toString().contains(secret))
        assertTrue(fresh.toString().contains("wiped=false"))
        assertTrue(wiped.toString().contains("wiped=true"))
    }

    @Test
    fun `constructor copies so caller-side wipes do not reach the buffer`() {
        val chars = "s3cret-value".toCharArray()
        val buffer = SecretBuffer(chars)
        chars.fill('\u0000')
        val seen = buffer.use { it.copyOf() }
        assertArrayEquals("s3cret-value".toCharArray(), seen)
    }

    @Test
    fun `constant time equals matches only identical content`() {
        assertTrue(SecretBuffer.constantTimeEquals("abc".toCharArray(), "abc".toCharArray()))
        assertFalse(SecretBuffer.constantTimeEquals("abc".toCharArray(), "abd".toCharArray()))
        assertFalse(SecretBuffer.constantTimeEquals("abc".toCharArray(), "abcd".toCharArray()))
        assertTrue(SecretBuffer.constantTimeEquals(CharArray(0), CharArray(0)))
    }
}
