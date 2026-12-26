package com.inscopexlabs.gitana.rorg.store

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted, on-device credential store for the RORG vault (Phase 2 / P2.4).
 *
 * Uses the platform Android Keystore (AES-256-GCM, randomized encryption,
 * non-exportable key) with Additional Authenticated Data (AAD) binding each
 * secret blob to `rorg_vault|<kind>|<id>|<canonicalRepoId>` (`P1.3` §2.2),
 * persisted under `noBackupFilesDir/rorg_vault` so ciphertext is excluded from
 * Android backup and device transfer. No deprecated `security-crypto` /
 * `EncryptedSharedPreferences` dependency is used.
 *
 * Both secrets and the metadata index are encrypted at rest. Canonical repo
 * bindings are immutable after creation: attempting to change a credential's
 * `canonicalRepoId` fails loudly.
 *
 * RIR-011 — local revoke limitation
 * ---------------------------------
 * [revokeLocal] deletes the secret from this device and marks the record
 * `REVOKED_LOCAL`. It does *not* call any provider API. The owner must revoke
 * the token at the provider (e.g. the Cloudflare dashboard or GitHub settings)
 * for it to become unusable elsewhere.
 */
open class CredentialStore private constructor(
    private val appContext: Context?,
    @Suppress("UNUSED_PARAMETER") testFake: Boolean,
) {

    /** Production constructor backed by Android Keystore and `noBackupFilesDir`. */
    constructor(context: Context) : this(context.applicationContext, false)

    /** Subclass constructor for pure-JVM unit-test fakes that do not touch Android storage. */
    protected constructor() : this(null, true)

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "rorg_credential_vault_master"
        const val KEY_SIZE_BITS = 256
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH_BYTES = 12
        const val TAG_LENGTH_BITS = 128
        const val ALIAS_SECRET_PREFIX = "rorg_secret_"
        const val BLOB_SUFFIX = ".bin"
        val MAGIC = byteArrayOf(0x52, 0x56, 0x54, 0x31) // "RVT1"
        val SAFE_ALIAS_REGEX = Regex("[A-Za-z0-9._-]+")
    }

    private val ioLock = Any()

    private val storeDir: File by lazy {
        val ctx = checkNotNull(appContext) {
            "CredentialStore was constructed without a Context; override store methods in fakes."
        }
        val dir = File(ctx.noBackupFilesDir, CredentialIndexCodec.STORE_DIR)
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("RORG vault directory could not be created.")
        }
        dir.setReadable(true, true)
        dir.setWritable(true, true)
        dir.setExecutable(true, true)
        dir
    }

    /** Read all credential metadata, newest first. */
    open suspend fun listMetadata(): List<CredentialMetadata> = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            loadIndexLocked().sortedByDescending { it.createdAtEpochMs }
        }
    }

    /** Read a single metadata record by id, or null if absent. */
    open suspend fun getMetadata(id: String): CredentialMetadata? = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            loadIndexLocked().firstOrNull { it.id == id }
        }
    }

    /**
     * Persist a new credential. The secret is written under its own encrypted
     * blob bound by AAD (`kind|id|canonicalRepoId`); metadata is written to
     * the encrypted index.
     *
     * Rejects changing `canonicalRepoId` or `kind` on an existing record id.
     */
    open suspend fun save(
        metadata: CredentialMetadata,
        secret: String,
    ): CredentialMetadata = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val index = loadIndexLocked().toMutableList()
            val existing = index.firstOrNull { it.id == metadata.id }
            if (existing != null) {
                requireImmutableBinding(existing, metadata)
                index.remove(existing)
            }
            index.add(metadata)
            writeEncryptedLocked(
                alias = secretAlias(metadata.id),
                plaintext = secret,
                aad = CredentialIndexCodec.aadBytesForSecret(metadata),
            )
            writeEncryptedLocked(
                alias = CredentialIndexCodec.ALIAS_METADATA_INDEX,
                plaintext = CredentialIndexCodec.encode(index),
                aad = CredentialIndexCodec.aadBytesForIndex(),
            )
            metadata
        }
    }

    /**
     * Atomically rotate an existing credential to a new record for the **same**
     * kind and immutable canonical repository.
     *
     * The old record's metadata is preserved with `status = REPLACED` and
     * `replacedById = newMetadata.id`; its encrypted secret blob is deleted so
     * stale tokens do not linger on disk.
     */
    open suspend fun replace(
        oldId: String,
        newMetadata: CredentialMetadata,
        newSecret: String,
    ): Pair<CredentialMetadata, CredentialMetadata>? = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val index = loadIndexLocked().toMutableList()
            val oldIdx = index.indexOfFirst { it.id == oldId }
            if (oldIdx < 0) return@synchronized null
            val old = index[oldIdx]
            require(old.kind == newMetadata.kind) {
                "Replacement credential kind must match the existing record."
            }
            if (old.kind == CredentialKind.GITHUB_FINE_GRAINED_PAT) {
                require(old.canonicalRepoId != null && old.canonicalRepoId == newMetadata.canonicalRepoId) {
                    "Replacement GitHub PAT must match the immutable canonical repository ID."
                }
            }
            val successor = newMetadata.copy(replacesId = old.id)
            val updatedOld = old.copy(
                status = CredentialStatus.REPLACED,
                replacedById = successor.id,
            )

            writeEncryptedLocked(
                alias = secretAlias(successor.id),
                plaintext = newSecret,
                aad = CredentialIndexCodec.aadBytesForSecret(successor),
            )
            index[oldIdx] = updatedOld
            index.removeAll { it.id == successor.id }
            index.add(successor)
            writeEncryptedLocked(
                alias = CredentialIndexCodec.ALIAS_METADATA_INDEX,
                plaintext = CredentialIndexCodec.encode(index),
                aad = CredentialIndexCodec.aadBytesForIndex(),
            )
            deleteBlobLocked(secretAlias(old.id))
            updatedOld to successor
        }
    }

    /**
     * Update metadata only (e.g. after revalidation) without touching the secret.
     * Enforces immutability of `kind` and `canonicalRepoId`.
     */
    open suspend fun updateMetadata(metadata: CredentialMetadata): CredentialMetadata =
        withContext(Dispatchers.IO) {
            synchronized(ioLock) {
                val index = loadIndexLocked().toMutableList()
                val i = index.indexOfFirst { it.id == metadata.id }
                if (i >= 0) {
                    requireImmutableBinding(index[i], metadata)
                    index[i] = metadata
                    writeEncryptedLocked(
                        alias = CredentialIndexCodec.ALIAS_METADATA_INDEX,
                        plaintext = CredentialIndexCodec.encode(index),
                        aad = CredentialIndexCodec.aadBytesForIndex(),
                    )
                }
                metadata
            }
        }

    /**
     * Narrow, explicit read of a secret. Callers must only use this to pass
     * the token to a validator or an authenticated request builder.
     */
    open suspend fun readSecret(id: String): String? = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val metadata = loadIndexLocked().firstOrNull { it.id == id } ?: return@synchronized null
            readEncryptedLocked(
                alias = secretAlias(id),
                aad = CredentialIndexCodec.aadBytesForSecret(metadata),
            )
        }
    }

    /**
     * Mark a credential revoked locally and delete its secret.
     *
     * RIR-011: this does NOT revoke the token upstream. The metadata record is
     * kept so the UI can show `REVOKED_LOCAL` and surface dashboard guidance.
     */
    open suspend fun revokeLocal(id: String): CredentialMetadata? = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val index = loadIndexLocked().toMutableList()
            val i = index.indexOfFirst { it.id == id }
            if (i < 0) return@synchronized null
            val updated = index[i].copy(status = CredentialStatus.REVOKED_LOCAL)
            index[i] = updated
            deleteBlobLocked(secretAlias(id))
            writeEncryptedLocked(
                alias = CredentialIndexCodec.ALIAS_METADATA_INDEX,
                plaintext = CredentialIndexCodec.encode(index),
                aad = CredentialIndexCodec.aadBytesForIndex(),
            )
            updated
        }
    }

    /** Hard-delete a credential record and its secret. */
    open suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val index = loadIndexLocked().toMutableList()
            val removed = index.removeAll { it.id == id }
            deleteBlobLocked(secretAlias(id))
            writeEncryptedLocked(
                alias = CredentialIndexCodec.ALIAS_METADATA_INDEX,
                plaintext = CredentialIndexCodec.encode(index),
                aad = CredentialIndexCodec.aadBytesForIndex(),
            )
            removed
        }
    }

    /** Record that the owner acknowledged the RIR-006 read-only probe gap. */
    open suspend fun acceptRir006Gap(id: String): CredentialMetadata? = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val index = loadIndexLocked().toMutableList()
            val i = index.indexOfFirst { it.id == id }
            if (i < 0) return@synchronized null
            val updated = index[i].copy(
                rir006Accepted = true,
                probeStatus = if (index[i].probeStatus == ProbeStatus.NOT_RUN) {
                    ProbeStatus.PARTIAL
                } else {
                    index[i].probeStatus
                },
            )
            index[i] = updated
            writeEncryptedLocked(
                alias = CredentialIndexCodec.ALIAS_METADATA_INDEX,
                plaintext = CredentialIndexCodec.encode(index),
                aad = CredentialIndexCodec.aadBytesForIndex(),
            )
            updated
        }
    }

    private fun requireImmutableBinding(
        existing: CredentialMetadata,
        candidate: CredentialMetadata,
    ) {
        require(existing.kind == candidate.kind) {
            "Credential kind cannot be changed after creation."
        }
        require(existing.canonicalRepoId == candidate.canonicalRepoId) {
            "Canonical repository ID cannot be changed after creation."
        }
    }

    private fun loadIndexLocked(): List<CredentialMetadata> {
        val raw = readEncryptedLocked(
            alias = CredentialIndexCodec.ALIAS_METADATA_INDEX,
            aad = CredentialIndexCodec.aadBytesForIndex(),
        ) ?: return emptyList()
        return CredentialIndexCodec.decode(raw)
    }

    private fun secretAlias(id: String): String {
        val alias = ALIAS_SECRET_PREFIX + id
        require(SAFE_ALIAS_REGEX.matches(alias)) {
            "Credential identifier contains unsupported characters."
        }
        return alias
    }

    private fun blobFile(alias: String): File = File(storeDir, alias + BLOB_SUFFIX)

    private fun deleteBlobLocked(alias: String) {
        val target = blobFile(alias)
        if (target.exists()) target.delete()
    }

    private fun writeEncryptedLocked(alias: String, plaintext: String, aad: ByteArray) {
        val key = getOrCreateMasterKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val plainBytes = plaintext.toByteArray(StandardCharsets.UTF_8)
        val iv: ByteArray
        val ciphertext = try {
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad)
            iv = cipher.iv ?: throw IOException("Cipher returned no IV.")
            if (iv.size != IV_LENGTH_BYTES) {
                throw IOException("Cipher returned an unexpected IV length.")
            }
            cipher.doFinal(plainBytes)
        } finally {
            plainBytes.fill(0)
        }

        val blob = MAGIC + iv + ciphertext
        val target = blobFile(alias)
        val temp = File(storeDir, target.name + ".tmp")
        try {
            temp.writeBytes(blob)
            temp.setReadable(true, true)
            temp.setWritable(true, true)
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) {
                    throw IOException("Could not finalize encrypted vault write.")
                }
            }
        } finally {
            if (temp.exists()) temp.delete()
            blob.fill(0)
        }
    }

    private fun readEncryptedLocked(alias: String, aad: ByteArray): String? {
        val target = blobFile(alias)
        if (!target.isFile) return null
        val blob = try {
            target.readBytes()
        } catch (_: IOException) {
            target.delete()
            return null
        }
        if (blob.size <= MAGIC.size + IV_LENGTH_BYTES ||
            !blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)
        ) {
            target.delete()
            return null
        }
        val iv = blob.copyOfRange(MAGIC.size, MAGIC.size + IV_LENGTH_BYTES)
        val ciphertext = blob.copyOfRange(MAGIC.size + IV_LENGTH_BYTES, blob.size)
        val plaintext = try {
            val key = getOrCreateMasterKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (_: GeneralSecurityException) {
            // Fail closed: remove tampered or unauthenticated ciphertext.
            target.delete()
            return null
        } catch (_: ProviderException) {
            return null
        } finally {
            blob.fill(0)
        }
        return try {
            String(plaintext, StandardCharsets.UTF_8)
        } finally {
            plaintext.fill(0)
        }
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        if (keyStore.containsAlias(KEY_ALIAS)) {
            throw IOException("RORG Keystore key exists but cannot be accessed.")
        }
        // Prefer StrongBox where the device has it, otherwise the default hardware keystore.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return generateMasterKey(strongBox = true)
            } catch (_: StrongBoxUnavailableException) {
                // Fall through to the TEE-backed key.
            }
        }
        return generateMasterKey(strongBox = false)
    }

    private fun generateMasterKey(strongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .apply {
                    if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        setIsStrongBoxBacked(true)
                    }
                }
                .build(),
        )
        return generator.generateKey()
    }
}
