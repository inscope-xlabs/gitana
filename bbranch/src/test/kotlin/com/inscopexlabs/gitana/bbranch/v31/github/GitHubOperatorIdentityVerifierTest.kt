package com.inscopexlabs.gitana.bbranch.v31.github

import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests of the verifier of the identity of an operator, as the provider proves it.
 */
class GitHubOperatorIdentityVerifierTest {

    private val fake = FakeGitHubPort()
    private val verifier = GitHubOperatorIdentityVerifier(
        gitHub = fake,
        clock = { "2026-12-09T10:00:00Z" },
    )

    @Test
    fun `the identity comes from the provider and carries the login and the identifier`() = runTest {
        fake.authenticatedUser = "octocat"
        fake.authenticatedUserId = "9876543"

        val identity = verifier.verify("a-token").getOrThrow()

        assertEquals("github:9876543:octocat", identity.subject)
        assertEquals(OperatorIdentity.GITHUB, identity.provider)
        assertEquals("2026-12-09T10:00:00Z", identity.authenticatedAt)
        assertTrue(identity.verified)
    }

    @Test
    fun `a credential that is not there is refused`() = runTest {
        val failure = verifier.verify("   ")

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("no credential"))
    }

    @Test
    fun `a credential that the provider refuses is refused`() = runTest {
        fake.userFailure = IllegalStateException("The provider answered with the status 401.")

        val failure = verifier.verify("a-token")

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("does not resolve to an identity"))
    }

    @Test
    fun `a provider that names nobody is refused`() = runTest {
        fake.authenticatedUser = ""

        val failure = verifier.verify("a-token")

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("did not name the operator"))
    }

    @Test
    fun `a provider that names no identifier is refused`() = runTest {
        fake.authenticatedUserId = ""

        val failure = verifier.verify("a-token")

        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()!!.message!!.contains("did not name the operator"))
    }
}