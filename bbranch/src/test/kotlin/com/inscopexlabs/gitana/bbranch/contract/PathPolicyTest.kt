package com.inscopexlabs.gitana.bbranch.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The path policy decides at publish time, at the intake and at the check of the changes
 * of an agent, so it has to be exact.
 */
class PathPolicyTest {

    @Test
    fun `a plain path is accepted`() {
        assertNull(PathPolicy.rejectionReason("src/main/kotlin/Hello.kt"))
    }

    @Test
    fun `an absolute path is refused`() {
        val reason = PathPolicy.rejectionReason("/etc/passwd")

        assertNotNull(reason)
        assertTrue(reason!!.contains("absolute"))
    }

    @Test
    fun `a parent traversal is refused`() {
        val reason = PathPolicy.rejectionReason("../../etc/passwd")

        assertNotNull(reason)
        assertTrue(reason!!.contains("parent"))
    }

    @Test
    fun `a path that is not canonical is refused`() {
        assertNotNull(PathPolicy.rejectionReason("src//Hello.kt"))
        assertNotNull(PathPolicy.rejectionReason("src/./Hello.kt"))
    }

    @Test
    fun `an encoded path is refused`() {
        val reason = PathPolicy.rejectionReason("src/%2e%2e/Hello.kt")

        assertNotNull(reason)
        assertTrue(reason!!.contains("encoded"))
    }

    @Test
    fun `a drive letter is refused`() {
        val reason = PathPolicy.rejectionReason("C:/Windows/system.ini")

        assertNotNull(reason)
        assertTrue(reason!!.contains("drive letter"))
    }

    @Test
    fun `a control character is refused`() {
        assertNotNull(PathPolicy.rejectionReason("src/Hel\u0000lo.kt"))
    }

    @Test
    fun `a path that is not in the normalised unicode form is refused`() {
        val decomposed = "src/cafe\u0301.kt"

        val reason = PathPolicy.rejectionReason(decomposed)

        assertNotNull(reason)
        assertTrue(reason!!.contains("normalised"))
    }

    @Test
    fun `a directory is only accepted when it is asked for`() {
        assertNotNull(PathPolicy.rejectionReason("src/"))
        assertNull(PathPolicy.rejectionReason("src/", allowDirectory = true))
    }

    @Test
    fun `the separator is normalised`() {
        assertEquals("src/main.kt", PathPolicy.canonical("src\\main.kt"))
    }

    @Test
    fun `the duplicate key ignores the case`() {
        assertEquals(PathPolicy.duplicateKey("src/Main.kt"), PathPolicy.duplicateKey("src/main.kt"))
    }

    @Test
    fun `a path inside an approved root is accepted`() {
        assertTrue(PathPolicy.isWithinApproved("src/main.kt", listOf("src/")))
        assertFalse(PathPolicy.isWithinApproved("docs/main.md", listOf("src/")))
    }

    @Test
    fun `an approved path without a separator is the one exact file`() {
        assertTrue(PathPolicy.isWithinApproved("src/main.kt", listOf("src/main.kt")))
        assertFalse(PathPolicy.isWithinApproved("src/other.kt", listOf("src/main.kt")))
        assertFalse(PathPolicy.isWithinApproved("src/main.kt.bak", listOf("src/main.kt")))
    }

    @Test
    fun `a denied path refuses everything below it`() {
        assertTrue(PathPolicy.isDenied(".github/workflows/ci.yml", listOf(".github/workflows/")))
        assertTrue(PathPolicy.isDenied("src/.git/config", listOf(".git/")))
        assertFalse(PathPolicy.isDenied("src/main.kt", listOf(".git/")))
    }

    @Test
    fun `a symlink and a submodule are recognised`() {
        assertTrue(PathPolicy.isSymlink("120000"))
        assertTrue(PathPolicy.isSubmodule("160000"))
        assertFalse(PathPolicy.isSymlink("100644"))
    }
}
