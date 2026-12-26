package com.inscopexlabs.gitana.rorg.store

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.model.CredentialMetadata
import com.inscopexlabs.gitana.rorg.model.CredentialStatus
import com.inscopexlabs.gitana.rorg.model.ProbeStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Encrypted, on-device credential store for the RORG vault.
 *
 * Secrets (token strings) are stored only inside [EncryptedSharedPreferences],
 * which is backed by the Android Keystore (AES-256-GCM). Metadata is stored in
 * the same encrypted container as JSON so that the whole record is protected
 * at rest.
 *
 * The store never logs secrets and never exposes a secret outside of an
 * explicit, narrow [readSecret] call.
 *
 * RIR-011 — local revoke limitation
 * ---------------------------------
 * [revokeLocal] deletes the secret from this device and marks the record
 * REVOKED_LOCAL. It does *not* call any provider API. The owner must revoke
 * the token at the provider (e.g. the Cloudflare dashboard) for it to become
 * unusable elsewhere.
 */
class CredentialStore(context: Context) {

    private companion object {
        const val PREFS_FILE = "rorg_credential_vault"
        const val KEY_METADATA_INDEX = "rorg.metadata.index"
        const val KEY_SECRET_PREFIX = "rorg.secret."
    }

    private val appContext = context.applicationContext

    private val masterKey: MasterKey by lazy {
        MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
    }

    private val prefs: SharedPreferences by lazy {
        EncryptedSharedPreferences.create(
            appContext,
            PREFS_FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Read all credential metadata, newest first. */
    suspend fun listMetadata(): List<CredentialMetadata> = withContext(Dispatchers.IO) {
        loadIndex().sortedByDescending { it.createdAtEpochMs }
    }

    /** Read a single metadata record by id, or null if absent. */
    suspend fun getMetadata(id: String): CredentialMetadata? = withContext(Dispatchers.IO) {
        loadIndex().firstOrNull { it.id == id }
    }

    /**
     * Persist a new credential. The secret is written under its own encrypted
     * key; metadata is written to the encrypted index.
     */
    suspend fun save(
        metadata: CredentialMetadata,
        secret: String
    ): CredentialMetadata = withContext(Dispatchers.IO) {
        val index = loadIndex().toMutableList()
        index.removeAll { it.id == metadata.id }
        index.add(metadata)
        prefs.edit()
            .putString(KEY_SECRET_PREFIX + metadata.id, secret)
            .putString(KEY_METADATA_INDEX, json.encodeToString(index))
            .apply()
        metadata
    }

    /** Update metadata only (e.g. after a probe) without touching the secret. */
    suspend fun updateMetadata(metadata: CredentialMetadata): CredentialMetadata =
        withContext(Dispatchers.IO) {
            val index = loadIndex().toMutableList()
            val i = index.indexOfFirst { it.id == metadata.id }
            if (i >= 0) {
                index[i] = metadata
                prefs.edit()
                    .putString(KEY_METADATA_INDEX, json.encodeToString(index))
                    .apply()
            }
            metadata
        }

    /**
     * Narrow, explicit read of a secret. Callers must only use this to pass
     * the token to a validator or an authenticated request builder.
     */
    suspend fun readSecret(id: String): String? = withContext(Dispatchers.IO) {
        prefs.getString(KEY_SECRET_PREFIX + id, null)
    }

    /**
     * Mark a credential revoked locally and delete its secret.
     *
     * RIR-011: this does NOT revoke the token upstream. The metadata record is
     * kept so the UI can show REVOKED_LOCAL and surface dashboard guidance.
     */
    suspend fun revokeLocal(id: String): CredentialMetadata? = withContext(Dispatchers.IO) {
        val index = loadIndex().toMutableList()
        val i = index.indexOfFirst { it.id == id }
        if (i < 0) return@withContext null
        val updated = index[i].copy(status = CredentialStatus.REVOKED_LOCAL)
        index[i] = updated
        prefs.edit()
            .remove(KEY_SECRET_PREFIX + id)
            .putString(KEY_METADATA_INDEX, json.encodeToString(index))
            .apply()
        updated
    }

    /** Hard-delete a credential record and its secret. */
    suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        val index = loadIndex().toMutableList()
        val removed = index.removeAll { it.id == id }
        prefs.edit()
            .remove(KEY_SECRET_PREFIX + id)
            .putString(KEY_METADATA_INDEX, json.encodeToString(index))
            .apply()
        removed
    }

    /** Record that the owner accepted the RIR-006 read-only probe gap. */
    suspend fun acceptRir006Gap(id: String): CredentialMetadata? = withContext(Dispatchers.IO) {
        val index = loadIndex().toMutableList()
        val i = index.indexOfFirst { it.id == id }
        if (i < 0) return@withContext null
        val updated = index[i].copy(
            rir006Accepted = true,
            probeStatus = ProbeStatus.PARTIAL
        )
        index[i] = updated
        prefs.edit()
            .putString(KEY_METADATA_INDEX, json.encodeToString(index))
            .apply()
        updated
    }

    private fun loadIndex(): List<CredentialMetadata> {
        val raw = prefs.getString(KEY_METADATA_INDEX, null) ?: return emptyList()
        return try {
            json.decodeFromString<List<CredentialMetadata>>(raw)
        } catch (e: Exception) {
            emptyList()
        }
    }
}