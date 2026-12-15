package com.inscopexlabs.gitana.bbranch.github

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistentGitHubTokenSourceTest {

    private class FakeSecureTokenStore : SecureTokenStore {
        var readResult: TokenReadResult = TokenReadResult.Absent
        var readGate: CompletableDeferred<Unit>? = null
        var writeResult: TokenWriteResult = TokenWriteResult.Saved
        var deleteResult: TokenDeleteResult = TokenDeleteResult.Deleted
        var writeCalls: Int = 0
        var deleteCalls: Int = 0
        var lastWrittenToken: String? = null

        override suspend fun read(): TokenReadResult {
            readGate?.await()
            return readResult
        }

        override suspend fun write(token: String): TokenWriteResult {
            writeCalls += 1
            if (writeResult is TokenWriteResult.Saved) {
                lastWrittenToken = token
                readResult = TokenReadResult.Present(token)
            }
            return writeResult
        }

        override suspend fun delete(): TokenDeleteResult {
            deleteCalls += 1
            if (deleteResult is TokenDeleteResult.Deleted) {
                lastWrittenToken = null
                readResult = TokenReadResult.Absent
            }
            return deleteResult
        }
    }

    @Test
    fun `load transitions from LOADING to SAVED_AVAILABLE and updates currentToken`() = runTest {
        val store = FakeSecureTokenStore().apply {
            readResult = TokenReadResult.Present("ghp_saved_token")
        }
        val source = PersistentGitHubTokenSource(store)
        assertEquals(CredentialStatus.LOADING, source.status.value)
        assertNull(source.currentToken())

        source.load()

        assertEquals(CredentialStatus.SAVED_AVAILABLE, source.status.value)
        assertTrue(source.hasSavedToken.value)
        assertEquals("ghp_saved_token", source.currentToken())
    }

    @Test
    fun `load handles Absent and Unreadable fail-closed states`() = runTest {
        val absentStore = FakeSecureTokenStore().apply { readResult = TokenReadResult.Absent }
        val absentSource = PersistentGitHubTokenSource(absentStore)
        absentSource.load()
        assertEquals(CredentialStatus.NO_SAVED_TOKEN, absentSource.status.value)
        assertFalse(absentSource.hasSavedToken.value)
        assertNull(absentSource.currentToken())

        val corruptStore = FakeSecureTokenStore().apply {
            readResult = TokenReadResult.Unreadable(TokenUnreadableReason.KEY_INVALIDATED, "Key invalidated")
        }
        val corruptSource = PersistentGitHubTokenSource(corruptStore)
        corruptSource.load()
        assertEquals(CredentialStatus.UNREADABLE, corruptSource.status.value)
        assertEquals("Key invalidated", corruptSource.statusMessage.value)
        assertFalse(corruptSource.hasSavedToken.value)
        assertNull(corruptSource.currentToken())
    }

    @Test
    fun `setToken updates memory only and blank override preserves saved token`() = runTest {
        val store = FakeSecureTokenStore().apply {
            readResult = TokenReadResult.Present("ghp_saved")
        }
        val source = PersistentGitHubTokenSource(store)
        source.load()

        source.setToken("ghp_session_override")
        assertEquals("ghp_session_override", source.currentToken())
        assertEquals(0, store.writeCalls)
        assertEquals(0, store.deleteCalls)

        source.setToken("")
        assertEquals("ghp_saved", source.currentToken())
        assertEquals(0, store.deleteCalls)
    }

    @Test
    fun `load completion never overwrites unsaved override typed during startup`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = FakeSecureTokenStore().apply {
            readGate = gate
            readResult = TokenReadResult.Present("ghp_disk_old")
        }
        val source = PersistentGitHubTokenSource(store)

        val job = launch { source.load() }
        source.setToken("ghp_typed_early")
        gate.complete(Unit)
        job.join()

        assertEquals(CredentialStatus.SAVED_AVAILABLE, source.status.value)
        assertEquals("ghp_typed_early", source.currentToken())
    }

    @Test
    fun `saveCurrent persists token and failed replacement preserves prior saved token`() = runTest {
        val store = FakeSecureTokenStore()
        val source = PersistentGitHubTokenSource(store)
        source.load()

        source.setToken("ghp_first")
        assertEquals(TokenWriteResult.Saved, source.saveCurrent())
        assertEquals(CredentialStatus.SAVED_AVAILABLE, source.status.value)
        assertEquals("ghp_first", source.currentToken())
        assertEquals("ghp_first", store.lastWrittenToken)

        source.setToken("ghp_second_fails")
        store.writeResult = TokenWriteResult.Failed("Keystore unavailable", keyUnavailable = true)
        val failed = source.saveCurrent()
        assertTrue(failed is TokenWriteResult.Failed)
        assertEquals(CredentialStatus.SAVED_AVAILABLE, source.status.value)
        assertTrue(source.hasSavedToken.value)
        assertEquals("ghp_first", store.lastWrittenToken)
    }

    @Test
    fun `forget deletes persisted record and clears active tokens`() = runTest {
        val store = FakeSecureTokenStore().apply {
            readResult = TokenReadResult.Present("ghp_saved")
        }
        val source = PersistentGitHubTokenSource(store)
        source.load()
        source.setToken("ghp_override")

        assertEquals(TokenDeleteResult.Deleted, source.forget())

        assertEquals(CredentialStatus.NO_SAVED_TOKEN, source.status.value)
        assertFalse(source.hasSavedToken.value)
        assertNull(source.currentToken())
        assertEquals(1, store.deleteCalls)
    }

    @Test
    fun `markRejectedByGitHub preserves stored credential until replaced or cleared`() = runTest {
        val store = FakeSecureTokenStore().apply {
            readResult = TokenReadResult.Present("ghp_revoked_on_server")
        }
        val source = PersistentGitHubTokenSource(store)
        source.load()

        source.markRejectedByGitHub("GitHub rejected credential")
        assertEquals(CredentialStatus.REJECTED_BY_GITHUB, source.status.value)
        assertTrue(source.hasSavedToken.value)
        assertEquals(0, store.deleteCalls)

        source.clearRejectedState()
        assertEquals(CredentialStatus.SAVED_AVAILABLE, source.status.value)
    }

    @Test
    fun `toString redacts active and saved tokens`() = runTest {
        val store = FakeSecureTokenStore().apply {
            readResult = TokenReadResult.Present("ghp_synthetic_secret_123")
        }
        val source = PersistentGitHubTokenSource(store)
        source.load()
        source.setToken("ghp_synthetic_override_456")

        val text = source.toString()
        assertFalse(text.contains("ghp_synthetic_secret_123"))
        assertFalse(text.contains("ghp_synthetic_override_456"))
    }
}
