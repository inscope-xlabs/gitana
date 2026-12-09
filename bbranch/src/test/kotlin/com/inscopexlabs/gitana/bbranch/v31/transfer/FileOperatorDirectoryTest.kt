package com.inscopexlabs.gitana.bbranch.v31.transfer

import kotlinx.coroutines.test.runTest
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Tests of the directory of the operators, as it is held in the private storage.
 */
class FileOperatorDirectoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val subject = "github:9876543:octocat"

    @Test
    fun `a directory that was never written grants nothing`() = runTest {
        val directory = FileOperatorDirectory(folder.newFile("operators.json"))

        assertFalse(directory.maySignOff(subject))
        assertFalse(directory.mayResolve(subject))
        assertEquals(emptySet<OperatorRole>(), directory.rolesOf(subject))
    }

    @Test
    fun `a granted role is persisted and read back by another instance`() = runTest {
        val file = File(folder.root, "operators.json")
        val directory = FileOperatorDirectory(file)

        directory.grant(subject, OperatorRole.SIGNER)
        directory.grant(subject, OperatorRole.RESOLVER)

        val reopened = FileOperatorDirectory(file)
        assertTrue(reopened.maySignOff(subject))
        assertTrue(reopened.mayResolve(subject))
        assertEquals(setOf(OperatorRole.SIGNER, OperatorRole.RESOLVER), reopened.rolesOf(subject))
    }

    @Test
    fun `a subject that nobody holds a role for grants nothing`() = runTest {
        val file = File(folder.root, "operators.json")
        val directory = FileOperatorDirectory(file)
        directory.grant(subject, OperatorRole.SIGNER)

        assertFalse(directory.maySignOff("github:1:somebody-else"))
    }

    @Test
    fun `a directory that cannot be read is a failure and not an empty directory`() = runTest {
        val file = File(folder.root, "operators.json")
        file.writeText("{ this is not json")
        val directory = FileOperatorDirectory(file)

        val failure = runCatching { directory.rolesOf(subject) }.exceptionOrNull()

        assertTrue(failure != null)
    }
}