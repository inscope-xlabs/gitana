// bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/PathNormalizerTest.kt
package com.inscopexlabs.gitana.gitbridge.core.policy

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.application.submit
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

/**
 * RTB-49 canonical path normalizer unit, edge-case, symlink containment,
 * and RequestPipeline integration tests (spec 7.2, RTB-T10).
 */
class PathNormalizerTest {

    private val sut = PathNormalizer()

    // ---------- RTB-49 lexical normalization ----------------------------

    @Test
    fun `passes a simple path through unchanged`() {
        assertNormalized("src/Main.kt", "src/Main.kt")
    }

    @Test
    fun `preserves case sensitivity`() {
        assertNormalized("Readme", "Readme")
        assertNormalized("README", "README")
    }

    @Test
    fun `strips trailing slashes while rejecting leading slashes`() {
        assertNormalized("src/Main.kt/", "src/Main.kt")
        assertNormalized("src/Main.kt///", "src/Main.kt")
        assertRejected("/src/Main.kt")
        assertRejected("/")
        assertRejected("//src/Main.kt")
    }

    @Test
    fun `rejects backslashes instead of converting`() {
        assertRejected("src\\nested\\Main.kt")
        assertRejected("src\\..\\x")
        assertRejected("\\")
    }

    @Test
    fun `collapses repeated slashes and dot segments`() {
        assertNormalized("./src/./Main.kt", "src/Main.kt")
        assertNormalized("src//nested///Main.kt", "src/nested/Main.kt")
    }

    @Test
    fun `resolves in-bounds parent segments and rejects root escapes`() {
        assertNormalized("src/lib/../main", "src/main")
        assertNormalized(".github//workflows/../workflows/ci.yml", ".github/workflows/ci.yml")
        assertRejected("../etc/passwd")
        assertRejected("../../outside")
        assertRejected("src/../../outside")
        assertRejected("a/..")
        assertRejected("a/../..")
    }

    @Test
    fun `accepts valid filenames containing double dots as substring`() {
        assertNormalized("docs/foo..bar/release..1.md", "docs/foo..bar/release..1.md")
        assertNormalized("..hidden/file..name", "..hidden/file..name")
    }

    @Test
    fun `preserves literal plus signs in raw and URI paths`() {
        assertNormalized("docs/c++/guide+v1.md", "docs/c++/guide+v1.md")
        val uriResult = assertIs<PathNormalizationResult.Normalized>(
            sut.normalizeUriPath("docs/c++/guide+v1%20final.md"),
        )
        assertEquals("docs/c++/guide+v1 final.md", uriResult.path)
    }

    @Test
    fun `preserves raw percent encoding without decoding`() {
        assertNormalized("%2e%2e/secret", "%2e%2e/secret")
        assertNormalized("docs/Hello%20World.md", "docs/Hello%20World.md")
    }

    @Test
    fun `uri_path decodes percent sequences at most once and rejects invalid encodings`() {
        assertEquals(
            PathNormalizationResult.Normalized("docs/Hello World.md"),
            sut.normalizeUriPath("docs/Hello%20World.md"),
        )
        assertEquals(
            PathNormalizationResult.Normalized("%2e%2e/secret"),
            sut.normalizeUriPath("%252e%252e/secret"),
        )
        assertTrue(sut.normalizeUriPath("%2e%2e/secret") is PathNormalizationResult.Rejected)
        assertTrue(sut.normalizeUriPath("src/%ZZ/main.kt") is PathNormalizationResult.Rejected)
        assertTrue(sut.normalizeUriPath("src/main%2") is PathNormalizationResult.Rejected)
        assertTrue(sut.normalizeUriPath("src/%5cmain.kt") is PathNormalizationResult.Rejected)
        assertTrue(sut.normalizeUriPath("src/%00main.kt") is PathNormalizationResult.Rejected)
        assertTrue(sut.normalizeUriPath("src/%FFmain.kt") is PathNormalizationResult.Rejected)
    }

    @Test
    fun `normalizes NFD Unicode to NFC identically to precomposed NFC`() {
        val fromNfd = assertIs<PathNormalizationResult.Normalized>(sut.normalize("Cafe\u0301/README.md"))
        val fromNfc = assertIs<PathNormalizationResult.Normalized>(sut.normalize("Caf\u00e9/README.md"))
        assertEquals("Caf\u00e9/README.md", fromNfd.path)
        assertEquals(fromNfc.path, fromNfd.path)
    }

