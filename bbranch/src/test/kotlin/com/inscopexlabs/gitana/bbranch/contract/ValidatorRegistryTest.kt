package com.inscopexlabs.gitana.bbranch.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The validators decide whether a delivered file is accepted, so their verdicts have to be
 * right.
 */
class ValidatorRegistryTest {

    private val registry = ValidatorRegistry.builtIn()

    @Test
    fun `the registry knows the validators of the plan`() {
        assertEquals(
            listOf(
                "brackets-balanced",
                "json-parse",
                "markdown-basic",
                "non-empty",
                "png-signature",
                "utf8-valid",
                "yaml-parse",
            ),
            registry.knownIds(),
        )
    }

    @Test
    fun `a validator that is not known is not found`() {
        assertEquals(null, registry.find("kotlin-parse"))
    }

    @Test
    fun `the utf8 validator accepts text and refuses broken bytes`() {
        val validator = registry.find("utf8-valid")!!

        assertTrue(validator.validate("hello".toByteArray()).passed)
        assertFalse(validator.validate(byteArrayOf(0xC3.toByte(), 0x28)).passed)
    }

    @Test
    fun `the empty validator refuses an empty file`() {
        val validator = registry.find("non-empty")!!

        assertFalse(validator.validate(ByteArray(0)).passed)
        assertTrue(validator.validate("x".toByteArray()).passed)
    }

    @Test
    fun `the json validator accepts a document and refuses broken text`() {
        val validator = registry.find("json-parse")!!

        assertTrue(validator.validate("""{"a":1}""".toByteArray()).passed)
        assertFalse(validator.validate("""{"a":}""".toByteArray()).passed)
    }

    @Test
    fun `the yaml validator refuses a tab and accepts a key`() {
        val validator = registry.find("yaml-parse")!!

        assertTrue(validator.validate("name: hello\n".toByteArray()).passed)
        assertFalse(validator.validate("name:\thello\n".toByteArray()).passed)
    }

    @Test
    fun `the markdown validator refuses an empty document`() {
        val validator = registry.find("markdown-basic")!!

        assertTrue(validator.validate("# Title\n".toByteArray()).passed)
        assertFalse(validator.validate("   \n".toByteArray()).passed)
    }

    @Test
    fun `the png validator checks the signature`() {
        val validator = registry.find("png-signature")!!
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        assertTrue(validator.validate(signature).passed)
        assertFalse(validator.validate("not a png".toByteArray()).passed)
    }

    @Test
    fun `the bracket validator ignores the brackets of a string`() {
        val validator = registry.find("brackets-balanced")!!

        assertTrue(validator.validate("fun main() { println(\"x\") }".toByteArray()).passed)
        assertFalse(validator.validate("fun main() { ".toByteArray()).passed)
        assertFalse(validator.validate("fun main() )".toByteArray()).passed)
    }

    @Test
    fun `the bracket validator names the line of the problem`() {
        val validator = registry.find("brackets-balanced")!!

        val outcome = validator.validate("fun main() {\n  val x = 1\n".toByteArray())

        assertFalse(outcome.passed)
        assertNotNull(outcome.line)
    }
}
