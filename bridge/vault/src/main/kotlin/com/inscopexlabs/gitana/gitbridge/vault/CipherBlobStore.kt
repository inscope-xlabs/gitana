package com.inscopexlabs.gitana.gitbridge.vault

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Stores ciphertext only, one blob per credential alias, in a caller-supplied private
 * directory (spec 6.1, RTB-30). On Android the caller passes `noBackupFilesDir`, which
 * is excluded from backup and device transfer.
 *
 * Standard 1 – Stage 1: AES-256-GCM encrypt/decrypt with a fresh random IV per write. The
 *                       cipher generates the IV: the Keystore key requires randomized
 *                       encryption, so Android refuses an IV supplied by the caller.
 * Standard 1 – Stage 3: tampered, truncated or unreadable blobs are deleted and
 *                       reported as [VaultBlobCorruptedException] (fail closed, never
 *                       returned as plaintext); aliases are validated; writes are
 *                       atomic (temporary file plus rename); no plaintext touches disk.
 * Standard 2 – Stage 4: all file and cipher operations serialize cleanly under an internal lock
 *                       so concurrent coroutines never race on `.tmp` writes or torn reads; zero
 *                       scopes or background threads owned.
 * Standard 2 – Stage 5: constructor-injected [VaultKeyProvider] and [File] directory.
 */
