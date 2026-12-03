package com.inscopexlabs.gitana.gitbridge.core.ports

import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Standard 2, Stage 4 evidence for the cancellation contract of [RequestStorePort] (B11). */
@OptIn(ExperimentalCoroutinesApi::class)
class AtomicStorageStepB11Test {

    @Test
    fun `a cancelled caller never starts a storage operation`() = runTest(UnconfinedTestDispatcher()) {
        val store = InMemoryRequestStore()

        launch {
            currentCoroutineContext().cancel()
            store.insert(RequestRecord(requestId = "never", state = RequestState.RECEIVED, createdAtMillis = 1L))
        }.join()

        assertNull(store.find("never"))
    }

    @Test
    fun `a started step returns its result and cancellation lands at the next suspension`() =
        runTest(UnconfinedTestDispatcher()) {
            val release = CompletableDeferred<Unit>()
            var result: String? = null
            var continued = false
            val job = launch {
                result = atomicStorageStep {
                    release.await()
                    "committed"
                }
                yield()
                continued = true
            }

            job.cancel()
            release.complete(Unit)
            job.join()

            assertEquals("committed", result)
            assertFalse(continued)
        }
}
