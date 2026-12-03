package com.inscopexlabs.gitana.gitbridge.storage.policy

import androidx.datastore.core.CorruptionException
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Standard 2, Stage 5 evidence for [PolicyDataStore] failure mapping and cancellation (B11). */
@OptIn(ExperimentalCoroutinesApi::class)
class PolicyDataStoreStage5B11Test {

    private class FakeSnapshotStore(
        var raw: String? = null,
        var onRead: suspend () -> Unit = {},
        var onWrite: suspend () -> Unit = {},
    ) : PolicySnapshotStore {
        override suspend fun readRaw(): String? {
            onRead()
            return raw
        }

        override suspend fun writeRaw(encoded: String) {
            onWrite()
            raw = encoded
        }
    }

    private fun failureCode(result: PolicyConfigLoadResult): ErrorCode =
        (result as PolicyConfigLoadResult.Failed).errorCode

    @Test
    fun `read failures map to typed results`() = runTest(UnconfinedTestDispatcher()) {
        val backing = FakeSnapshotStore(onRead = { throw IOException("disk") })
        assertEquals(ErrorCode.INTERNAL, failureCode(PolicyDataStore(backing).load()))

        backing.onRead = { throw CorruptionException("bad file") }
        assertEquals(ErrorCode.VALIDATION_FAILED, failureCode(PolicyDataStore(backing).load()))
    }

    @Test
    fun `a failed write is reported and persists nothing`() = runTest(UnconfinedTestDispatcher()) {
        val backing = FakeSnapshotStore(onWrite = { throw IOException("disk full") })

        val result = PolicyDataStore(backing).save(PolicyConfig.default().withChanges())

        assertEquals(ErrorCode.INTERNAL, failureCode(result))
        assertNull(backing.raw)
    }

    @Test
    fun `a corrupt payload is never overwritten by a save`() = runTest(UnconfinedTestDispatcher()) {
        val backing = FakeSnapshotStore(raw = "not a policy")

        val result = PolicyDataStore(backing).save(PolicyConfig.default().withChanges())

        assertEquals(ErrorCode.VALIDATION_FAILED, failureCode(result))
        assertEquals("not a policy", backing.raw)
    }

    @Test
    fun `a cancelled load propagates and releases the store`() = runTest(UnconfinedTestDispatcher()) {
        val backing = FakeSnapshotStore(onRead = { CompletableDeferred<Unit>().await() })
        val store = PolicyDataStore(backing)
        var returned: PolicyConfigLoadResult? = null
        val job = launch { returned = store.load() }

        job.cancel()
        job.join()
        backing.onRead = {}

        assertNull(returned)
        assertTrue(store.load() is PolicyConfigLoadResult.Ok)
    }
}
