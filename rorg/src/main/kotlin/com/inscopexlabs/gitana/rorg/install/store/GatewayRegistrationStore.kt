package com.inscopexlabs.gitana.rorg.install.store

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import com.inscopexlabs.gitana.rorg.auth.model.GrantStatus
import com.inscopexlabs.gitana.rorg.auth.model.TaskGrantRecord
import com.inscopexlabs.gitana.rorg.auth.store.TaskGrantCodec
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.InstallationAttempt
import com.inscopexlabs.gitana.rorg.provision.model.GatewayCredentialAssociation
import com.inscopexlabs.gitana.rorg.provision.store.GatewayAssociationCodec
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
 * Android Keystore-backed encrypted store for RORG gateway registrations,
 * resumable installation attempts, and isolated per-gateway HMAC control keys.
 *
 * Uses a dedicated Keystore alias (`rorg_gateway_store_master`) and directory
 * (`noBackupFilesDir/rorg_gateways`) completely isolated from the Phase 2
 * Credential Vault (`rorg_vault`). Never persists `kek_v1` or `bootstrapToken`.
 */
open class GatewayRegistrationStore private constructor(
    private val appContext: Context?,
    @Suppress("UNUSED_PARAMETER") testFake: Boolean,
) {
    constructor(context: Context) : this(context.applicationContext, false)

    /** Subclass constructor for pure-JVM unit-test fakes that do not touch Android storage. */
    protected constructor() : this(null, true)

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "rorg_gateway_store_master"
        const val KEY_SIZE_BITS = 256
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH_BYTES = 12
        const val TAG_LENGTH_BITS = 128
        const val BLOB_SUFFIX = ".bin"
        val MAGIC = byteArrayOf(0x52, 0x47, 0x57, 0x31) // "RGW1"
        val SAFE_ALIAS_REGEX = Regex("[A-Za-z0-9._-]+")
    }

    private val ioLock = Any()

    private val storeDir: File by lazy {
        val ctx = checkNotNull(appContext) {
            "GatewayRegistrationStore was constructed without a Context; override methods in fakes."
        }
        val dir = File(ctx.noBackupFilesDir, GatewayRegistrationCodec.STORE_DIR)
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("RORG gateway store directory could not be created.")
        }
        dir.setReadable(true, true)
        dir.setWritable(true, true)
        dir.setExecutable(true, true)
        dir
    }

    open suspend fun listRegistrations(): List<GatewayRegistration> = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            loadRegistrationsLocked().sortedByDescending { it.registeredAtEpochMs }
        }
    }

    open suspend fun getRegistration(gatewayId: String): GatewayRegistration? =
        withContext(Dispatchers.IO) {
            synchronized(ioLock) {
                loadRegistrationsLocked().firstOrNull { it.gatewayId == gatewayId }
            }
        }

    open suspend fun saveRegistration(registration: GatewayRegistration): GatewayRegistration =
        withContext(Dispatchers.IO) {
            synchronized(ioLock) {
                val list = loadRegistrationsLocked().toMutableList()
                list.removeAll { it.gatewayId == registration.gatewayId }
                list.add(registration)
                writeEncryptedLocked(
                    alias = GatewayRegistrationCodec.ALIAS_REGISTRATIONS,
                    plaintext = GatewayRegistrationCodec.encodeRegistrations(list)
                        .toByteArray(StandardCharsets.UTF_8),
                    aad = GatewayRegistrationCodec.aadForRegistrations(),
                )
                registration
            }
        }

    open suspend fun deleteRegistration(gatewayId: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val list = loadRegistrationsLocked().toMutableList()
            val existing = list.firstOrNull { it.gatewayId == gatewayId }
            val removed = list.removeAll { it.gatewayId == gatewayId }
            if (existing != null) {
                deleteBlobLocked(controlKeyAlias(existing.gatewayId, existing.controlKeyId))
            }
            if (removed) {
                val assocs = loadAssociationsLocked().toMutableList()
                if (assocs.removeAll { it.gatewayId == gatewayId }) {
                    writeEncryptedLocked(
                        alias = GatewayAssociationCodec.ALIAS_ASSOCIATIONS,
                        plaintext = GatewayAssociationCodec.encodeAssociations(assocs)
                            .toByteArray(StandardCharsets.UTF_8),
                        aad = GatewayAssociationCodec.aadForAssociations(),
                    )
                }
                val grants = loadGrantsLocked().toMutableList()
                if (grants.removeAll { it.gatewayId == gatewayId }) {
                    writeEncryptedLocked(
                        alias = TaskGrantCodec.ALIAS_GRANTS,
                        plaintext = TaskGrantCodec.encodeGrants(grants)
                            .toByteArray(StandardCharsets.UTF_8),
                        aad = TaskGrantCodec.aadForGrants(),
                    )
                }
            }
            writeEncryptedLocked(
                alias = GatewayRegistrationCodec.ALIAS_REGISTRATIONS,
                plaintext = GatewayRegistrationCodec.encodeRegistrations(list)
                    .toByteArray(StandardCharsets.UTF_8),
                aad = GatewayRegistrationCodec.aadForRegistrations(),
            )
            removed
        }
    }

    open suspend fun saveAttempt(attempt: InstallationAttempt): InstallationAttempt =
        withContext(Dispatchers.IO) {
            synchronized(ioLock) {
                val list = loadAttemptsLocked().toMutableList()
                list.removeAll { it.installationAttemptId == attempt.installationAttemptId }
                list.add(attempt)
                writeEncryptedLocked(
                    alias = GatewayRegistrationCodec.ALIAS_ATTEMPTS,
                    plaintext = GatewayRegistrationCodec.encodeAttempts(list)
                        .toByteArray(StandardCharsets.UTF_8),
                    aad = GatewayRegistrationCodec.aadForAttempts(),
                )
                attempt
            }
        }

    open suspend fun listAttempts(): List<InstallationAttempt> = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            loadAttemptsLocked().sortedByDescending { it.updatedAtEpochMs }
        }
    }

    open suspend fun getAttempt(attemptId: String): InstallationAttempt? =
        withContext(Dispatchers.IO) {
            synchronized(ioLock) {
                loadAttemptsLocked().firstOrNull { it.installationAttemptId == attemptId }
            }
        }

    open suspend fun deleteAttempt(attemptId: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val list = loadAttemptsLocked().toMutableList()
            val removed = list.removeAll { it.installationAttemptId == attemptId }
            writeEncryptedLocked(
                alias = GatewayRegistrationCodec.ALIAS_ATTEMPTS,
                plaintext = GatewayRegistrationCodec.encodeAttempts(list)
                    .toByteArray(StandardCharsets.UTF_8),
                aad = GatewayRegistrationCodec.aadForAttempts(),
            )
            removed
        }
    }

    /** Persists a gateway's 256-bit HMAC control key under AAD binding `gatewayId|controlKeyId`. */
    open suspend fun saveControlKey(
        gatewayId: String,
        controlKeyId: String,
        controlKeyBytes: ByteArray,
    ) = withContext(Dispatchers.IO) {
        require(controlKeyBytes.size == 32) { "Control key must be exactly 256 bits (32 bytes)." }
        synchronized(ioLock) {
            writeEncryptedLocked(
                alias = controlKeyAlias(gatewayId, controlKeyId),
                plaintext = controlKeyBytes.copyOf(),
                aad = GatewayRegistrationCodec.aadForControlKey(gatewayId, controlKeyId),
            )
        }
    }

    /** Returns a copy of the decrypted HMAC control key bytes. Callers should zero it after use. */
    open suspend fun readControlKey(
        gatewayId: String,
        controlKeyId: String,
    ): ByteArray? = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            readEncryptedLocked(
                alias = controlKeyAlias(gatewayId, controlKeyId),
                aad = GatewayRegistrationCodec.aadForControlKey(gatewayId, controlKeyId),
            )
        }
    }

    open suspend fun deleteControlKey(gatewayId: String, controlKeyId: String) =
        withContext(Dispatchers.IO) {
            synchronized(ioLock) {
                deleteBlobLocked(controlKeyAlias(gatewayId, controlKeyId))
            }
        }

    open suspend fun listAssociations(gatewayId: String? = null): List<GatewayCredentialAssociation> =
        withContext(Dispatchers.IO) {
            synchronized(ioLock) {
                val all = loadAssociationsLocked()
                val filtered = if (gatewayId != null) all.filter { it.gatewayId == gatewayId } else all
                filtered.sortedByDescending { it.createdAtEpochMs }
            }
        }

    open suspend fun getAssociation(
        gatewayId: String,
        credentialId: String,
    ): GatewayCredentialAssociation? = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            loadAssociationsLocked().firstOrNull {
                it.gatewayId == gatewayId && it.credentialId == credentialId
            }
        }
    }

    /**
     * Persists a credential-to-gateway association (`P5.4`).
     * Enforces immutability of `canonicalRepoId` for an existing `(gatewayId, credentialId)`.
     */
    open suspend fun saveAssociation(
        association: GatewayCredentialAssociation,
    ): GatewayCredentialAssociation = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val list = loadAssociationsLocked().toMutableList()
            val existing = list.firstOrNull {
                it.gatewayId == association.gatewayId && it.credentialId == association.credentialId
            }
            if (existing != null) {
                require(existing.canonicalRepoId == association.canonicalRepoId) {
                    "Cannot reassign gateway credential association to a different repository."
                }
                list.remove(existing)
            }
            list.add(association)
            writeEncryptedLocked(
                alias = GatewayAssociationCodec.ALIAS_ASSOCIATIONS,
                plaintext = GatewayAssociationCodec.encodeAssociations(list)
                    .toByteArray(StandardCharsets.UTF_8),
                aad = GatewayAssociationCodec.aadForAssociations(),
            )
            association
        }
    }

    open suspend fun deleteAssociation(gatewayId: String, credentialId: String): Boolean =
        withContext(Dispatchers.IO) {
            synchronized(ioLock) {
                val list = loadAssociationsLocked().toMutableList()
                val removed = list.removeAll {
                    it.gatewayId == gatewayId && it.credentialId == credentialId
                }
                if (removed) {
                    writeEncryptedLocked(
                        alias = GatewayAssociationCodec.ALIAS_ASSOCIATIONS,
                        plaintext = GatewayAssociationCodec.encodeAssociations(list)
                            .toByteArray(StandardCharsets.UTF_8),
                        aad = GatewayAssociationCodec.aadForAssociations(),
                    )
                }
                removed
            }
        }

    open suspend fun deleteAssociationsForGateway(gatewayId: String): Int =
        withContext(Dispatchers.IO) {
            synchronized(ioLock) {
                val list = loadAssociationsLocked().toMutableList()
                val before = list.size
                list.removeAll { it.gatewayId == gatewayId }
                val removedCount = before - list.size
                if (removedCount > 0) {
                    writeEncryptedLocked(
                        alias = GatewayAssociationCodec.ALIAS_ASSOCIATIONS,
                        plaintext = GatewayAssociationCodec.encodeAssociations(list)
                            .toByteArray(StandardCharsets.UTF_8),
                        aad = GatewayAssociationCodec.aadForAssociations(),
                    )
                }
                removedCount
            }
        }

    open suspend fun listGrants(
        taskId: String? = null,
        gatewayId: String? = null,
    ): List<TaskGrantRecord> = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            loadGrantsLocked()
                .filter { g ->
                    (taskId == null || g.taskId == taskId) &&
                        (gatewayId == null || g.gatewayId == gatewayId)
                }
                .sortedByDescending { it.createdAtIso }
        }
    }

    open suspend fun getGrant(grantId: String): TaskGrantRecord? = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            loadGrantsLocked().firstOrNull { it.grantId == grantId }
        }
    }

    open suspend fun saveGrant(grant: TaskGrantRecord): TaskGrantRecord = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val list = loadGrantsLocked().toMutableList()
            list.removeAll { it.grantId == grant.grantId }
            list.add(grant)
            writeEncryptedLocked(
                alias = TaskGrantCodec.ALIAS_GRANTS,
                plaintext = TaskGrantCodec.encodeGrants(list)
                    .toByteArray(StandardCharsets.UTF_8),
                aad = TaskGrantCodec.aadForGrants(),
            )
            grant
        }
    }

    open suspend fun deleteGrant(grantId: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val list = loadGrantsLocked().toMutableList()
            val removed = list.removeAll { it.grantId == grantId }
            if (removed) {
                writeEncryptedLocked(
                    alias = TaskGrantCodec.ALIAS_GRANTS,
                    plaintext = TaskGrantCodec.encodeGrants(list)
                        .toByteArray(StandardCharsets.UTF_8),
                    aad = TaskGrantCodec.aadForGrants(),
                )
            }
            removed
        }
    }

    open suspend fun deleteGrantsForGateway(gatewayId: String): Int = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val list = loadGrantsLocked().toMutableList()
            val before = list.size
            list.removeAll { it.gatewayId == gatewayId }
            val removedCount = before - list.size
            if (removedCount > 0) {
                writeEncryptedLocked(
                    alias = TaskGrantCodec.ALIAS_GRANTS,
                    plaintext = TaskGrantCodec.encodeGrants(list)
                        .toByteArray(StandardCharsets.UTF_8),
                    aad = TaskGrantCodec.aadForGrants(),
                )
            }
            removedCount
        }
    }

    /** Marks local grant metadata REVOKED when the bound credential is revoked or rotated. */
    open suspend fun revokeLocalGrantsForCredential(
        gatewayId: String,
        credentialId: String,
        onlyBelowVersion: Int? = null,
    ): Int = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            val list = loadGrantsLocked().toMutableList()
            var count = 0
            for (i in list.indices) {
                val g = list[i]
                val versionMatch = onlyBelowVersion == null || (g.credentialVersion ?: 0) < onlyBelowVersion
                val activeOrSuspended = g.status == GrantStatus.ACTIVE || g.status == GrantStatus.SUSPENDED ||
                    g.revocationPendingSync
                if (g.gatewayId == gatewayId && g.credentialId == credentialId && versionMatch && activeOrSuspended) {
                    list[i] = g.copy(status = GrantStatus.REVOKED, revocationPendingSync = false)
                    count++
                }
            }
            if (count > 0) {
                writeEncryptedLocked(
                    alias = TaskGrantCodec.ALIAS_GRANTS,
                    plaintext = TaskGrantCodec.encodeGrants(list)
                        .toByteArray(StandardCharsets.UTF_8),
                    aad = TaskGrantCodec.aadForGrants(),
                )
            }
            count
        }
    }

    /** Queues revocation of the grants of a credential whose own revocation is not yet confirmed. */
    open suspend fun markGrantsPendingForCredential(gatewayId: String, credentialId: String) {
        listGrants(gatewayId = gatewayId)
            .filter {
                it.credentialId == credentialId &&
                    (it.status == GrantStatus.ACTIVE || it.status == GrantStatus.SUSPENDED)
            }
            .forEach {
                saveGrant(
                    it.copy(
                        status = GrantStatus.REVOKED,
                        revocationPendingSync = true,
                        suspensionPendingSync = false,
                    ),
                )
            }
    }

    private fun loadGrantsLocked(): List<TaskGrantRecord> {
        val raw = readEncryptedLocked(
            alias = TaskGrantCodec.ALIAS_GRANTS,
            aad = TaskGrantCodec.aadForGrants(),
        ) ?: return emptyList()
        return try {
            TaskGrantCodec.decodeGrants(String(raw, StandardCharsets.UTF_8))
        } finally {
            raw.fill(0)
        }
    }

    private fun loadAssociationsLocked(): List<GatewayCredentialAssociation> {
        val raw = readEncryptedLocked(
            alias = GatewayAssociationCodec.ALIAS_ASSOCIATIONS,
            aad = GatewayAssociationCodec.aadForAssociations(),
        ) ?: return emptyList()
        return try {
            GatewayAssociationCodec.decodeAssociations(String(raw, StandardCharsets.UTF_8))
        } finally {
            raw.fill(0)
        }
    }

    private fun loadRegistrationsLocked(): List<GatewayRegistration> {
        val raw = readEncryptedLocked(
            alias = GatewayRegistrationCodec.ALIAS_REGISTRATIONS,
            aad = GatewayRegistrationCodec.aadForRegistrations(),
        ) ?: return emptyList()
        return try {
            GatewayRegistrationCodec.decodeRegistrations(String(raw, StandardCharsets.UTF_8))
        } finally {
            raw.fill(0)
        }
    }

    private fun loadAttemptsLocked(): List<InstallationAttempt> {
        val raw = readEncryptedLocked(
            alias = GatewayRegistrationCodec.ALIAS_ATTEMPTS,
            aad = GatewayRegistrationCodec.aadForAttempts(),
        ) ?: return emptyList()
        return try {
            GatewayRegistrationCodec.decodeAttempts(String(raw, StandardCharsets.UTF_8))
        } finally {
            raw.fill(0)
        }
    }

    private fun controlKeyAlias(gatewayId: String, controlKeyId: String): String {
        val alias = "${GatewayRegistrationCodec.ALIAS_CONTROL_KEY_PREFIX}${gatewayId}_$controlKeyId"
        require(SAFE_ALIAS_REGEX.matches(alias)) {
            "Gateway or control key identifier contains unsupported characters."
        }
        return alias
    }

    private fun blobFile(alias: String): File = File(storeDir, alias + BLOB_SUFFIX)

    private fun deleteBlobLocked(alias: String) {
        val target = blobFile(alias)
        if (target.exists()) target.delete()
    }

    private fun writeEncryptedLocked(alias: String, plaintext: ByteArray, aad: ByteArray) {
        val key = getOrCreateMasterKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val iv: ByteArray
        val ciphertext = try {
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad)
            iv = cipher.iv ?: throw IOException("Cipher returned no IV.")
            if (iv.size != IV_LENGTH_BYTES) {
                throw IOException("Cipher returned an unexpected IV length.")
            }
            cipher.doFinal(plaintext)
        } finally {
            plaintext.fill(0)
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
                    throw IOException("Could not finalize encrypted gateway store write.")
                }
            }
        } finally {
            if (temp.exists()) temp.delete()
            blob.fill(0)
        }
    }

    private fun readEncryptedLocked(alias: String, aad: ByteArray): ByteArray? {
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
        return try {
            val key = getOrCreateMasterKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (_: GeneralSecurityException) {
            // Fail closed: remove tampered or unauthenticated ciphertext.
            target.delete()
            null
        } catch (_: ProviderException) {
            null
        } finally {
            blob.fill(0)
        }
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        if (keyStore.containsAlias(KEY_ALIAS)) {
            throw IOException("RORG gateway Keystore key exists but cannot be accessed.")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return generateMasterKey(strongBox = true)
            } catch (_: StrongBoxUnavailableException) {
                // Fall through to TEE-backed key.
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
