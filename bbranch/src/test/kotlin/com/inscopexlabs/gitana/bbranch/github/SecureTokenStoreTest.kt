package com.inscopexlabs.gitana.bbranch.github

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class SecureTokenStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private class FakeKeyProvider : TokenKeyProvider {
        var key: SecretKey? = null
        var permanentlyInvalidated: Boolean = false
        var failEncrypt: Boolean = false
        var deletedCalls: Int = 0

        override fun getOrCreateKeyForEncrypt(): SecretKey {
            if (failEncrypt) {
                throw TokenKeyException(invalidated = false, message = "Simulated key failure")
            }
            if (permanentlyInvalidated) {
                throw TokenKeyException(invalidated = true, message = "Simulated key invalidation")
            }
            val current = key
            if (current != null) {
                return current
            }
            val generator = KeyGenerator.getInstance("AES")
            generator.init(256)
            return generator.generateKey().also { key = it }
        }

        override fun getKeyForDecrypt(): SecretKey? {
            if (permanentlyInvalidated) {
                throw TokenKeyException(invalidated = true, message = "Simulated key invalidation")
            }
            return key
        }

        override fun deleteKey() {
            deletedCalls += 1
            key = null
            permanentlyInvalidated = false
        }
    }

    @Test
    fun `absent file returns Absent`() = runTest {
        val store = FileSecureTokenStore(folder.newFolder(), keyProvider = FakeKeyProvider())

        assertEquals(TokenReadResult.Absent, store.read())
    }

    @Test
    fun `encrypt and decrypt round trips token with fresh random IV per write`() = runTest {
        val root = folder.newFolder()
        val keyProvider = FakeKeyProvider()
        val store = FileSecureTokenStore(root, keyProvider = keyProvider)

        assertEquals(TokenWriteResult.Saved, store.write("ghp_synthetic_token_1"))
        val encryptedFile = File(root, "credentials/github_token.enc")
        val firstBytes = encryptedFile.readBytes()
        assertFalse(firstBytes.decodeToString().contains("ghp_synthetic_token_1"))
        assertEquals(TokenReadResult.Present("ghp_synthetic_token_1"), store.read())

        assertEquals(TokenWriteResult.Saved, store.write("ghp_synthetic_token_1"))
        val secondBytes = encryptedFile.readBytes()
        // Same plaintext encrypted twice produces distinct IVs and ciphertexts.
        assertFalse(firstBytes.contentEquals(secondBytes))
        assertEquals(TokenReadResult.Present("ghp_synthetic_token_1"), store.read())
    }

    @Test
    fun `tampered ciphertext returns Unreadable without deleting file`() = runTest {
        val root = folder.newFolder()
        val store = FileSecureTokenStore(root, keyProvider = FakeKeyProvider())
        assertEquals(TokenWriteResult.Saved, store.write("ghp_synthetic_token_2"))
        val encryptedFile = File(root, "credentials/github_token.enc")
        val bytes = encryptedFile.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0xFF).toByte()
        encryptedFile.writeBytes(bytes)

        val result = store.read()
        assertTrue(result is TokenReadResult.Unreadable)
        assertEquals(TokenUnreadableReason.AUTHENTICATION_FAILED, (result as TokenReadResult.Unreadable).reason)
        assertTrue(encryptedFile.exists())
    }

    @Test
    fun `corrupt header or truncated file returns Unreadable without plaintext fallback`() = runTest {
        val root = folder.newFolder()
        val dir = File(root, "credentials").apply { mkdirs() }
        val file = File(dir, "github_token.enc")
        file.writeText("plaintext-token")
        val store = FileSecureTokenStore(root, keyProvider = FakeKeyProvider())

        val result = store.read()
        assertTrue(result is TokenReadResult.Unreadable)
        assertEquals(TokenUnreadableReason.CORRUPT_FORMAT, (result as TokenReadResult.Unreadable).reason)
        assertTrue(file.exists())
    }

    @Test
    fun `missing or invalidated key returns Unreadable without deleting ciphertext`() = runTest {
        val root = folder.newFolder()
        val keyProvider = FakeKeyProvider()
        val store = FileSecureTokenStore(root, keyProvider = keyProvider)
        assertEquals(TokenWriteResult.Saved, store.write("ghp_synthetic_token_3"))

        keyProvider.key = null
        val missingResult = store.read()
        assertTrue(missingResult is TokenReadResult.Unreadable)
        assertEquals(TokenUnreadableReason.KEY_UNAVAILABLE, (missingResult as TokenReadResult.Unreadable).reason)

        keyProvider.permanentlyInvalidated = true
        val invalidatedResult = store.read()
        assertTrue(invalidatedResult is TokenReadResult.Unreadable)
        assertEquals(TokenUnreadableReason.KEY_INVALIDATED, (invalidatedResult as TokenReadResult.Unreadable).reason)
        assertTrue(File(root, "credentials/github_token.enc").exists())
    }

    @Test
    fun `failed replacement write preserves previously saved ciphertext`() = runTest {
        val root = folder.newFolder()
        val keyProvider = FakeKeyProvider()
        val store = FileSecureTokenStore(root, keyProvider = keyProvider)
        assertEquals(TokenWriteResult.Saved, store.write("ghp_original"))

        keyProvider.failEncrypt = true
        val failed = store.write("ghp_replacement")
        assertTrue(failed is TokenWriteResult.Failed)

        keyProvider.failEncrypt = false
        assertEquals(TokenReadResult.Present("ghp_original"), store.read())
    }

    @Test
    fun `delete removes encrypted file and deletes key alias`() = runTest {
        val root = folder.newFolder()
        val keyProvider = FakeKeyProvider()
        val store = FileSecureTokenStore(root, keyProvider = keyProvider)
        assertEquals(TokenWriteResult.Saved, store.write("ghp_delete_me"))

        assertEquals(TokenDeleteResult.Deleted, store.delete())

        assertFalse(File(root, "credentials/github_token.enc").exists())
        assertEquals(1, keyProvider.deletedCalls)
        assertEquals(TokenReadResult.Absent, store.read())
    }

    @Test
    fun `Present toString redacts token`() {
        val present = TokenReadResult.Present("ghp_never_show_in_logs")
        assertFalse(present.toString().contains("ghp_never_show_in_logs"))
    }
}
