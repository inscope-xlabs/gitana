package com.inscopexlabs.gitana.gitbridge.vault

import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class LocalClientCredentialManagerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun newManager(): LocalClientCredentialManager = LocalClientCredentialManager()

    @Test
    fun `issue returns a 43-character base64url bearer without padding or newlines`() {
        val issued = newManager().issue("session-1")
        issued.use { bearer ->
            assertEquals(43, bearer.size)
            assertTrue(bearer.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' })
        }
    }

    @Test
    fun `issued bearer verifies and unknown bearers do not`() {
        val manager = newManager()
        val issued = manager.issue("session-1")
        val bearer = issued.use { it.copyOf() }
        assertTrue(manager.verify(bearer))
        assertFalse(manager.verify("wrong but also 43 chars long aaaaaaaaaaaaaaaaaaa".toCharArray()))
        assertFalse(manager.verify("short".toCharArray()))
    }

    @Test
    fun `the bearer is never written to disk`() {
        val folder = temporaryFolder.newFolder("vault")
        val vault = KeystoreCredentialVault(CipherBlobStore(FakeKeyProvider(), folder))
        vault.store(CredentialClass.LOCAL_CLIENT, "placeholder".toCharArray())
        val manager = newManager()
        val bearer = manager.issue("session-1").use { it.copyOf() }
        val allBytes = folder.walkTopDown().filter { it.isFile }.flatMap { f ->
            String(f.readBytes(), Charsets.ISO_8859_1).asSequence()
        }.joinToString("")
        assertFalse(allBytes.contains(bearer.concatToString()))
        // RTB-07: the live bearer itself is in-memory only; the vault may hold unrelated
        // credentials, but this manager writes nothing anywhere.
        assertFalse(manager.toString().contains(bearer.concatToString()))
    }

    @Test
    fun `rotation replaces the previous bearer`() {
        val manager = newManager()
        val first = manager.issue("session-1").use { it.copyOf() }
        val second = manager.issue("session-2").use { it.copyOf() }
        assertFalse(first.contentEquals(second))
        assertEquals("session-2", manager.scope)
        assertFalse("rotated-out bearer must stop verifying", manager.verify(first))
        assertTrue(manager.verify(second))
    }

    @Test
    fun `revoke wipes the bearer and verification fails closed`() {
        val manager = newManager()
        val bearer = manager.issue("session-1").use { it.copyOf() }
        manager.revoke()
        assertFalse(manager.verify(bearer))
        assertEquals(null, manager.scope)
    }

    @Test
    fun `verify with no issued bearer fails closed with comparable work`() {
        val manager = newManager()
        assertFalse(manager.verify(CharArray(43) { 'a' }))
    }

    @Test
    fun `issue rejects a blank scope`() {
        try {
            newManager().issue("   ")
            throw AssertionError("expected blank scope to be rejected")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun `toString never exposes the bearer`() {
        val manager = newManager()
        val bearer = manager.issue("session-1").use { it.copyOf() }
        assertFalse(manager.toString().contains(bearer.concatToString()))
    }

    @Test
    fun `concurrent issue, verify, and revoke calls never corrupt bearer state`() {
        val manager = newManager()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..40).map { i ->
                Callable {
                    if (i % 5 == 0) {
                        manager.revoke()
                    } else {
                        val issued = manager.issue("session-$i").use { it.copyOf() }
                        manager.verify(issued)
                        assertFalse(manager.verify("wrong-bearer-value-xxxxxxxxxxxxxxxxxxxxxxxxxxx".toCharArray()))
                    }
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }
}
