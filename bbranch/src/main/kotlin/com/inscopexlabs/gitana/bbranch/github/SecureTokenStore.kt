package com.inscopexlabs.gitana.bbranch.github

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Abstraction for the AES-256-GCM key used by [FileSecureTokenStore], allowing deterministic JVM
 * unit tests without Android Keystore hardware/binder while production uses [AndroidKeyStoreTokenKeyProvider].
 */
interface TokenKeyProvider {
    /**
     * Returns the existing key for decryption, or `null` if no entry exists under the alias.
     *
     * @throws TokenKeyException when the entry exists but is invalidated or unreadable.
     */
    fun getKeyForDecrypt(): SecretKey?

    /**
     * Returns the existing key or creates a new non-exportable AES-256-GCM key for encryption.
     *
     * @throws TokenKeyException when key lookup or generation fails.
     */
    fun getOrCreateKeyForEncrypt(): SecretKey

    /** Deletes the key alias if present. */
    fun deleteKey()
}

/**
 * Failure raised when the Keystore key cannot be retrieved, validated, or created.
 */
class TokenKeyException(
    val invalidated: Boolean,
    override val message: String,
    cause: Throwable? = null,
) : GeneralSecurityException(message, cause)

/**
 * Platform [AndroidKeyStore] key provider for the Build Branch GitHub token.
 *
 * Uses AES-256-GCM with `NoPadding`, randomized IVs, non-exportable key material, and no
 * per-use biometric lock (ADD-004 / P4.0). No `EncryptedSharedPreferences` dependency is used.
 */
class AndroidKeyStoreTokenKeyProvider(
    private val alias: String = DEFAULT_ALIAS,
) : TokenKeyProvider {

    override fun getKeyForDecrypt(): SecretKey? {
        val keyStore = loadKeyStore()
        val hasAlias = try {
            keyStore.containsAlias(alias)
        } catch (failure: KeyStoreException) {
            throw TokenKeyException(
                invalidated = false,
                message = "Android Keystore could not inspect the credential key.",
                cause = failure,
            )
        }
        if (!hasAlias) {
            return null
        }
        return try {
            (keyStore.getKey(alias, null) as? SecretKey)
                ?: throw TokenKeyException(
                    invalidated = true,
                    message = "The Android Keystore credential key is not a symmetric key.",
                )
        } catch (failure: KeyPermanentlyInvalidatedException) {
            throw TokenKeyException(
                invalidated = true,
                message = "The Android Keystore credential key was permanently invalidated.",
                cause = failure,
            )
        } catch (failure: UnrecoverableKeyException) {
            throw TokenKeyException(
                invalidated = true,
                message = "The Android Keystore credential key can no longer be recovered.",
                cause = failure,
            )
        } catch (failure: GeneralSecurityException) {
            throw TokenKeyException(
                invalidated = false,
                message = "The Android Keystore credential key could not be accessed.",
                cause = failure,
            )
        } catch (failure: ProviderException) {
            throw TokenKeyException(
                invalidated = false,
                message = "The Android Keystore provider could not access the credential key.",
                cause = failure,
            )
        }
    }

    override fun getOrCreateKeyForEncrypt(): SecretKey {
        val keyStore = loadKeyStore()
        val aliasExists = try {
            keyStore.containsAlias(alias)
        } catch (failure: KeyStoreException) {
            throw TokenKeyException(
                invalidated = false,
                message = "Android Keystore could not inspect the credential key.",
                cause = failure,
            )
        }
        if (aliasExists) {
            try {
                val existing = keyStore.getKey(alias, null) as? SecretKey
                if (existing != null) {
                    return existing
                }
            } catch (failure: Exception) {
                if (failure !is KeyPermanentlyInvalidatedException &&
                    failure !is UnrecoverableKeyException &&
                    failure !is GeneralSecurityException &&
                    failure !is ProviderException
                ) {
                    throw failure
                }
                // Existing alias is unusable/invalidated; caller is explicitly writing a
                // replacement token, so delete the dead key before generating a new one.
                runCatching { keyStore.deleteEntry(alias) }
            }
        }
        return try {
            val generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE,
            )
            generator.init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(KEY_SIZE_BITS)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generator.generateKey()
        } catch (failure: GeneralSecurityException) {
            throw TokenKeyException(
                invalidated = false,
                message = "Android Keystore could not generate a credential key.",
                cause = failure,
            )
        } catch (failure: ProviderException) {
            throw TokenKeyException(
                invalidated = false,
                message = "Android Keystore provider could not generate a credential key.",
                cause = failure,
            )
        }
    }

    override fun deleteKey() {
        val keyStore = runCatching { loadKeyStore() }.getOrNull() ?: return
        runCatching {
            if (keyStore.containsAlias(alias)) {
                keyStore.deleteEntry(alias)
            }
        }
    }

    private fun loadKeyStore(): KeyStore = try {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    } catch (failure: Exception) {
        throw TokenKeyException(
            invalidated = false,
            message = "Android Keystore is unavailable.",
            cause = failure,
        )
    }

    override fun toString(): String = "AndroidKeyStoreTokenKeyProvider(alias=$alias)"

    companion object {
        const val DEFAULT_ALIAS: String = "bbranch_github_token_aes_gcm_v1"
        private const val ANDROID_KEYSTORE: String = "AndroidKeyStore"
        private const val KEY_SIZE_BITS: Int = 256
    }
}

