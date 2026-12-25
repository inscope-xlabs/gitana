package com.inscopexlabs.gitana.task.contract.messaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageValidatorTest {

    @Test
    fun acceptsNoteAskAndDecide() {
        val json = """
            {"v":1,"messages":[
              {"ref":"n1","code":"NOTE","severity":"info","text":"Done."},
              {"ref":"q1","code":"ASK","text":"Title?"},
              {"ref":"d1","code":"DECIDE","choices":["Yes","No"],"text":"Go?"}
            ]}
        """.trimIndent()
        val r = MessageValidator.parseAndValidate(json)
        assertTrue(r is ValidationResult.Ok)
        val msgs = (r as ValidationResult.Ok).request.messages
        assertEquals(3, msgs.size)
        assertEquals(MessageCode.NOTE, msgs[0].code)
        assertEquals(MessageCode.ASK, msgs[1].code)
        assertEquals(MessageCode.DECIDE, msgs[2].code)
    }

    @Test
    fun rejectsMissingVersion() {
        val r = MessageValidator.parseAndValidate("""{"messages":[{"ref":"n1","code":"NOTE","severity":"info","text":"x"}]}""")
        assertTrue(r is ValidationResult.Fail)
    }

    @Test
    fun rejectsNoteWithoutSeverity() {
        val r = MessageValidator.parseAndValidate(
            """{"v":1,"messages":[{"ref":"n1","code":"NOTE","text":"x"}]}""",
        )
        assertTrue(r is ValidationResult.Fail)
        assertEquals("n1", (r as ValidationResult.Fail).error.ref)
    }

    @Test
    fun rejectsDecideWithOneChoice() {
        val r = MessageValidator.parseAndValidate(
            """{"v":1,"messages":[{"ref":"d1","code":"DECIDE","choices":["Yes"],"text":"Go?"}]}""",
        )
        assertTrue(r is ValidationResult.Fail)
        assertTrue((r as ValidationResult.Fail).error.message.contains("choices"))
    }

    @Test
    fun rejectsRepeatedRefInBatch() {
        val r = MessageValidator.parseAndValidate(
            """{"v":1,"messages":[
              {"ref":"x1","code":"ASK","text":"One"},
              {"ref":"x1","code":"ASK","text":"Two"}
            ]}""",
        )
        assertTrue(r is ValidationResult.Fail)
    }

    @Test
    fun rejectsUnknownField() {
        val r = MessageValidator.parseAndValidate(
            """{"v":1,"messages":[{"ref":"n1","code":"NOTE","severity":"info","text":"x","extra":1}]}""",
        )
        assertTrue(r is ValidationResult.Fail)
    }

    @Test
    fun rejectsBadRef() {
        val r = MessageValidator.parseAndValidate(
            """{"v":1,"messages":[{"ref":"has-dash","code":"ASK","text":"x"}]}""",
        )
        assertTrue(r is ValidationResult.Fail)
    }

    @Test
    fun rejectsEmptyBatch() {
        val r = MessageValidator.parseAndValidate("""{"v":1,"messages":[]}""")
        assertTrue(r is ValidationResult.Fail)
    }

    @Test
    fun rejectsTooManyInBatch() {
        val r = MessageValidator.parseAndValidate(
            """{"v":1,"messages":[
              {"ref":"a","code":"ASK","text":"1"},
              {"ref":"b","code":"ASK","text":"2"},
              {"ref":"c","code":"ASK","text":"3"},
              {"ref":"d","code":"ASK","text":"4"}
            ]}""",
        )
        assertTrue(r is ValidationResult.Fail)
    }

    @Test
    fun rejectsRepeatedJsonKeys() {
        val r = MessageValidator.parseAndValidate(
            """{"v":1,"v":1,"messages":[{"ref":"n1","code":"NOTE","severity":"info","text":"x"}]}""",
        )
        assertTrue(r is ValidationResult.Fail)
    }
}
