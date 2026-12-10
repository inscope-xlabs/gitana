package com.inscopexlabs.gitana.gitbridge.vault

import com.inscopexlabs.gitana.gitbridge.contracts.credential.CredentialClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RelayDeviceCredentialManagerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun newManagers(): Pair<RelayDeviceCredentialManager, KeystoreCredentialVault> {
        val vault = KeystoreCredentialVault(CipherBlobStore(FakeKeyProvider(), temporaryFolder.newFolder("vault")))
        return RelayDeviceCredentialManager(vault) to vault
    }

    @Test
    fun `provision stores the credential encrypted at rest and it verifies`() {
        val (manager, vault) = newManagers()
        val secret = "relay_device_secret".toCharArray()
        manager.provision(secret)
        assertTrue(manager.isProvisioned())
        assertTrue(vault.verify(CredentialClass.RELAY_DEVICE, secret))
        // The plaintext must not be in the stored blob.
        val blob = String(
            temporaryFolder.root.resolve("vault/RELAY_DEVICE.bin").readBytes(),
            Charsets.ISO_8859_1,
        )
        assertFalse(blob.contains("relay_device_secret"))
    }

    @Test
    fun `provision rejects an empty secret`() {
        val (manager, _) = newManagers()
        try {
            manager.provision(CharArray(0))
            throw AssertionError("expected empty secret to be rejected")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun `provisionGenerated stores a random credential and returns it once`() {
        val (manager, vault) = newManagers()
        val secret = manager.provisionGenerated().use { it.copyOf() }
        assertTrue(secret.isNotEmpty())
        assertTrue(vault.verify(CredentialClass.RELAY_DEVICE, secret))
    }

    @Test
    fun `rotate replaces the credential so the old one stops verifying`() {
        val (manager, vault) = newManagers()
        val first = manager.provisionGenerated().use { it.copyOf() }
        val second = manager.rotate().use { it.copyOf() }
        assertFalse(first.contentEquals(second))
        assertFalse(vault.verify(CredentialClass.RELAY_DEVICE, first))
        assertTrue(vault.verify(CredentialClass.RELAY_DEVICE, second))
    }

    @Test
    fun `revoke removes the credential and verification fails closed`() {
        val (manager, vault) = newManagers()
        val secret = manager.provisionGenerated().use { it.copyOf() }
        manager.revoke()
        assertFalse(manager.isProvisioned())
        assertFalse(vault.verify(CredentialClass.RELAY_DEVICE, secret))
    }

    @Test
    fun `a provisioned secret round-trips through storage into a fresh vault`() {
        val (manager, _) = newManagers()
        val secret = "relay_device_secret".toCharArray()
        manager.provision(secret)
        // A brand-new vault over the same directory reads the same ciphertext back.
        val reopened = KeystoreCredentialVault(
            CipherBlobStore(FakeKeyProvider(), temporaryFolder.root.resolve("vault")),
        )
        assertTrue(reopened.verify(CredentialClass.RELAY_DEVICE, secret))
    }

    @Test
    fun `toString never exposes the credential`() {
        val (manager, _) = newManagers()
        val secret = manager.provisionGenerated().use { it.copyOf() }
        assertFalse(manager.toString().contains(secret.concatToString()))
    }
}

    @Test
    fun `verifier is null when no credential is provisioned`() {
        val (manager, _) = newManagers()
        assertEquals(null, manager.verifier())
    }

    @Test
    fun `verifier matches worker credentialVerifier for a fixed vector`() {
        // Credential is base64url of 32 bytes of 0x01. Hash must match
        // base64url(SHA-256(UTF-8 of that string)) as computed by the Worker
        // (relay/worker/src/registry.ts credentialVerifier).
        val credential = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE"
        val expectedVerifier = "VtX6czP210fbQsI5QH5dpMMvTHnzXQkrE0_TWkAtnFw"
        assertEquals(
            expectedVerifier,
            RelayDeviceCredentialManager.credentialVerifierOf(credential.toCharArray()),
        )
        val (manager, _) = newManagers()
        manager.provision(credential.toCharArray())
        assertEquals(expectedVerifier, manager.verifier())
    }

    @Test
    fun `verifier never equals the credential itself`() {
        val (manager, _) = newManagers()
        val secret = manager.provisionGenerated().use { it.copyOf() }
        val v = manager.verifier()
        assertTrue(v != null && v!!.length == 43)
        assertFalse(v == secret.concatToString())
    }
}
