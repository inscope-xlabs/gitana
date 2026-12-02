package com.inscopexlabs.gitana.gitbridge.storage.policy

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.policy.AllowListDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchProtectionLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRule
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRules
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPathRule
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPaths
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectionMode
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AndroidPolicyDataStoreTest {

    @Test
    fun `DataStore policy persists across AndroidPolicySnapshotStore recreation and enforces CAS conflicts`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val file = File(context.filesDir, "b11_policy_${System.nanoTime()}.preferences_pb")

            val writerBacking = AndroidPolicySnapshotStore.create(file)
            val v1 = try {
                val writer = PolicyDataStore(writerBacking)
                val initial = (writer.load() as PolicyConfigLoadResult.Ok).config
                assertEquals(0L, initial.version)

                val next = initial.withChanges(
                    repositoryAllowList = RepositoryAllowList(
                        listOf(RepositoryAllowListEntry("Example-Org/Sandbox", note = "Primary")),
                    ),
                    protectedPaths = ProtectedPaths(
                        rules = ProtectedPaths.DEFAULT_RULES + ProtectedPathRule("secrets/**", "Locked", ProtectionMode.BLOCKED),
                    ),
                    branchRules = BranchRules(
                        rules = BranchRules.DEFAULT_RULES + BranchRule("release/*", BranchProtectionLevel.REQUIRES_APPROVAL, "Release review"),
                    ),
                    now = Instant.ofEpochMilli(1_700_000_000_000L),
                )
                assertTrue(writer.save(next) is PolicyConfigLoadResult.Ok)

                // Stale write must fail with POLICY_DENIED.
                val stale = initial.withChanges(
                    repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("Other/Repo"))),
                )
                val conflict = writer.save(stale)
                assertTrue(conflict is PolicyConfigLoadResult.Failed)
                assertEquals(ErrorCode.POLICY_DENIED, (conflict as PolicyConfigLoadResult.Failed).errorCode)
                next
            } finally {
                writerBacking.close()
            }

            // Reopen from disk to prove DataStore protobuf persistence.
            val readerBacking = AndroidPolicySnapshotStore.create(file)
            try {
                val reader = PolicyDataStore(readerBacking)
                val reloaded = reader.load()
                assertTrue(reloaded is PolicyConfigLoadResult.Ok)
                val config = (reloaded as PolicyConfigLoadResult.Ok).config
                assertEquals(v1.version, config.version)
                assertEquals(AllowListDecision.Allowed, config.repositoryAllowList.evaluate("example-org/sandbox"))
            } finally {
                readerBacking.close()
            }
        }

    @Test
    fun `corrupt DataStore file fails closed instead of silently resetting to empty`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val file = File(context.filesDir, "b11_corrupt_policy_${System.nanoTime()}.preferences_pb")
            file.parentFile?.mkdirs()
            file.writeBytes(byteArrayOf(0x7F, 0x11, 0x22, 0x33, 0x00, 0x09, 0x55))

            val backing = AndroidPolicySnapshotStore.create(file)
            try {
                val store = PolicyDataStore(backing)
                val result = store.load()
                assertTrue(result is PolicyConfigLoadResult.Failed)
                assertEquals(ErrorCode.VALIDATION_FAILED, (result as PolicyConfigLoadResult.Failed).errorCode)
            } finally {
                backing.close()
            }
        }
}
