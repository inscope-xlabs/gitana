package com.inscopexlabs.gitana.gitbridge.vault

import java.security.KeyStore
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

/** Supplies the AES key used to encrypt secrets at rest. */
interface VaultKeyProvider {
    /** Returns the existing key, creating it on first use. */
    fun getOrCreateKey(): SecretKey
}

/**
 * Creates and retrieves the Android Keystore AES-256-GCM key used to encrypt secrets
 * (spec 6.1, RTB-30). The key never leaves the Keystore: it is non-exportable and no
 * user-authentication requirement is set, so background approval and relay work that
 * runs without a device unlock can still decrypt credentials.
 *
 * Standard 1 – Stage 3: a missing, invalidated or unusable Keystore entry surfaces as a
 *                       [VaultKeyUnavailableException] instead of a raw platform error,
 *                       so the vault fails closed with a sanitized cause chain.
 * Standard 2 – Stage 4: stateless key lookup/creation; zero global contexts or Activity refs.
 * Standard 2 – Stage 5: decoupled behind [VaultKeyProvider] with injectable [alias] so unit and
 *                       graph tests swap in an in-process AES key cleanly.
 *
 * Keystore behaviour itself is pure device validation and stays open for G5.
 */
class KeystoreKeyProvider(
    private val alias: String = DEFAULT_ALIAS,
) : VaultKeyProvider {

    override fun getOrCreateKey(): SecretKey {
        val keyStore = try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        } catch (e: KeyStoreException) {
            throw VaultKeyUnavailableException("Android Keystore is unavailable.", e)
        }
        try {
            (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        } catch (e: Exception) {
            // Unrecoverable key, provider failure or invalidated entry: create a new key
            // only if the alias is genuinely absent, otherwise fail closed.
            if (keyStore.containsAlias(alias)) {
                throw VaultKeyUnavailableException("Keystore key exists but is unusable.", e)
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
        } catch (e: ProviderException) {
            throw VaultKeyUnavailableException("Keystore key generation failed.", e)
        } catch (e: java.security.GeneralSecurityException) {
            throw VaultKeyUnavailableException("Keystore key generation failed.", e)
        }
    }

    companion object {
        const val DEFAULT_ALIAS = "gitana_vault_master"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_SIZE_BITS = 256
    }
}

/** The Keystore-backed key could not be created or read; no secret is at risk. */
class VaultKeyUnavailableException(message: String, cause: Throwable) : VaultException(message, cause)
