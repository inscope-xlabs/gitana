package com.inscopexlabs.gitana.task.contract.messaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageBlockTest {

    private val json =
        """{"v":1,"messages":[{"ref":"d1","code":"DECIDE","choices":["Yes","No"],"text":"Go?"}]}"""
    private val block = MessageBlock.beginLine("task-1") + "\n" + json + "\n" + MessageBlock.END_LINE

    @Test
    fun parsesABlockInsideAFencedChatAnswer() {
        val answer = "I need a decision.\n```\n" + MessageBlock.beginLine("task-1") +
            "\n```json\n" + json + "\n```\n" + MessageBlock.END_LINE + "\n```"
        val parsed = MessageBlock.parse(answer) as MessageBlock.Parsed.Ok
        assertEquals("task-1", parsed.taskId)
        assertEquals("d1", parsed.request.messages.single().ref)
    }

    @Test
    fun rejectsAMissingEndAndBadJson() {
        val noEnd = MessageBlock.parse(MessageBlock.beginLine("task-1") + "\n" + json)
        assertTrue(noEnd is MessageBlock.Parsed.Fail)
        val bad = MessageBlock.parse(
            MessageBlock.beginLine("task-1") + "\n{}\n" + MessageBlock.END_LINE,
        ) as MessageBlock.Parsed.Fail
        assertEquals("task-1", bad.taskId)
    }

    @Test
    fun deliveriesAndDiffsThatQuoteABlockAreNotBlocks() {
        assertFalse(MessageBlock.isMessageBlock("--- BEGIN GITANA DELIVERY v1 ---\n$block"))
        assertFalse(MessageBlock.isMessageBlock("diff --git a/x b/x\n$block"))
        assertFalse(MessageBlock.isMessageBlock("plain text"))
    }

    @Test
    fun replyBlockEscapesTheAnswer() {
        val out = MessageBlock.replies(
            "task-1",
            listOf(MessageReply("q1", MessageStatus.ANSWERED, "say \"hi\"\nnow")),
        )
        assertTrue(out, out.startsWith("--- BEGIN GITANA REPLIES v1 task-1 ---\n"))
        assertTrue(out, """"answer":"say \"hi\"\nnow"""" in out)
    }
}