    @Test
    fun `normalization is idempotent on valid canonical paths`() {
        val inputs = listOf(
            "src/./lib/../Main.kt/",
            "Cafe\u0301//notes/../README.md",
            "%2e%2e/secret",
            "docs/c++/foo..bar+1.md",
        )
        inputs.forEach { raw ->
            val first = assertIs<PathNormalizationResult.Normalized>(sut.normalize(raw))
            val second = assertIs<PathNormalizationResult.Normalized>(sut.normalize(first.path))
            assertEquals("Expected idempotence for '$raw'", first.path, second.path)
        }
    }

    @Test
    fun `handles whitespace and control characters according to contract`() {
        assertRejected(null)
        assertRejected("")
        assertRejected("   ")
        assertRejected("src/\u0000main.kt")
        assertRejected("src/\u0007evil.kt")
        assertRejected("src/\tmain.kt")
        assertRejected("src/\nmain.kt")
        assertRejected("src/\rLine.kt")
        assertRejected("src/\u007fmain.kt")
        // Non-blank space inside valid filename is preserved
        assertNormalized("docs/hello world.md", "docs/hello world.md")
    }

    @Test
    fun `allows valid names not listed as forbidden by RTB-49`() {
        assertNormalized("src/CON.kt", "src/CON.kt")
        assertNormalized("docs/aux/nul.md", "docs/aux/nul.md")
    }

    @Test
    fun `rejects empty result after dot collapse and enforces bounds`() {
        assertRejected(".")
        assertRejected("./")
        assertRejected("././")
        assertRejected("a/" + "b".repeat(5000))
        assertRejected((1..200).joinToString("/") { "s" })
        assertRejected("a/" + "b".repeat(300))
    }

    // ---------- RTB-49 step 7: separate containment checks --------------

    @Test
    fun `verifyContainment enforces strict case-sensitive prefix containment`() {
        assertEquals(
            PathNormalizationResult.Normalized("link/secret.txt"),
            sut.verifyContainment("/workspaces/RepoA", "/workspaces/RepoA/link/secret.txt"),
        )
        assertTrue(sut.verifyContainment("/workspaces/RepoA", "/outside/secret.txt") is PathNormalizationResult.Rejected)
        assertTrue(sut.verifyContainment("/workspaces/RepoA", "/workspaces/repoa/secret.txt") is PathNormalizationResult.Rejected)
        assertTrue(sut.verifyContainment("/workspaces/RepoA", "/workspaces/RepoAB/secret.txt") is PathNormalizationResult.Rejected)
        assertTrue(sut.verifyContainment("/workspaces/RepoA", "/workspaces/RepoA") is PathNormalizationResult.Rejected)
    }

