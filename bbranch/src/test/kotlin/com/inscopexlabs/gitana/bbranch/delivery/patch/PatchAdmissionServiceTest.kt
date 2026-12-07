package com.inscopexlabs.gitana.bbranch.delivery.patch

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractBlock
import com.inscopexlabs.gitana.bbranch.contract.Deliverable
import com.inscopexlabs.gitana.bbranch.contract.DeliveryBlock
import com.inscopexlabs.gitana.bbranch.contract.LimitsBlock
import com.inscopexlabs.gitana.bbranch.contract.PolicyBlock
import com.inscopexlabs.gitana.bbranch.contract.RepositoryBlock
import com.inscopexlabs.gitana.bbranch.contract.TaskBlock
import com.inscopexlabs.gitana.bbranch.contract.Transport
import com.inscopexlabs.gitana.bbranch.contract.TransportBlock
import com.inscopexlabs.gitana.bbranch.github.FakeGitHubPort
import com.inscopexlabs.gitana.bbranch.provision.DeliverableStatus
import com.inscopexlabs.gitana.bbranch.provision.ProvisionedTask
import com.inscopexlabs.gitana.bbranch.provision.ProvisioningState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PatchAdmissionServiceTest {

    private val baseSha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    private val branch = "bbranch/task-101"

    private fun contract(
        repository: String = "acme/widgets",
        approvedWritePaths: List<String> = listOf("src/"),
        deniedPaths: List<String> = emptyList(),
        protectedActions: List<String> = listOf("merge", "bypass_checks", "change_policy"),
        allowedTransports: List<String> = listOf(Transport.UNIFIED_DIFF_V1),
        requiredArtifacts: List<Deliverable> = listOf(
            Deliverable(
                path = "src/Hello.kt",
                mediaType = "text/x-kotlin",
                required = true,
                validation = listOf("brackets-balanced"),
                maxBytes = 4096L,
            ),
        ),
        limits: LimitsBlock = LimitsBlock(),
    ): BuildTaskContract = BuildTaskContract(
        contract = ContractBlock(),
        task = TaskBlock(
            taskId = "task-101",
            executionId = "exec-101",
            attempt = 1,
            title = "Patch admission test",
            objective = "Apply unified diff patch safely.",
            successCriteria = listOf("Compiles cleanly"),
        ),
        repository = RepositoryBlock(
            provider = "github",
            repository = repository,
            branch = branch,
            baseRevision = baseSha,
            templateRevision = "1",
        ),
        policy = PolicyBlock(
            approvedWritePaths = approvedWritePaths,
            deniedPaths = deniedPaths,
            protectedActions = protectedActions,
        ),
        delivery = DeliveryBlock(
            transport = TransportBlock(
                allowed = allowedTransports,
                preferred = allowedTransports.first(),
                fallbackOrder = allowedTransports,
            ),
            requiredArtifacts = requiredArtifacts,
            limits = limits,
        ),
    )

    private fun provisioned(
        contract: BuildTaskContract,
        headSha: String = baseSha,
        digest: String = contract.digest(),
    ): ProvisionedTask = ProvisionedTask(
        taskId = contract.task.taskId,
        executionId = contract.task.executionId,
        repository = contract.repository.repository,
        branch = contract.repository.branch,
        title = contract.task.title,
        baseCommitSha = baseSha,
        templateRevision = "1",
        contractDigest = digest,
        writtenPaths = emptyList(),
        deliverables = contract.delivery.requiredArtifacts.map {
            DeliverableStatus(it.path, it.required, it.mediaType.orEmpty(), "pending")
        },
        prompt = "prompt",
        state = ProvisioningState.RUNNING,
        branchHeadSha = headSha,
    )

    private fun seedBranch(port: FakeGitHubPort, headSha: String = baseSha, branchName: String = branch) {
        port.branches[branchName] = headSha
    }

    @Test
    fun `valid multi-file modify add delete passes admission without mutating branch`() = runTest {
        val port = FakeGitHubPort()
        seedBranch(port)
        port.seedCommitFile(baseSha, "src/Hello.kt", "package a\nfun hi() = 1\n", branch)
        port.seedCommitFile(baseSha, "src/Old.kt", "legacy line\n", branch)

        val c = contract(
            approvedWritePaths = listOf("src/"),
            requiredArtifacts = listOf(
                Deliverable("src/Hello.kt", required = true, validation = listOf("brackets-balanced"), maxBytes = 4096L),
                Deliverable("src/New.kt", required = true, validation = listOf("brackets-balanced"), maxBytes = 4096L),
            ),
        )
        val service = PatchAdmissionService(port, clock = { 1000L }, correlationIdFactory = { "cid-1" }, patchSetIdFactory = { "ps-1" })
        val patch = """
            --- a/src/Hello.kt
            +++ b/src/Hello.kt
            @@ -1,2 +1,2 @@
             package a
            -fun hi() = 1
            +fun hi() = 2
            --- /dev/null
            +++ b/src/New.kt
            @@ -0,0 +1,2 @@
            +package a
            +val added = true
            --- a/src/Old.kt
            +++ /dev/null
            @@ -1,1 +0,0 @@
            -legacy line
        """.trimIndent() + "\n"

        val outcome = service.admit(patch, PatchInputMethod.PASTE, c, provisioned(c))
        assertTrue(outcome is PatchAdmissionOutcome.Accepted)
        val admitted = (outcome as PatchAdmissionOutcome.Accepted).admitted
        assertEquals(1, admitted.preview.totalAddedFiles)
        assertEquals(1, admitted.preview.totalModifiedFiles)
        assertEquals(1, admitted.preview.totalDeletedFiles)
        assertEquals("passed", admitted.metadata.validationOutcome)

        // Strict Phase A non-mutation check
        assertFalse(port.calls.contains("createBlob"))
        assertFalse(port.calls.contains("createTree"))
        assertFalse(port.calls.contains("createCommit"))
        assertFalse(port.calls.contains("updateRef"))
        assertEquals(baseSha, port.branches[branch])
    }

    @Test
    fun `rejects traversal absolute non-NFC percent-encoded and denied paths`() = runTest {
        val port = FakeGitHubPort()
        seedBranch(port)
        val c = contract(
            approvedWritePaths = listOf("src/"),
            deniedPaths = listOf("src/secrets/"),
            requiredArtifacts = emptyList(),
        )
        val service = PatchAdmissionService(port)

        val unsafePatches = listOf(
            "--- /dev/null\n+++ b/../outside.kt\n@@ -0,0 +1,1 @@\n+x\n" to PatchRejectionCode.PATCH_PATH_UNSAFE,
            "--- /dev/null\n+++ b//etc/passwd\n@@ -0,0 +1,1 @@\n+x\n" to PatchRejectionCode.PATCH_PATH_UNSAFE,
            "--- /dev/null\n+++ b/src/caf\u0065\u0301.kt\n@@ -0,0 +1,1 @@\n+x\n" to PatchRejectionCode.PATCH_PATH_UNSAFE,
            "--- /dev/null\n+++ b/src/foo%2Fbar.kt\n@@ -0,0 +1,1 @@\n+x\n" to PatchRejectionCode.PATCH_PATH_UNSAFE,
            "--- /dev/null\n+++ b/.git/config\n@@ -0,0 +1,1 @@\n+x\n" to PatchRejectionCode.PATCH_PATH_DENIED,
            "--- /dev/null\n+++ b/.github/workflows/ci.yml\n@@ -0,0 +1,1 @@\n+x\n" to PatchRejectionCode.PATCH_PATH_DENIED,
            "--- /dev/null\n+++ b/.bbranch/tasks/t/contract.json\n@@ -0,0 +1,1 @@\n+x\n" to PatchRejectionCode.PATCH_PATH_DENIED,
            "--- /dev/null\n+++ b/src/secrets/key.txt\n@@ -0,0 +1,1 @@\n+x\n" to PatchRejectionCode.PATCH_PATH_DENIED,
            "--- /dev/null\n+++ b/other/File.kt\n@@ -0,0 +1,1 @@\n+x\n" to PatchRejectionCode.PATCH_PATH_OUTSIDE_APPROVED,
        )

        for ((patch, expectedCode) in unsafePatches) {
            val res = service.admit(patch, PatchInputMethod.PASTE, c, provisioned(c))
            assertTrue("Expected rejection for $expectedCode", res is PatchAdmissionOutcome.Rejected)
            assertEquals(expectedCode, (res as PatchAdmissionOutcome.Rejected).rejections.first().code)
        }
    }

    @Test
    fun `rejects deletion when protectedActions includes delete or target is required deliverable`() = runTest {
        val port = FakeGitHubPort()
        seedBranch(port)
        port.seedCommitFile(baseSha, "src/Hello.kt", "line1\n", branch)
        val service = PatchAdmissionService(port)

        val protectedDeleteContract = contract(
            protectedActions = listOf("merge", "delete"),
            requiredArtifacts = emptyList(),
        )
        val deletePatch = "--- a/src/Hello.kt\n+++ /dev/null\n@@ -1,1 +0,0 @@\n-line1\n"
        val res1 = service.admit(deletePatch, PatchInputMethod.PASTE, protectedDeleteContract, provisioned(protectedDeleteContract))
        assertTrue(res1 is PatchAdmissionOutcome.Rejected)
        assertEquals(PatchRejectionCode.PATCH_DELETION_NOT_PERMITTED, (res1 as PatchAdmissionOutcome.Rejected).rejections.first().code)

        val requiredDeleteContract = contract(
            requiredArtifacts = listOf(Deliverable("src/Hello.kt", required = true)),
        )
        val res2 = service.admit(deletePatch, PatchInputMethod.PASTE, requiredDeleteContract, provisioned(requiredDeleteContract))
        assertTrue(res2 is PatchAdmissionOutcome.Rejected)
        assertEquals(PatchRejectionCode.PATCH_DELETION_NOT_PERMITTED, (res2 as PatchAdmissionOutcome.Rejected).rejections.first().code)
    }

    @Test
    fun `rejects stale baseline when branch head moved without silent rebase`() = runTest {
        val port = FakeGitHubPort()
        val movedSha = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        seedBranch(port, headSha = movedSha)
        port.seedCommitFile(baseSha, "src/Hello.kt", "fun a() = 1\n")
        val c = contract()
        val service = PatchAdmissionService(port)

        val patch = "--- a/src/Hello.kt\n+++ b/src/Hello.kt\n@@ -1,1 +1,1 @@\n-fun a() = 1\n+fun a() = 2\n"
        val res = service.admit(patch, PatchInputMethod.PASTE, c, provisioned(c, headSha = baseSha))
        assertTrue(res is PatchAdmissionOutcome.Rejected)
        assertEquals(PatchRejectionCode.PATCH_BASELINE_STALE, (res as PatchAdmissionOutcome.Rejected).rejections.first().code)
    }

    @Test
    fun `enforces exact context with zero fuzz`() = runTest {
        val port = FakeGitHubPort()
        seedBranch(port)
        port.seedCommitFile(baseSha, "src/Hello.kt", "line1\nline2\nline3\nline4\n", branch)
        val c = contract()
        val service = PatchAdmissionService(port)

        // Offset by 1 line — git apply with fuzz might slide, POC v2 MUST reject with zero fuzz.
        val offsetPatch = """
            --- a/src/Hello.kt
            +++ b/src/Hello.kt
            @@ -1,3 +1,3 @@
             line2
            -line3
            +line3_changed
             line4
        """.trimIndent() + "\n"
        val res = service.admit(offsetPatch, PatchInputMethod.PASTE, c, provisioned(c))
        assertTrue(res is PatchAdmissionOutcome.Rejected)
        assertEquals(PatchRejectionCode.PATCH_HUNK_CONFLICT, (res as PatchAdmissionOutcome.Rejected).rejections.first().code)
    }

    @Test
    fun `enforces limits validators contract mismatch and missing required artifact`() = runTest {
        val port = FakeGitHubPort()
        seedBranch(port)
        val service = PatchAdmissionService(port)

        // max_patch_bytes
        val tinyByteContract = contract(limits = LimitsBlock(maxPatchBytes = 20L))
        val samplePatch = "--- /dev/null\n+++ b/src/Hello.kt\n@@ -0,0 +1,1 @@\n+fun ok() = 1\n"
        val tooLargeRes = service.admit(samplePatch, PatchInputMethod.PASTE, tinyByteContract, provisioned(tinyByteContract))
        assertEquals(PatchRejectionCode.PATCH_TOO_LARGE, (tooLargeRes as PatchAdmissionOutcome.Rejected).rejections.first().code)

        // max_patch_files
        val oneFileContract = contract(limits = LimitsBlock(maxPatchFiles = 1), requiredArtifacts = emptyList())
        val twoFilePatch = """
            --- /dev/null
            +++ b/src/A.kt
            @@ -0,0 +1,1 @@
            +val a = 1
            --- /dev/null
            +++ b/src/B.kt
            @@ -0,0 +1,1 @@
            +val b = 2
        """.trimIndent() + "\n"
        val tooManyRes = service.admit(twoFilePatch, PatchInputMethod.PASTE, oneFileContract, provisioned(oneFileContract))
        assertEquals(PatchRejectionCode.PATCH_TOO_MANY_FILES, (tooManyRes as PatchAdmissionOutcome.Rejected).rejections.first().code)

        // per-file max_bytes
        val capContract = contract(requiredArtifacts = listOf(Deliverable("src/Hello.kt", required = true, maxBytes = 5L)))
        val fileCapRes = service.admit(samplePatch, PatchInputMethod.PASTE, capContract, provisioned(capContract))
        assertEquals(PatchRejectionCode.PATCH_FILE_TOO_LARGE, (fileCapRes as PatchAdmissionOutcome.Rejected).rejections.first().code)

        // contract digest mismatch
        val mismatchRes = service.admit(samplePatch, PatchInputMethod.PASTE, capContract, provisioned(capContract, digest = "wrong-digest"))
        assertEquals(PatchRejectionCode.PATCH_CONTRACT_MISMATCH, (mismatchRes as PatchAdmissionOutcome.Rejected).rejections.first().code)

        // pinned validator failure (invalid JSON)
        val jsonContract = contract(
            requiredArtifacts = listOf(Deliverable("src/data.json", required = true, validation = listOf("json-parse"))),
        )
        val badJsonPatch = "--- /dev/null\n+++ b/src/data.json\n@@ -0,0 +1,1 @@\n+{not_json\n"
        val badJsonRes = service.admit(badJsonPatch, PatchInputMethod.PASTE, jsonContract, provisioned(jsonContract))
        assertEquals(PatchRejectionCode.PATCH_VALIDATION_FAILED, (badJsonRes as PatchAdmissionOutcome.Rejected).rejections.first().code)

        // missing required artifact
        val twoReqContract = contract(
            requiredArtifacts = listOf(
                Deliverable("src/Hello.kt", required = true),
                Deliverable("src/Missing.kt", required = true),
            ),
        )
        val missingRes = service.admit(samplePatch, PatchInputMethod.PASTE, twoReqContract, provisioned(twoReqContract))
        assertEquals(PatchRejectionCode.PATCH_MISSING_REQUIRED_ARTIFACT, (missingRes as PatchAdmissionOutcome.Rejected).rejections.first().code)
    }

    @Test
    fun `diagnostic reference fixture rejects mismatched app path without guessing and admits corrected bbranch multi-file patch`() = runTest {
        val port = FakeGitHubPort()
        seedBranch(port)
        port.seedCommitFile(
            baseSha,
            "bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/BuildTaskContract.kt",
            "package bbranch\nconst val VERSION = \"1.1\"\n",
            branch,
        )

        val gitanaContract = contract(
            repository = "inscope-xlabs/gitana",
            approvedWritePaths = listOf("bbranch/"),
            requiredArtifacts = listOf(
                Deliverable(
                    path = "bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/BuildTaskContract.kt",
                    required = true,
                    validation = listOf("brackets-balanced"),
                ),
                Deliverable(
                    path = "bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/patch/Example.kt",
                    required = true,
                    validation = listOf("brackets-balanced"),
                ),
            ),
        )
        val service = PatchAdmissionService(port)

        // Incorrect path assuming `app/` instead of `bbranch/` must be rejected cleanly without guessing.
        val wrongAppPathPatch = """
            --- /dev/null
            +++ b/app/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/patch/Example.kt
            @@ -0,0 +1,2 @@
            +package example
            +val ok = true
        """.trimIndent() + "\n"
        val rejected = service.admit(wrongAppPathPatch, PatchInputMethod.FILE_PICKER, gitanaContract, provisioned(gitanaContract))
        assertTrue(rejected is PatchAdmissionOutcome.Rejected)
        assertEquals(
            PatchRejectionCode.PATCH_PATH_OUTSIDE_APPROVED,
            (rejected as PatchAdmissionOutcome.Rejected).rejections.first().code,
        )

        // Corrected multi-file patch targeting `bbranch/...` is admitted with preview.
        val correctedPatch = """
            --- a/bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/BuildTaskContract.kt
            +++ b/bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/BuildTaskContract.kt
            @@ -1,2 +1,2 @@
             package bbranch
            -const val VERSION = "1.1"
            +const val VERSION = "1.2"
            --- /dev/null
            +++ b/bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/patch/Example.kt
            @@ -0,0 +1,2 @@
            +package example
            +val ok = true
        """.trimIndent() + "\n"
        val accepted = service.admit(correctedPatch, PatchInputMethod.FILE_PICKER, gitanaContract, provisioned(gitanaContract))
        assertTrue(accepted is PatchAdmissionOutcome.Accepted)
        val admitted = (accepted as PatchAdmissionOutcome.Accepted).admitted
        assertEquals(2, admitted.preview.files.size)
        assertEquals(1, admitted.preview.totalAddedFiles)
        assertEquals(1, admitted.preview.totalModifiedFiles)
    }
}