/**
 * Stores the encrypted GitHub token in private no-backup app storage using AES-256-GCM.
 *
 * Record layout:
 * - bytes 0..3: magic `"BGTK"`
 * - byte 4: schema version `0x01`
 * - byte 5: IV length (`12`)
 * - bytes 6..17: 96-bit randomized IV
 * - bytes 18..N: AES-GCM ciphertext + 128-bit authentication tag with AAD `"bbranch:github_token:v1"`
 *
 * Security invariants:
 * - No plaintext fallback under any condition.
 * - Corrupted, truncated, or key-invalidated records return [TokenReadResult.Unreadable] without
 *   silently deleting the record.
 * - Writes go through a sibling temporary file, flush and `fd.sync()`, and atomic replacement so
 *   a failed replacement preserves the previous valid record.
 * - Intermediate plaintext byte arrays are zeroed in `finally`; note that JVM [String] instances
 *   cannot be zeroed reliably and are therefore kept narrowly bounded.
 */
class FileSecureTokenStore(
    private val rootDirectory: File,
    private val keyProvider: TokenKeyProvider = AndroidKeyStoreTokenKeyProvider(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SecureTokenStore {

    private val ioMutex = Mutex()

    override suspend fun read(): TokenReadResult = withContext(dispatcher) {
        ioMutex.withLock {
            val file = tokenFile()
            if (!file.exists()) {
                return@withLock TokenReadResult.Absent
            }
            if (!file.isFile) {
                return@withLock TokenReadResult.Unreadable(
                    TokenUnreadableReason.CORRUPT_FORMAT,
                    "The saved credential path is not a regular file.",
                )
            }
            val rawBytes = try {
                file.readBytes()
            } catch (_: IOException) {
                return@withLock TokenReadResult.Unreadable(
                    TokenUnreadableReason.IO_ERROR,
                    "The saved credential file could not be read.",
                )
            }

            if (rawBytes.size <= HEADER_BYTES + IV_LENGTH_BYTES + TAG_LENGTH_BYTES) {
                return@withLock TokenReadResult.Unreadable(
                    TokenUnreadableReason.CORRUPT_FORMAT,
                    "The saved credential record is truncated.",
                )
            }
            for (index in MAGIC.indices) {
                if (rawBytes[index] != MAGIC[index]) {
                    return@withLock TokenReadResult.Unreadable(
                        TokenUnreadableReason.CORRUPT_FORMAT,
                        "The saved credential record header is invalid.",
                    )
                }
            }
            val version = rawBytes[MAGIC.size].toInt() and 0xFF
            if (version != RECORD_VERSION) {
                return@withLock TokenReadResult.Unreadable(
                    TokenUnreadableReason.CORRUPT_FORMAT,
                    "The saved credential record version ($version) is unsupported.",
                )
            }
            val ivLen = rawBytes[MAGIC.size + 1].toInt() and 0xFF
            if (ivLen != IV_LENGTH_BYTES || rawBytes.size <= HEADER_BYTES + ivLen + TAG_LENGTH_BYTES) {
                return@withLock TokenReadResult.Unreadable(
                    TokenUnreadableReason.CORRUPT_FORMAT,
                    "The saved credential record IV header is invalid.",
                )
            }

            val iv = rawBytes.copyOfRange(HEADER_BYTES, HEADER_BYTES + ivLen)
            val ciphertext = rawBytes.copyOfRange(HEADER_BYTES + ivLen, rawBytes.size)

            val key = try {
                keyProvider.getKeyForDecrypt()
            } catch (failure: TokenKeyException) {
                return@withLock TokenReadResult.Unreadable(
                    reason = if (failure.invalidated) {
                        TokenUnreadableReason.KEY_INVALIDATED
                    } else {
                        TokenUnreadableReason.KEY_UNAVAILABLE
                    },
                    message = failure.message,
                )
            } ?: return@withLock TokenReadResult.Unreadable(
                TokenUnreadableReason.KEY_UNAVAILABLE,
                "The Keystore key for the saved credential is missing.",
            )

            val decrypted = try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
                cipher.updateAAD(AAD_V1)
                cipher.doFinal(ciphertext)
            } catch (_: AEADBadTagException) {
                return@withLock TokenReadResult.Unreadable(
                    TokenUnreadableReason.AUTHENTICATION_FAILED,
                    "The saved credential failed integrity verification and must be re-entered.",
                )
            } catch (_: KeyPermanentlyInvalidatedException) {
                return@withLock TokenReadResult.Unreadable(
                    TokenUnreadableReason.KEY_INVALIDATED,
                    "The device Keystore key was invalidated; re-enter your GitHub token.",
                )
            } catch (_: GeneralSecurityException) {
                return@withLock TokenReadResult.Unreadable(
                    TokenUnreadableReason.AUTHENTICATION_FAILED,
                    "The saved credential could not be decrypted.",
                )
            } catch (_: ProviderException) {
                return@withLock TokenReadResult.Unreadable(
                    TokenUnreadableReason.KEY_UNAVAILABLE,
                    "The Keystore provider could not decrypt the saved credential.",
                )
            }

            return@withLock try {
                val decoded = String(decrypted, StandardCharsets.UTF_8).trim()
                if (decoded.isEmpty()) {
                    TokenReadResult.Unreadable(
                        TokenUnreadableReason.CORRUPT_FORMAT,
                        "The saved credential payload is empty.",
                    )
                } else {
                    TokenReadResult.Present(decoded)
                }
            } finally {
                decrypted.fill(0)
            }
        }
    }

    override suspend fun write(token: String): TokenWriteResult = withContext(dispatcher) {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) {
            return@withContext TokenWriteResult.Failed("Enter a GitHub token before saving.")
        }
        ioMutex.withLock {
            val file = tokenFile()
            val parent = file.parentFile
                ?: return@withLock TokenWriteResult.Failed("Credential storage directory is unavailable.")
            if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                return@withLock TokenWriteResult.Failed("Credential storage directory could not be created.")
            }

            val key = try {
                keyProvider.getOrCreateKeyForEncrypt()
            } catch (failure: TokenKeyException) {
                return@withLock TokenWriteResult.Failed(
                    message = failure.message,
                    keyUnavailable = true,
                )
            }

            val plainBytes = trimmed.toByteArray(StandardCharsets.UTF_8)
            val blob = try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, key)
                cipher.updateAAD(AAD_V1)
                val iv = cipher.iv
                    ?: return@withLock TokenWriteResult.Failed("Cipher did not produce an IV.")
                if (iv.size != IV_LENGTH_BYTES) {
                    return@withLock TokenWriteResult.Failed("Cipher produced an unsupported IV length.")
                }
                val ciphertext = cipher.doFinal(plainBytes)
                ByteBuffer.allocate(HEADER_BYTES + iv.size + ciphertext.size)
                    .put(MAGIC)
                    .put(RECORD_VERSION.toByte())
                    .put(iv.size.toByte())
                    .put(iv)
                    .put(ciphertext)
                    .array()
            } catch (_: GeneralSecurityException) {
                return@withLock TokenWriteResult.Failed("The GitHub token could not be encrypted.")
            } catch (_: ProviderException) {
                return@withLock TokenWriteResult.Failed(
                    message = "The Keystore provider failed while encrypting the token.",
                    keyUnavailable = true,
                )
            } finally {
                plainBytes.fill(0)
            }

            val temp = File(parent, TOKEN_FILE_NAME + ".tmp." + System.nanoTime())
            try {
                FileOutputStream(temp).use { stream ->
                    stream.write(blob)
                    stream.flush()
                    stream.fd.sync()
                }
                moveReplacing(temp, file)
                TokenWriteResult.Saved
            } catch (_: IOException) {
                TokenWriteResult.Failed("The encrypted token could not be written to storage.")
            } finally {
                if (temp.exists()) {
                    temp.delete()
                }
            }
        }
    }

    override suspend fun delete(): TokenDeleteResult = withContext(dispatcher) {
        ioMutex.withLock {
            val file = tokenFile()
            val parent = file.parentFile
            var deleted = true
            if (file.exists()) {
                deleted = file.delete()
            }
            parent?.listFiles()
                ?.filter { it.isFile && it.name.startsWith(TOKEN_FILE_NAME + ".tmp.") }
                ?.forEach { it.delete() }
            keyProvider.deleteKey()
            if (deleted) {
                TokenDeleteResult.Deleted
            } else {
                TokenDeleteResult.Failed("The saved credential file could not be deleted.")
            }
        }
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun tokenFile(): File = File(File(rootDirectory, CREDENTIALS_DIR), TOKEN_FILE_NAME)

    override fun toString(): String = "FileSecureTokenStore(file=$CREDENTIALS_DIR/$TOKEN_FILE_NAME)"

    companion object {
        private const val CREDENTIALS_DIR: String = "credentials"
        private const val TOKEN_FILE_NAME: String = "github_token.enc"
        private const val TRANSFORMATION: String = "AES/GCM/NoPadding"
        private const val RECORD_VERSION: Int = 1
        private const val IV_LENGTH_BYTES: Int = 12
        private const val TAG_LENGTH_BITS: Int = 128
        private const val TAG_LENGTH_BYTES: Int = TAG_LENGTH_BITS / 8
        private val MAGIC: ByteArray = byteArrayOf(0x42, 0x47, 0x54, 0x4B) // "BGTK"
        private val HEADER_BYTES: Int = MAGIC.size + 2
        private val AAD_V1: ByteArray = "bbranch:github_token:v1".toByteArray(StandardCharsets.UTF_8)
    }
}