class CipherBlobStore(
    private val keyProvider: VaultKeyProvider,
    directory: File,
) {

    private val directory: File
    private val ioLock = Any()

    init {
        require(!directory.path.contains('\u0000')) { "Vault directory path contains a NUL byte." }
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Vault directory could not be created: ${directory.name}")
        }
        if (!directory.isDirectory) {
            throw IOException("Vault path is not a directory: ${directory.name}")
        }
        this.directory = directory
    }

    /** Encrypts [plaintext] and stores it under [alias], replacing any previous blob. */
    fun store(alias: String, plaintext: CharArray) = synchronized(ioLock) {
        validateAlias(alias)
        val key = keyProvider.getOrCreateKey()
        val cipher = try {
            Cipher.getInstance(TRANSFORMATION)
        } catch (e: GeneralSecurityException) {
            throw VaultCryptoException("Cipher is unavailable on this runtime.", e)
        }
        val plainBytes = encodeUtf8(plaintext)
        val iv: ByteArray
        val ciphertext = try {
            // No parameters: the key's provider chooses the IV (see the class comment).
            cipher.init(Cipher.ENCRYPT_MODE, key)
            iv = cipher.iv ?: throw VaultCryptoException("Cipher returned no IV.", null)
            if (iv.size != IV_LENGTH_BYTES) {
                throw VaultCryptoException("Cipher returned an IV of an unsupported length.", null)
            }
            cipher.doFinal(plainBytes)
        } catch (e: GeneralSecurityException) {
            throw VaultCryptoException("Encryption failed.", e)
        } catch (e: ProviderException) {
            throw VaultCryptoException("Encryption failed.", e)
        } finally {
            plainBytes.fill(0)
        }
        val blob = MAGIC + iv + ciphertext
        val target = fileFor(alias)
        val temporary = File(directory, target.name + ".tmp")
        try {
            temporary.writeBytes(blob)
            if (!temporary.renameTo(target)) {
                target.delete()
                if (!temporary.renameTo(target)) {
                    throw IOException("Vault write could not be completed for ${target.name}.")
                }
            }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    /**
     * Loads and decrypts the blob for [alias] as a [SecretBuffer], or returns `null`
     * when no blob exists. Tampered or corrupt blobs are deleted and reported.
     */
    fun load(alias: String): SecretBuffer? = synchronized(ioLock) {
        validateAlias(alias)
        val file = fileFor(alias)
        if (!file.isFile) return@synchronized null
        val blob = try {
            file.readBytes()
        } catch (e: IOException) {
            failClosed(alias, "Vault blob could not be read.", e)
        }
        if (blob.size <= MAGIC.size + IV_LENGTH_BYTES ||
            !blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)
        ) {
            failClosed(alias, "Vault blob has an unexpected format.", null)
        }
        val iv = blob.copyOfRange(MAGIC.size, MAGIC.size + IV_LENGTH_BYTES)
        val ciphertext = blob.copyOfRange(MAGIC.size + IV_LENGTH_BYTES, blob.size)
        val key = keyProvider.getOrCreateKey()
        val cipher = try {
            Cipher.getInstance(TRANSFORMATION)
        } catch (e: GeneralSecurityException) {
            throw VaultCryptoException("Cipher is unavailable on this runtime.", e)
        }
        val plaintext: ByteArray = try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
            cipher.doFinal(ciphertext)
        } catch (e: GeneralSecurityException) {
            failClosed(alias, "Vault blob failed authentication.", e)
        }
        // Decode from the decrypted bytes and clear the byte copy immediately: the
        // plaintext exists on disk only as ciphertext and in memory only inside the buffer.
        return@synchronized try {
            val charBuffer = StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(plaintext))
            val chars = CharArray(charBuffer.remaining()).also { charBuffer.get(it) }
            if (charBuffer.hasArray()) {
                charBuffer.array().fill('\u0000')
            }
            try {
                SecretBuffer(chars)
            } finally {
                chars.fill('\u0000')
            }
        } finally {
            plaintext.fill(0)
        }
    }

    /** Deletes the blob for [alias]; returns whether one existed. */
    fun delete(alias: String): Boolean = synchronized(ioLock) {
        validateAlias(alias)
        fileFor(alias).delete()
    }

    /**
     * Whether a ciphertext blob exists for [alias], without decrypting.
     * Used by provisioned checks so a presence query never materialises plaintext.
     */
    fun exists(alias: String): Boolean = synchronized(ioLock) {
        validateAlias(alias)
        fileFor(alias).isFile
    }

    /** Aliases currently stored, in their canonical form. */
    fun aliases(): Set<String> = synchronized(ioLock) {
        directory.listFiles { f -> f.isFile && f.name.endsWith(BLOB_SUFFIX) }
            ?.mapNotNull { f -> f.name.removeSuffix(BLOB_SUFFIX) }
            ?.toSet()
            ?: emptySet()
    }

    private fun fileFor(alias: String): File = File(directory, alias + BLOB_SUFFIX)

    private fun failClosed(alias: String, message: String, cause: Throwable?): Nothing {
        // A blob that cannot be authenticated is worthless and dangerous to retry on:
        // remove it so the credential must be provisioned again.
        try {
            fileFor(alias).delete()
        } catch (ignored: SecurityException) {
            // Deletion is best-effort; the load still fails closed.
        }
        throw VaultBlobCorruptedException(message, cause)
    }

    companion object {
        private const val BLOB_SUFFIX = ".bin"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH_BYTES = 12
        private const val TAG_LENGTH_BITS = 128
        private val MAGIC = byteArrayOf(0x47, 0x54, 0x56, 0x31) // "GTV1"

        private val ALIAS_PATTERN = Regex("[A-Za-z0-9._-]+")

        fun validateAlias(alias: String) {
            require(alias.isNotEmpty() && ALIAS_PATTERN.matches(alias)) {
                "Vault alias is empty or contains unsupported characters."
            }
        }

        private fun encodeUtf8(chars: CharArray): ByteArray {
            val byteBuffer = StandardCharsets.UTF_8.encode(java.nio.CharBuffer.wrap(chars))
            val bytes = ByteArray(byteBuffer.remaining())
            byteBuffer.get(bytes)
            if (byteBuffer.hasArray()) {
                byteBuffer.array().fill(0)
            }
            return bytes
        }
    }
}

/** A stored blob could not be authenticated or read; it has been removed. */
class VaultBlobCorruptedException(message: String, cause: Throwable?) :
    com.inscopexlabs.gitana.gitbridge.vault.VaultException(message, cause)

/** Encryption or decryption failed for a reason other than blob tampering. */
class VaultCryptoException(message: String, cause: Throwable?) :
    com.inscopexlabs.gitana.gitbridge.vault.VaultException(message, cause)
