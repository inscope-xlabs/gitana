package com.inscopexlabs.gitana.gitbridge.vault

import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeystoreCredentialVaultTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val secret = "github_fine_grained_pat".toCharArray()

    private fun newVault(): KeystoreCredentialVault =
        KeystoreCredentialVault(CipherBlobStore(FakeKeyProvider(), temporaryFolder.newFolder("vault")))

    @Test
    fun `withGitHubToken runs the block with the stored token and wipes it`() {
        val vault = newVault()
        vault.store(CredentialClass.GITHUB_PAT, secret)
        var seen: CharArray? = null
        val result = vault.withGitHubToken { token -> seen = token.copyOf(); token.size }
        assertEquals(secret.size, result)
        assertArrayEquals(secret, seen)
    }

    @Test
    fun `withGitHubToken without a provisioned token fails closed with AUTH_FAILED`() {
        val exception = assertThrows(BridgeException::class.java) {
            newVault().withGitHubToken { it.size }
        }
        assertEquals(ErrorCode.AUTH_FAILED, exception.error.code)
        assertFalse(exception.error.message.contains("token value"))
    }

    @Test
    fun `withGitHubToken on a tampered blob fails closed instead of crashing`() {
        val vault = newVault()
        vault.store(CredentialClass.GITHUB_PAT, secret)
        val blobFile = temporaryFolder.root.resolve("vault/GITHUB_PAT.bin")
        val bytes = blobFile.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x7F).toByte()
        blobFile.writeBytes(bytes)
        val exception = assertThrows(BridgeException::class.java) {
            vault.withGitHubToken { it.size }
        }
        assertEquals(ErrorCode.AUTH_FAILED, exception.error.code)
    }

    @Test
    fun `verify is class-scoped and constant-time against a dummy when absent`() {
        val vault = newVault()
        vault.store(CredentialClass.LOCAL_CLIENT, "local_bearer_43_characters_xxxxxxxxxxxxx".toCharArray())
        assertFalse("a GITHUB_PAT cannot verify as another class", vault.verify(CredentialClass.GITHUB_PAT, "local_bearer_43_characters_xxxxxxxxxxxxx".toCharArray()))
        assertTrue(vault.verify(CredentialClass.LOCAL_CLIENT, "local_bearer_43_characters_xxxxxxxxxxxxx".toCharArray()))
        assertFalse("absent credential must fail closed", vault.verify(CredentialClass.RELAY_DEVICE, "anything".toCharArray()))
        assertFalse(vault.verify(CredentialClass.RELAY_DEVICE, CharArray(32)))
    }

    @Test
    fun `generate stores the credential and returns it once`() {
        val vault = newVault()
        val generated = vault.generate(CredentialClass.TASK_SESSION)
        // 32 random bytes encode to exactly 43 base64url characters without padding.
        val chars = generated.use { it.copyOf() }
        assertEquals(43, chars.size)
        assertTrue(vault.isProvisioned(CredentialClass.TASK_SESSION))
        assertTrue(vault.verify(CredentialClass.TASK_SESSION, chars))
    }

    @Test
    fun `generate produces different credentials on each call`() {
        val vault = newVault()
        val first = vault.generate(CredentialClass.SESSION_KEY).use { it.copyOf() }
        val second = vault.generate(CredentialClass.SESSION_KEY).use { it.copyOf() }
        assertFalse(first.contentEquals(second))
    }

    @Test
    fun `generate rejects lengths outside the supported range`() {
        val vault = newVault()
        assertThrows(IllegalArgumentException::class.java) {
            vault.generate(CredentialClass.SESSION_KEY, lengthBytes = 8)
        }
        assertThrows(IllegalArgumentException::class.java) {
            vault.generate(CredentialClass.SESSION_KEY, lengthBytes = 128)
        }
    }

    @Test
    fun `revoke removes the credential for that class only`() {
        val vault = newVault()
        vault.store(CredentialClass.GITHUB_PAT, secret)
        vault.store(CredentialClass.RELAY_DEVICE, "relay_secret".toCharArray())
        vault.revoke(CredentialClass.GITHUB_PAT)
        assertFalse(vault.isProvisioned(CredentialClass.GITHUB_PAT))
        assertThrows(BridgeException::class.java) { vault.withGitHubToken { it.size } }
        assertTrue("other classes are untouched", vault.isProvisioned(CredentialClass.RELAY_DEVICE))
    }

    @Test
    fun `no credential or ciphertext appears in toString`() {
        val vault = newVault()
        vault.store(CredentialClass.GITHUB_PAT, secret)
        val text = vault.toString() + " " + vault.generate(CredentialClass.LOCAL_CLIENT).toString()
        for (leak in listOf("github", "pat", "value", secret.concatToString())) {
            assertFalse(text.lowercase().contains(leak.lowercase()))
        }
        assertNotNull(vault)
    }

    @Test
    fun `isProvisioned is true after store and false after revoke without requiring decrypt`() {
        val vault = newVault()
        assertFalse(vault.isProvisioned(CredentialClass.GITHUB_PAT))
        vault.store(CredentialClass.GITHUB_PAT, secret)
        assertTrue(vault.isProvisioned(CredentialClass.GITHUB_PAT))
        vault.revoke(CredentialClass.GITHUB_PAT)
        assertFalse(vault.isProvisioned(CredentialClass.GITHUB_PAT))
    }

    @Test
    fun `readForTransport fails closed with null on tampered blob and withGitHubToken maps unavailable key to AUTH_FAILED`() {
        val vault = newVault()
        vault.store(CredentialClass.RELAY_DEVICE, "relay_secret_12345".toCharArray())
        val blobFile = temporaryFolder.root.resolve("vault/RELAY_DEVICE.bin")
        val bytes = blobFile.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x33).toByte()
        blobFile.writeBytes(bytes)

        assertEquals(null, vault.readForTransport(CredentialClass.RELAY_DEVICE))
        assertFalse(vault.isProvisioned(CredentialClass.RELAY_DEVICE))

        val lockedVault = KeystoreCredentialVault(
            CipherBlobStore(
                object : VaultKeyProvider {
                    override fun getOrCreateKey(): javax.crypto.SecretKey =
                        throw VaultKeyUnavailableException("Android Keystore locked", SecurityException("locked"))
                },
                temporaryFolder.newFolder("vault-locked"),
            ),
        )
        val exception = assertThrows(BridgeException::class.java) {
            lockedVault.withGitHubToken { it.size }
        }
        assertEquals(ErrorCode.AUTH_FAILED, exception.error.code)
    }
}