    @Test
    fun `resolveContainedTarget rejects real filesystem symlink escaping repo root`() {
        val tempRoot = Files.createTempDirectory("gitbridge-rtb49-")
        try {
            val repoDir = Files.createDirectory(tempRoot.resolve("RepoA"))
            val outsideDir = Files.createDirectory(tempRoot.resolve("outside"))
            val outsideFile = Files.writeString(outsideDir.resolve("secret.txt"), "top-secret")
            val insideDir = Files.createDirectory(repoDir.resolve("docs"))
            Files.writeString(insideDir.resolve("guide.md"), "hello")

            val escapeLink = repoDir.resolve("link")
            Files.createSymbolicLink(escapeLink, outsideDir)

            val escaped = sut.resolveContainedTarget(repoDir, "link/secret.txt")
            assertTrue(
                "Symlink escape must be rejected, got $escaped",
                escaped is ContainmentResult.Rejected,
            )

            // Valid existing file inside repo succeeds and points to canonical real path
            val validExisting = sut.resolveContainedTarget(repoDir, "docs/../docs/guide.md")
            assertTrue("Valid path expected Contained, got $validExisting", validExisting is ContainmentResult.Contained)
            val contained = validExisting as ContainmentResult.Contained
            assertEquals("docs/guide.md", contained.relativePath)
            assertEquals(insideDir.resolve("guide.md").toRealPath(), contained.resolvedTarget)

            // New file in existing inside directory succeeds
            val newFile = sut.resolveContainedTarget(repoDir, "docs/new-note.md")
            assertTrue("New file inside repo expected Contained, got $newFile", newFile is ContainmentResult.Contained)
            assertEquals("docs/new-note.md", (newFile as ContainmentResult.Contained).relativePath)

            // Ensure outsideFile wasn't touched
            assertTrue(Files.exists(outsideFile))
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }

    // ---------- RequestPipeline uses shared PathNormalizer semantics ----

    @Test
    fun `RequestPipeline consumes shared RTB-49 PathNormalizer semantics`() = runTest {
        val policySeenPath = AtomicReference<String?>()
        val adapterSeenPath = AtomicReference<String?>()
        val clock = TestClock()
        val service = bridgeService(
            pipeline = RequestPipeline(
                policyEngine = object : PolicyEngine {
                    override suspend fun evaluate(
                        request: RequestEnvelope,
                        canonicalPath: String?,
                    ): PolicyDecision {
                        policySeenPath.set(canonicalPath)
                        return PolicyDecision(allowed = true, requiresApproval = false, reason = "ok")
                    }
                },
                approvalGate = object : ApprovalGate {
                    override suspend fun requestApproval(
                        request: RequestEnvelope,
                        reason: String,
                    ): ApprovalResult = ApprovalResult.APPROVED
                },
                githubAdapter = object : GitHubAdapter {
                    override suspend fun dispatch(
                        request: RequestEnvelope,
                        canonicalPath: String?,
                    ): ToolResult {
                        adapterSeenPath.set(canonicalPath)
                        return ToolResult.FileContent(canonicalPath ?: "", "main", "abc", "aGVsbG8=")
                    }
                },
                auditSink = object : AuditSink {
                    override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
                },
                writeCoordinator = InMemoryWriteCoordinator(),
                clock = clock,
            ),
            clock = clock,
        )

        // In-bounds '..' and NFD Unicode are normalized cleanly and shared identically
        val okResp = service.submit(readReq("req-b2-pipe-1", "Cafe\u0301/lib/../README.md"))
        assertEquals(RequestState.SUCCEEDED, okResp.state)
        assertEquals("Caf\u00e9/README.md", policySeenPath.get())
        assertEquals("Caf\u00e9/README.md", adapterSeenPath.get())

        // Valid filename containing '..' substring is accepted
        val substringDots = service.submit(readReq("req-b2-pipe-2", "docs/foo..bar/v1.md"))
        assertEquals(RequestState.SUCCEEDED, substringDots.state)
        assertEquals("docs/foo..bar/v1.md", policySeenPath.get())

        // Leading slash / backslash / root escape are rejected before policy or GitHub
        assertEquals(RequestState.REJECTED, service.submit(readReq("req-b2-pipe-3", "/etc/passwd")).state)
        assertEquals(RequestState.REJECTED, service.submit(readReq("req-b2-pipe-4", "src\\main.kt")).state)
        assertEquals(RequestState.REJECTED, service.submit(readReq("req-b2-pipe-5", "../../outside")).state)

        // Raw percent encoding is not decoded in pipeline
        val rawPercent = service.submit(
            RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = "req-b2-pipe-6",
                issuedAtMillis = 1_000L,
                expiresAtMillis = Long.MAX_VALUE,
                principal = Principal("local-agent", TransportKind.LOCALHOST),
                operation = ToolOperation.WRITE_FILE,
                arguments = WriteFileArgs(
                    repo = "example-org/sandbox",
                    path = "%2e%2e/secret",
                    content = "aGVsbG8=",
                    branch = "feature/test",
                    message = "test",
                ),
            ),
        )
        assertEquals(RequestState.SUCCEEDED, rawPercent.state)
        assertEquals("%2e%2e/secret", adapterSeenPath.get())
    }

    private fun readReq(id: String, path: String): RequestEnvelope = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = id,
        issuedAtMillis = 1_000L,
        expiresAtMillis = Long.MAX_VALUE,
        principal = Principal("local-agent", TransportKind.LOCALHOST),
        operation = ToolOperation.READ_FILE,
        arguments = ReadFileArgs("example-org/sandbox", path, "main"),
    )

    private inline fun <reified T> assertIs(value: Any?): T {
        assertNotNull(value)
        assertTrue("Expected ${T::class.java.simpleName}, got ${value?.javaClass?.simpleName}", value is T)
        return value as T
    }

    private fun assertNormalized(input: String, expected: String) {
        val result = assertIs<PathNormalizationResult.Normalized>(sut.normalize(input))
        assertEquals(expected, result.path)
    }

    private fun assertRejected(input: String?) {
        val result = assertIs<PathNormalizationResult.Rejected>(sut.normalize(input))
        assertEquals(ErrorCode.VALIDATION_FAILED, result.errorCode)
    }

    /**
     * Builds a service over [pipeline] with one clock, so the service and the
     * pipeline always read the same time.
     */
    private fun bridgeService(
        pipeline: RequestPipeline,
        clock: ClockPort = TestClock(),
    ): BridgeService = BridgeService(pipeline = pipeline, clock = clock)
}
