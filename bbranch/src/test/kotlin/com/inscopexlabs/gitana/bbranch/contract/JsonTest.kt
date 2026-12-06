package com.inscopexlabs.gitana.bbranch.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The JSON reader and writer carry the digest of the contract, so they have to be exact.
 */
class JsonTest {

    @Test
    fun `an object is written with its keys in sorted order`() {
        val value = jsonObject(
            "b" to "two".toJson(),
            "a" to "one".toJson(),
        )

        assertEquals("""{"a":"one","b":"two"}""", Json.write(value))
    }

    @Test
    fun `a document survives a round trip`() {
        val text = """{"a":[1,2.5,true,null],"b":{"c":"d"},"e":-3}"""

        val parsed = Json.parse(text)

        assertEquals(text, Json.write(parsed))
    }

    @Test
    fun `the escape sequences are read and written again`() {
        val value = Json.parse("""{"a":"line\nquote\"end"}""")

        assertEquals("""{"a":"line\nquote\"end"}""", Json.write(value))
    }

    @Test
    fun `the forward slash is not escaped`() {
        assertEquals("""{"a":"src/main.kt"}""", Json.write(Json.parse("""{"a":"src/main.kt"}""")))
    }

    @Test
    fun `a document that is not valid is refused`() {
        try {
            Json.parse("""{"a":}""")
            fail("The document should have been refused.")
        } catch (failure: JsonParseException) {
            assertTrue(failure.message!!.isNotEmpty())
        }
    }

    @Test
    fun `a document with trailing content is refused`() {
        try {
            Json.parse("""{"a":1} {}""")
            fail("The document should have been refused.")
        } catch (failure: JsonParseException) {
            assertTrue(failure.message!!.isNotEmpty())
        }
    }

    @Test
    fun `the fields of an object are read by name`() {
        val obj = Json.parse("""{"a":"x","b":7,"c":true,"d":[1],"e":{"f":1}}""").asObject()!!

        assertEquals("x", obj.string("a"))
        assertEquals(7L, obj.long("b"))
        assertEquals(true, obj.bool("c"))
        assertEquals(1, obj.array("d")!!.size)
        assertEquals(1L, obj.obj("e")!!.long("f"))
    }
}
