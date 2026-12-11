package com.inscopexlabs.gitana.gitbridge.vault

import java.io.File
import java.security.AlgorithmParameters
import java.security.InvalidAlgorithmParameterException
import java.security.Key
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.spec.AlgorithmParameterSpec
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.CipherSpi
import javax.crypto.KeyGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CipherBlobStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun newStore(): CipherBlobStore =
        CipherBlobStore(FakeKeyProvider(), temporaryFolder.newFolder("vault"))

    @Test
    fun `store then load round-trips the plaintext`() {
        val store = newStore()
        val secret = "github_pat_value".toCharArray()
        store.store("GITHUB_PAT", secret)
        val loaded = store.load("GITHUB_PAT")
        assertNotNull(loaded)
        loaded!!.use { assertArrayEquals(secret, it) }
    }

    @Test
    fun `load returns null for an unknown alias`() {
        assertNull(newStore().load("GITHUB_PAT"))
    }

    @Test
    fun `store replaces the previous blob for the same alias`() {
        val store = newStore()
        store.store("GITHUB_PAT", "first".toCharArray())
        store.store("GITHUB_PAT", "second".toCharArray())
        store.load("GITHUB_PAT")!!.use { assertArrayEquals("second".toCharArray(), it) }
        assertEquals(setOf("GITHUB_PAT"), store.aliases())
    }

    @Test
    fun `every stored blob is ciphertext only and unique per write`() {
        val store = newStore()
        val secret = "github_pat_value"
        store.store("GITHUB_PAT", secret.toCharArray())
        val blobFile = temporaryFolder.root.resolve("vault/GITHUB_PAT.bin")
        assertTrue(blobFile.isFile)
        val bytes = blobFile.readBytes()
        val asText = String(bytes, Charsets.ISO_8859_1)
        assertFalse(asText.contains(secret))
        assertFalse(bytes.decodeToString().contains(secret))
        // Two writes of the same secret must differ (fresh random IV).
        store.store("GITHUB_PAT", secret.toCharArray())
        assertFalse(bytes.contentEquals(blobFile.readBytes()))
    }

    @Test
    fun `a tampered blob is deleted and reported, never returned as plaintext`() {
        val store = newStore()
        store.store("GITHUB_PAT", "github_pat_value".toCharArray())
        val blobFile = temporaryFolder.root.resolve("vault/GITHUB_PAT.bin")
        val bytes = blobFile.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x01).toByte()
        blobFile.writeBytes(bytes)
        try {
            store.load("GITHUB_PAT")
            throw AssertionError("expected tampered blob to fail")
        } catch (expected: VaultBlobCorruptedException) {
            assertFalse("tampered blob must be removed", blobFile.exists())
        }
    }

    @Test
    fun `a truncated or wrong-format blob fails closed`() {
        val store = newStore()
        val blobFile = temporaryFolder.root.resolve("vault/RELAY_DEVICE.bin")
        blobFile.writeBytes(byteArrayOf(1, 2, 3))
        try {
            store.load("RELAY_DEVICE")
            throw AssertionError("expected malformed blob to fail")
        } catch (expected: VaultBlobCorruptedException) {
            assertFalse(blobFile.exists())
        }
    }

    @Test
    fun `a blob encrypted under a different key fails closed`() {
        val store = CipherBlobStore(FakeKeyProvider(), temporaryFolder.newFolder("vault-a"))
        store.store("GITHUB_PAT", "github_pat_value".toCharArray())
        val blobFile = temporaryFolder.root.resolve("vault-a/GITHUB_PAT.bin")
        val copied = temporaryFolder.newFolder("vault-b").resolve("GITHUB_PAT.bin")
        copied.writeBytes(blobFile.readBytes())
        val other = CipherBlobStore(FakeKeyProvider(FakeKeyProvider.foreignKey()), copied.parentFile)
        try {
            other.load("GITHUB_PAT")
            throw AssertionError("expected foreign-key blob to fail")
        } catch (expected: VaultBlobCorruptedException) {
        }
    }

    @Test
    fun `delete removes the blob and reports absence afterwards`() {
        val store = newStore()
        store.store("GITHUB_PAT", "github_pat_value".toCharArray())
        assertTrue(store.delete("GITHUB_PAT"))
        assertFalse(store.delete("GITHUB_PAT"))
        assertNull(store.load("GITHUB_PAT"))
    }

    @Test
    fun `aliases lists only stored credentials`() {
        val store = newStore()
        store.store("GITHUB_PAT", "a".toCharArray())
        store.store("RELAY_DEVICE", "b".toCharArray())
        assertEquals(setOf("GITHUB_PAT", "RELAY_DEVICE"), store.aliases())
        store.delete("GITHUB_PAT")
        assertEquals(setOf("RELAY_DEVICE"), store.aliases())
    }

    @Test
    fun `unsupported aliases are rejected before any file is touched`() {
        val store = newStore()
        for (alias in listOf("", "../escape", "with space", "with/slash")) {
            try {
                store.store(alias, "x".toCharArray())
                throw AssertionError("expected alias '$alias' to be rejected")
            } catch (expected: IllegalArgumentException) {
            }
        }
        assertEquals(emptySet<String>(), store.aliases())
        assertFalse(File(temporaryFolder.root, "vault").listFiles()?.isNotEmpty() == true)
    }

    @Test
    fun `exists reports presence without decrypting`() {
        val store = newStore()
        assertFalse(store.exists("GITHUB_PAT"))
        store.store("GITHUB_PAT", "pat_value".toCharArray())
        assertTrue(store.exists("GITHUB_PAT"))
        store.delete("GITHUB_PAT")
        assertFalse(store.exists("GITHUB_PAT"))
    }

    @Test
    fun `exists rejects unsupported aliases`() {
        val store = newStore()
        for (alias in listOf("", "../escape", "with space")) {
            try {
                store.exists(alias)
                throw AssertionError("expected alias '$alias' to be rejected")
            } catch (expected: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `encryption supplies no IV of its own, as a randomized Keystore key requires`() {
        val provider = RejectsCallerIvProvider()
        Security.insertProviderAt(provider, 1)
        try {
            val store = newStore()
            store.store("GITHUB_PAT", "github_pat_value".toCharArray())
            store.load("GITHUB_PAT")!!.use { assertArrayEquals("github_pat_value".toCharArray(), it) }
            assertTrue("the substitute cipher was not used", RejectsCallerIvCipher.encryptions.get() > 0)
        } finally {
            Security.removeProvider(provider.name)
        }
    }

    @Test
    fun `concurrent store, load, and exists calls serialize cleanly without corrupting blobs`() {
        val store = newStore()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..24).map { idx ->
                Callable {
                    val value = "pat-secret-$idx"
                    store.store("GITHUB_PAT", value.toCharArray())
                    assertTrue(store.exists("GITHUB_PAT"))
                    val loaded = store.load("GITHUB_PAT")
                    assertNotNull(loaded)
                    loaded!!.use { chars -> assertTrue(String(chars).startsWith("pat-secret-")) }
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `key provider failure fails closed with VaultKeyUnavailableException without writing plaintext`() {
        val failingProvider = object : VaultKeyProvider {
            override fun getOrCreateKey(): javax.crypto.SecretKey =
                throw VaultKeyUnavailableException("Keystore unavailable", SecurityException("locked"))
        }
        val dir = temporaryFolder.newFolder("vault-fail")
        val store = CipherBlobStore(failingProvider, dir)
        try {
            store.store("GITHUB_PAT", "secret-token".toCharArray())
            throw AssertionError("Expected VaultKeyUnavailableException")
        } catch (_: VaultKeyUnavailableException) {
            assertFalse(store.exists("GITHUB_PAT"))
        }
    }
}

/**
 * Deterministic AES key so JVM tests can exercise real AES-GCM without Android Keystore.
 *
 * The device's Keystore key outlives the process, so the fake key is stable across instances:
 * a blob written by one instance is readable by another over the same directory. [foreignKey]
 * is a key that is deliberately not the stable one.
 */
internal class FakeKeyProvider(
    private val key: javax.crypto.SecretKey = STABLE_KEY,
) : VaultKeyProvider {
    override fun getOrCreateKey(): javax.crypto.SecretKey = key

    companion object {
        /** The one key every fake provider uses, standing in for the device's Keystore key. */
        val STABLE_KEY: javax.crypto.SecretKey =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        /** A key that is not [STABLE_KEY], for the foreign-key read-back test. */
        fun foreignKey(): javax.crypto.SecretKey =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}

/**
 * Stands in for the Android Keystore rule behind `setRandomizedEncryptionRequired(true)`: an
 * encryption that brings its own parameters is refused. Everything else goes to the JDK cipher.
 */
// Unit tests compile against android.jar, whose Provider has only the numeric-version constructor.
@Suppress("DEPRECATION")
class RejectsCallerIvProvider : Provider("RejectsCallerIv", 1.0, "Refuses caller-provided IVs") {
    init {
        put("Cipher.AES/GCM/NoPadding", RejectsCallerIvCipher::class.java.name)
    }
}

class RejectsCallerIvCipher : CipherSpi() {
    private val delegate = Cipher.getInstance("AES/GCM/NoPadding", "SunJCE")

    private fun refuseWhenEncrypting(mode: Int) {
        if (mode == Cipher.ENCRYPT_MODE) {
            throw InvalidAlgorithmParameterException("Caller-provided IV not permitted")
        }
    }

    override fun engineInit(opmode: Int, key: Key, random: SecureRandom?) {
        delegate.init(opmode, key)
        if (opmode == Cipher.ENCRYPT_MODE) encryptions.incrementAndGet()
    }

    override fun engineInit(opmode: Int, key: Key, params: AlgorithmParameterSpec?, random: SecureRandom?) {
        if (params == null) return engineInit(opmode, key, random)
        refuseWhenEncrypting(opmode)
        delegate.init(opmode, key, params)
    }

    override fun engineInit(opmode: Int, key: Key, params: AlgorithmParameters?, random: SecureRandom?) {
        if (params == null) return engineInit(opmode, key, random)
        refuseWhenEncrypting(opmode)
        delegate.init(opmode, key, params)
    }

    override fun engineSetMode(mode: String) = Unit
    override fun engineSetPadding(padding: String) = Unit
    override fun engineGetBlockSize(): Int = delegate.blockSize
    override fun engineGetOutputSize(inputLen: Int): Int = delegate.getOutputSize(inputLen)
    override fun engineGetIV(): ByteArray? = delegate.iv
    override fun engineGetParameters(): AlgorithmParameters? = delegate.parameters

    override fun engineUpdate(input: ByteArray, inputOffset: Int, inputLen: Int): ByteArray? =
        delegate.update(input, inputOffset, inputLen)

    override fun engineUpdate(input: ByteArray, inputOffset: Int, inputLen: Int, output: ByteArray, outputOffset: Int): Int =
        delegate.update(input, inputOffset, inputLen, output, outputOffset)

    override fun engineDoFinal(input: ByteArray?, inputOffset: Int, inputLen: Int): ByteArray =
        if (input == null) delegate.doFinal() else delegate.doFinal(input, inputOffset, inputLen)

    override fun engineDoFinal(input: ByteArray?, inputOffset: Int, inputLen: Int, output: ByteArray, outputOffset: Int): Int =
        if (input == null) delegate.doFinal(output, outputOffset) else delegate.doFinal(input, inputOffset, inputLen, output, outputOffset)

    companion object {
        val encryptions = AtomicInteger()
    }
}
