package com.inscopexlabs.gitana.rorg.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalRepoIdTest {

    @Test
    fun `parses and lowercases owner slash repo`() {
        val id = CanonicalRepoId.parse("InscopeXlabs/Gitana")
        assertNotNull(id)
        assertEquals("inscopexlabs", id!!.owner)
        assertEquals("gitana", id.repo)
        assertEquals("inscopexlabs/gitana", id.slug)
        assertEquals("github:inscopexlabs/gitana", id.value)
    }

    @Test
    fun `parses canonical github prefix`() {
        val id = CanonicalRepoId.parse("  GitHub:Owner/Repo-1.2_test  ")
        assertNotNull(id)
        assertEquals("github:owner/repo-1.2_test", id!!.value)
        assertTrue(id.matches("OWNER/REPO-1.2_TEST"))
        assertFalse(id.matches("other/repo-1.2_test"))
    }

    @Test
    fun `rejects unsafe or malformed identifiers`() {
        val invalid = listOf(
            null,
            "",
            "   ",
            "owner",
            "owner/",
            "/repo",
            "a/b/c",
            "gitlab:owner/repo",
            "../repo",
            "owner/..",
            "owner/repo?foo=bar",
            "owner/repo#frag",
            "owner/repo%20name",
            "owner/repo\\evil",
            "owner/repo with space",
            "owner/repo\n",
        )
        invalid.forEach { raw ->
            assertNull("Expected null for '$raw'", CanonicalRepoId.parse(raw))
        }
    }
}
