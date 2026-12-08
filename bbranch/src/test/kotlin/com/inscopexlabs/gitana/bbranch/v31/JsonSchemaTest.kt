package com.inscopexlabs.gitana.bbranch.v31

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.v31.schema.CompiledSchema
import com.inscopexlabs.gitana.bbranch.v31.schema.V31Schemas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the JSON Schema validator of the normative schemas.
 */
class JsonSchemaTest {

    @Test
    fun `the four normative schemas are packaged with the module`() {
        assertTrue(V31Schemas.load(V31Schemas.BTC_12) != null)
        assertTrue(V31Schemas.load(V31Schemas.CONTEXT_MANIFEST) != null)
        assertTrue(V31Schemas.load(V31Schemas.EXIT_REPORT) != null)
        assertTrue(V31Schemas.load(V31Schemas.TASK_BASELINE) != null)
    }

    @Test
    fun `the contract of the fixture satisfies the normative schema`() {
        val schema = V31Schemas.load(V31Schemas.BTC_12)
        val violations = schema.validate(V31Fixture.contract().document)
        assertEquals(emptyList<String>(), violations.map { violation -> violation.toString() })
    }

    @Test
    fun `the manifest of the fixture satisfies the normative schema`() {
        val schema = V31Schemas.load(V31Schemas.CONTEXT_MANIFEST)
        val violations = schema.validate(V31Fixture.manifest().document)
        assertEquals(emptyList<String>(), violations.map { violation -> violation.toString() })
    }

    @Test
    fun `a keyword that the validator does not implement is a violation`() {
        val schema = CompiledSchema.compile(
            """{"type":"object","patternProperties":{"^a":{"type":"string"}}}""",
        )
        val violations = schema.validate(Json.parse("""{"a":"b"}"""))
        assertTrue(violations.isNotEmpty())
    }

    @Test
    fun `a required field that is missing is a violation`() {
        val schema = CompiledSchema.compile("""{"type":"object","required":["a"]}""")
        val violations = schema.validate(Json.parse("""{"b":1}"""))
        assertEquals(1, violations.size)
    }

    @Test
    fun `an unknown field is a violation`() {
        val schema = CompiledSchema.compile("""{"type":"object","additionalProperties":false}""")
        val violations = schema.validate(Json.parse("""{"b":1}"""))
        assertEquals(1, violations.size)
    }

    @Test
    fun `a reference into the definitions of the schema is resolved`() {
        val schema = CompiledSchema.compile(
            "{\"type\":\"object\",\"properties\":{\"a\":{\"\$ref\":\"#/\$defs/name\"}},\"\$defs\":{\"name\":{\"type\":\"string\"}}}",
        )
        assertEquals(emptyList<String>(), schema.validate(Json.parse("""{"a":"x"}""")).map { it.toString() })
        assertEquals(1, schema.validate(Json.parse("""{"a":1}""")).size)
    }
}
