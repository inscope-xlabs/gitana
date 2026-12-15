package com.inscopexlabs.gitana.bbranch.contract

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2.7: the original flow's task model written as a BTC 1.3 `single_branch` document. */
class Btc13MapperTest {

    private val at = Instant.parse("2026-12-15T20:00:00Z")
    private val operator = "github:12345:octo-operator"

    private fun task(): BuildTaskContract {
        val base = ContractFixtures.valid()
        return base.copy(
            task = base.task.copy(taskId = "task-abcdefghij", executionId = "exec-klmnopqrst"),
            repository = base.repository.copy(
                branch = "bbranch/task-abcdefghij",
                baseRevision = "1111111111111111111111111111111111111111",
            ),
        )
    }

    @Test
    fun writtenDocumentPassesTheBtc13SchemaAndRulesAndHasNoPlaceholders() {
        val draft = Btc13Mapper.toBtc13(task(), operator, at)
        val document = draft.document
        assertNotNull(draft.refusals.toString(), document)
        document!!

        val contract = BuildBranchContract.fromBtc13(document)
        assertEquals(emptyList<Any>(), contract.validate())
        assertEquals("single_branch", document.obj("contract")?.string("profile"))
        assertEquals(operator, document.obj("contract")?.string("created_by"))
        assertEquals("1111111111111111111111111111111111111111", document.obj("repository")?.string("base_sha"))
        assertNull(document.obj("repository")?.fields?.get("base_revision"))
        assertNull(document.fields["inputs"])
        assertNull(document.obj("task")?.fields?.get("description"))
    }

    @Test
    fun missingOrBlankOperatorSubjectRefusesAndWritesNothing() {
        for (subject in listOf(null, "", "   ")) {
            val draft = Btc13Mapper.toBtc13(task(), subject, at)
            assertNull(draft.document)
            assertTrue(draft.refusals.isNotEmpty())
        }
    }

    @Test
    fun malformedOperatorSubjectIsRefused() {
        val draft = Btc13Mapper.toBtc13(task(), "not a subject", at)
        assertNull(draft.document)
        assertFalse(draft.refusals.isEmpty())
    }

    @Test
    fun requiredDeniedPathsAreAddedWithoutDroppingDeclaredOnes() {
        val custom = task().let { it.copy(policy = it.policy.copy(deniedPaths = listOf("secrets/"))) }
        val document = Btc13Mapper.toBtc13(custom, operator, at).document!!
        val denied = document.obj("policy")!!.array("denied_paths")!!.map { it.asString() }
        assertTrue("secrets/" in denied)
        Btc13Mapper.REQUIRED_DENIED_PATHS.forEach { assertTrue(it in denied) }
        assertEquals(emptyList<Any>(), BuildBranchContract.fromBtc13(document).validate())
    }

    @Test
    fun blankMediaTypeIsInferredAndEmptyOptionalsAreOmitted() {
        val base = task()
        val sparse = base.copy(
            delivery = base.delivery.copy(
                requiredArtifacts = listOf(
                    Deliverable(path = "src/Notes.md", mediaType = null, required = true),
                ),
            ),
        )
        val document = Btc13Mapper.toBtc13(sparse, operator, at).document!!
        val artifact = document.obj("delivery")!!.array("required_artifacts")!!.first().asObject()!!
        assertEquals("text/markdown", artifact.string("media_type"))
        assertNull(artifact.fields["encoding"])
        assertNull(artifact.fields["validation"])
        assertNull(artifact.fields["max_bytes"])
        assertNull(artifact.fields["description"])
    }

    @Test
    fun writingTwiceGivesTheSameBytesAndDigest() {
        val a = BuildBranchContract.fromBtc13(Btc13Mapper.toBtc13(task(), operator, at).document!!)
        val b = BuildBranchContract.fromBtc13(Btc13Mapper.toBtc13(task(), operator, at).document!!)
        assertEquals(a.contractSha, b.contractSha)
    }
}
