package com.inscopexlabs.gitana.bbranch.v31.delivery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class StructuralAcceptanceRunnerTest {

    private val runner = StructuralAcceptanceRunner { Instant.parse("2026-12-09T10:00:00Z") }

    private fun tree(vararg paths: String) = paths.associateWith { "x".toByteArray() }

    @Test
    fun `a plain tree passes and the digest is the digest of the tree`() {
        val tree = tree("src/A.kt", "README.md")
        val report = runner.evaluate(tree, "c".repeat(40))
        assertTrue(report.summary, report.passed)
        assertEquals(AcceptanceCheckReport.treeDigestOf(tree), report.targetTreeDigest)
    }

    @Test
    fun `it never claims that an invariant was verified`() {
        val report = runner.evaluate(tree("src/A.kt"), "c".repeat(40))
        assertTrue(report.verifiedInvariantIds.isEmpty())
        assertTrue(report.summary.contains("CI"))
    }

    @Test
    fun `the build branch namespace fails`() {
        assertFalse(runner.evaluate(tree(".build-branch/dossier/x"), "c".repeat(40)).passed)
    }

    @Test
    fun `a path that escapes or reaches into git fails`() {
        assertFalse(runner.evaluate(tree("a/../b"), "c".repeat(40)).passed)
        assertFalse(runner.evaluate(tree("/abs"), "c".repeat(40)).passed)
        assertFalse(runner.evaluate(tree(".git/config"), "c".repeat(40)).passed)
        assertFalse(runner.evaluate(tree("a\\b"), "c".repeat(40)).passed)
    }
}
