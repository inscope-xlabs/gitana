package com.inscopexlabs.gitana.bbranch.v31

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.yaml.StrictYaml
import com.inscopexlabs.gitana.bbranch.v31.yaml.StrictYamlException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the safe YAML profile of the dossier documents.
 */
class StrictYamlTest {

    private fun refused(text: String): Boolean = try {
        StrictYaml.parseStrict(text)
        false
    } catch (expected: StrictYamlException) {
        true
    }

    @Test
    fun `a mapping is read`() {
        val value = StrictYaml.parse("a: 1\nb: two\n") as JsonValue.Obj
        assertEquals("1", (value.fields["a"] as JsonValue.Num).literal)
        assertEquals("two", value.string("b"))
    }

    @Test
    fun `a sequence is read`() {
        val value = StrictYaml.parse("- one\n- two\n") as JsonValue.Arr
        assertEquals(2, value.items.size)
        assertEquals("one", value.items[0].asString())
    }

    @Test
    fun `a flow collection is read`() {
        val value = StrictYaml.parse("a: [1, 2]\nb: {c: three}\n") as JsonValue.Obj
        assertEquals(2, (value.fields["a"] as JsonValue.Arr).items.size)
        assertEquals("three", (value.fields["b"] as JsonValue.Obj).string("c"))
    }

    @Test
    fun `a nested block is read`() {
        val value = StrictYaml.parse("a:\n  b:\n    c: deep\n") as JsonValue.Obj
        val b = (value.fields["a"] as JsonValue.Obj)
        val c = (b.fields["b"] as JsonValue.Obj)
        assertEquals("deep", c.string("c"))
    }

    @Test
    fun `a duplicate key is refused`() {
        assertTrue(refused("a: 1\na: 2\n"))
    }

    @Test
    fun `an anchor is refused`() {
        assertTrue(refused("a: &anchor 1\n"))
    }

    @Test
    fun `an alias is refused`() {
        assertTrue(refused("a: *anchor\n"))
    }

    @Test
    fun `a tag is refused`() {
        assertTrue(refused("a: !!str 1\n"))
    }

    @Test
    fun `a merge key is refused`() {
        assertTrue(refused("a: 1\n<<: b\n"))
    }

    @Test
    fun `a second document is refused`() {
        assertTrue(refused("a: 1\n---\nb: 2\n"))
    }

    @Test
    fun `an explicit null is refused`() {
        assertTrue(refused("a:\n"))
    }

    @Test
    fun `a literal scalar is refused`() {
        assertTrue(refused("a: |\n  text\n"))
    }

    @Test
    fun `the words yes and no stay strings`() {
        val value = StrictYaml.parse("a: yes\nb: no\nc: on\n") as JsonValue.Obj
        assertEquals("yes", value.string("a"))
        assertEquals("no", value.string("b"))
        assertEquals("on", value.string("c"))
    }

    @Test
    fun `a sexagesimal stays a string`() {
        val value = StrictYaml.parse("a: 12:30\n") as JsonValue.Obj
        assertEquals("12:30", value.string("a"))
    }

    @Test
    fun `the words true and false are booleans`() {
        val value = StrictYaml.parse("a: true\nb: false\n") as JsonValue.Obj
        assertEquals(true, (value.fields["a"] as JsonValue.Bool).value)
        assertEquals(false, (value.fields["b"] as JsonValue.Bool).value)
    }

    @Test
    fun `a comment is ignored`() {
        val value = StrictYaml.parse("# a comment\na: 1 # another comment\n") as JsonValue.Obj
        assertEquals("1", (value.fields["a"] as JsonValue.Num).literal)
    }

    @Test
    fun `a byte order mark is refused`() {
        assertTrue(refused("\uFEFFa: 1\n"))
    }
}
