package com.inscopexlabs.gitana.gitbridge.di

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.RequestRecord
import com.inscopexlabs.gitana.gitbridge.storage.BridgeDatabase
import com.inscopexlabs.gitana.gitbridge.storage.policy.AndroidPolicySnapshotStore
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Standard 2, Stage 4 evidence for the persistence lifecycle owned by [BridgeGraph] (B11). */
@RunWith(AndroidJUnit4::class)
// A plain Application, so this test's graph is the only owner of the DataStore file.
@Config(sdk = [34], application = Application::class)
class BridgeGraphLifecycleB11Test {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPersistedStorage() {
        context.deleteDatabase(BridgeDatabase.DEFAULT_DB_NAME)
        AndroidPolicySnapshotStore.storageFile(context).delete()
    }

    @Test
    fun `close waits for cancellation cleanup before closing the request store`() = runBlocking<Unit> {
        val first = BridgeGraph(context)
        first.serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    delay(50L)
                    first.requestStore.insert(
                        RequestRecord(requestId = "req-cleanup", state = RequestState.CANCELLED, createdAtMillis = 1L),
                    )
                }
            }
        }
        first.close()

        val second = BridgeGraph(context)
        try {
            assertNotNull(second.requestStore.find("req-cleanup"))
        } finally {
            second.close()
        }
    }

    @Test
    fun `a save whose caller is cancelled leaves persisted and active policy the same`() = runBlocking<Unit> {
        val graph = BridgeGraph(context)
        try {
            val allowed = PolicyConfig.default().withChanges(
                repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("example-org/sandbox"))),
            )
            val job = launch(start = CoroutineStart.UNDISPATCHED) { graph.savePolicyConfig(allowed) }
            job.cancel()
            job.join()

            val persisted = (graph.loadPolicyConfig() as PolicyConfigLoadResult.Ok).config
            assertEquals(1L, persisted.version)
            assertEquals(persisted.version, graph.currentPolicyConfig().version)
        } finally {
            graph.close()
        }
    }
}
