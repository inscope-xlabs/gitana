// bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/PolicyEngineTest.kt
package com.inscopexlabs.gitana.gitbridge.core.policy

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.lifecycle.RequestState
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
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
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Standard 1 – Stage 1: happy‑path tests for read and pathless operations.
 * Standard 1 – Stage 3: every rejection / approval branch, evaluation order,
 *                       and defensive coverage for null/blank/unknown inputs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PolicyEngineTest {

    // ------------------------------------------------------------------
    // Fixtures
    // ------------------------------------------------------------------

    private fun request(
        operation: ToolOperation = ToolOperation.WRITE_FILE,
        repo: String = "acme/widgets",
        branch: String = "feature/x",
        path: String = "src/App.kt",
    ) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = "req-test",
        issuedAtMillis = 0L,
        expiresAtMillis = Long.MAX_VALUE,
        principal = Principal("local-client:test", TransportKind.LOCALHOST),
        operation = operation,
        arguments = when (operation) {
            ToolOperation.LIST_BRANCHES -> ListBranchesArgs(repo = repo)
            ToolOperation.CREATE_BRANCH -> CreateBranchArgs(repo = repo, base = "main", newBranch = branch)
            ToolOperation.READ_FILE -> ReadFileArgs(repo = repo, path = path, ref = branch)
            ToolOperation.WRITE_FILE -> WriteFileArgs(repo = repo, path = path, content = "", branch = branch, message = "test")
            ToolOperation.DELETE_FILE -> DeleteFileArgs(repo = repo, path = path, branch = branch, message = "delete")
            ToolOperation.CREATE_PULL_REQUEST -> CreatePullRequestArgs(
                repo = repo,
                head = "feature/x",
                base = branch,
                title = "Open PR",
            )
        },
    )

    private fun config(
        allowList: List<String> = listOf("acme/widgets"),
        confirmationRules: ConfirmationRules = ConfirmationRules(),
        protectedPaths: ProtectedPaths = ProtectedPaths(),
        branchRules: BranchRules = BranchRules(),
    ) = PolicyConfig(
        version = 1L,
        repositoryAllowList = RepositoryAllowList(
            allowList.map { RepositoryAllowListEntry(it) }
        ),
        protectedPaths = protectedPaths,
        branchRules = branchRules,
        confirmationRules = confirmationRules,
        resourceLimits = ResourceLimits.DEFAULT,
    )

    private fun engine(cfg: PolicyConfig) = PolicyEngineImpl { cfg }

    // ------------------------------------------------------------------
    // Stage 1 – happy paths (all 6 canonical operations)
    // ------------------------------------------------------------------

    @Test
    fun `read on allow-listed repo with safe path and branch is allowed without approval`() =
        runTest(UnconfinedTestDispatcher()) {
            val decision = engine(config()).evaluate(
                request(operation = ToolOperation.READ_FILE, branch = "feature/x", path = "src/App.kt"),
                canonicalPath = "src/App.kt",
            )
            assertTrue(decision.allowed)
            assertFalse(decision.requiresApproval)
        }

    @Test
    fun `confirmation defaults require approval for delete_file and create_pull_request`() = runTest(UnconfinedTestDispatcher()) {
        val policyEngine = engine(config())

        val deleteDecision = policyEngine.evaluate(
            request(operation = ToolOperation.DELETE_FILE, branch = "feature/x", path = "src/App.kt"),
            canonicalPath = "src/App.kt",
        )
        assertTrue(deleteDecision.allowed)
        assertTrue(deleteDecision.requiresApproval)

        val prDecision = policyEngine.evaluate(
            request(operation = ToolOperation.CREATE_PULL_REQUEST, branch = "feature/target"),
            canonicalPath = null,
        )
        assertTrue(prDecision.allowed)
        assertTrue(prDecision.requiresApproval)
    }

    @Test
    fun `write_file and create_branch follow configured confirmation policy`() = runTest(UnconfinedTestDispatcher()) {
        for (level in ConfirmationLevel.entries) {
            val rules = ConfirmationRules(
                rules = listOf(
                    ConfirmationRule(ToolOperation.WRITE_FILE.wireName, level, "Configured write policy"),
                    ConfirmationRule(ToolOperation.CREATE_BRANCH.wireName, level, "Configured branch policy"),
                ),
            )
            val policyEngine = engine(config(confirmationRules = rules))
            val writeDecision = policyEngine.evaluate(
                request(operation = ToolOperation.WRITE_FILE, branch = "feature/x", path = "src/App.kt"),
                canonicalPath = "src/App.kt",
            )
            val branchDecision = policyEngine.evaluate(
                request(operation = ToolOperation.CREATE_BRANCH, branch = "feature/new"),
                canonicalPath = null,
            )

            when (level) {
                ConfirmationLevel.NONE -> {
                    assertTrue(writeDecision.allowed && !writeDecision.requiresApproval)
                    assertTrue(branchDecision.allowed && !branchDecision.requiresApproval)
                }
                ConfirmationLevel.REQUIRED -> {
                    assertTrue(writeDecision.allowed && writeDecision.requiresApproval)
                    assertTrue(branchDecision.allowed && branchDecision.requiresApproval)
                }
                ConfirmationLevel.BLOCKED -> {
                    assertFalse(writeDecision.allowed)
                    assertEquals(ErrorCode.POLICY_DENIED, writeDecision.errorCode)
                    assertFalse(branchDecision.allowed)
                    assertEquals(ErrorCode.POLICY_DENIED, branchDecision.errorCode)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Stage 3 – every rejection branch
    // ------------------------------------------------------------------

    @Test
    fun `repo not in allow-list is denied`() = runTest(UnconfinedTestDispatcher()) {
        val decision = engine(config(allowList = listOf("other/repo")))
            .evaluate(request(repo = "acme/widgets"), canonicalPath = "src/App.kt")
        assertFalse(decision.allowed)
        assertEquals(ErrorCode.POLICY_DENIED, decision.errorCode)
    }

    @Test
    fun `empty allow-list denies everything`() = runTest(UnconfinedTestDispatcher()) {
        val decision = engine(config(allowList = emptyList()))
            .evaluate(request(), canonicalPath = "src/App.kt")
        assertFalse(decision.allowed)
    }

    @Test
    fun `every path-dependent operation rejects missing or invalid path`() = runTest(UnconfinedTestDispatcher()) {
        val policyEngine = engine(config())
        val pathDependentOps = listOf(
            ToolOperation.READ_FILE,
            ToolOperation.WRITE_FILE,
            ToolOperation.DELETE_FILE,
        )
        for (op in pathDependentOps) {
            for (badPath in listOf(null, "", "  ", "/etc/passwd", "../secret", "src\\App.kt")) {
                val decision = policyEngine.evaluate(
                    request(operation = op, path = badPath ?: ""),
                    canonicalPath = badPath,
                )
                assertFalse("Expected $op with path '$badPath' to be denied", decision.allowed)
                assertEquals(ErrorCode.VALIDATION_FAILED, decision.errorCode)
            }
        }
    }

    @Test
    fun `blocked operation is denied regardless of path and branch`() = runTest(UnconfinedTestDispatcher()) {
        val rules = ConfirmationRules(
            rules = ConfirmationRules.DEFAULT_RULES.filterNot {
                it.operation == ToolOperation.DELETE_FILE.wireName
            } + ConfirmationRule(ToolOperation.DELETE_FILE.wireName, ConfirmationLevel.BLOCKED, "Disabled"),
        )
        val decision = engine(config(confirmationRules = rules)).evaluate(
            request(operation = ToolOperation.DELETE_FILE, branch = "feature/ok", path = "src/App.kt"),
            canonicalPath = "src/App.kt",
        )
        assertFalse(decision.allowed)
        assertFalse(decision.requiresApproval)
        assertEquals(ErrorCode.POLICY_DENIED, decision.errorCode)
    }

    @Test
    fun `unknown operation in confirmation rules and wire evaluator is denied fail-closed and never sent for approval`() {
        val rules = ConfirmationRules()
        val unknownDecision = rules.evaluate("force_push")
        assertTrue(
            "Unknown operation must be Blocked, got $unknownDecision",
            unknownDecision is ConfirmationDecision.Blocked,
        )
        val ghostDecision = rules.evaluate("get_file")
        assertTrue(
            "Non-contract ghost operation must be Blocked, got $ghostDecision",
            ghostDecision is ConfirmationDecision.Blocked,
        )
        val uppercaseDecision = rules.evaluate("READ_FILE")
        assertTrue(
            "Case-mismatched wire operation must be Blocked, got $uppercaseDecision",
            uppercaseDecision is ConfirmationDecision.Blocked,
        )

        val policyEngine = engine(config())
        val wireUnknown = policyEngine.evaluateWireOperation(
            operationWireName = "force_push",
            repo = "acme/widgets",
            rawPath = "src/App.kt",
            branch = "feature/x",
        )
        assertFalse(wireUnknown.allowed)
        assertFalse(wireUnknown.requiresApproval)
        assertEquals(ErrorCode.VALIDATION_FAILED, wireUnknown.errorCode)
    }

    @Test
    fun `blank and null operations in confirmation rules and wire evaluator are denied fail-closed`() {
        val rules = ConfirmationRules()
        assertTrue(rules.evaluate("") is ConfirmationDecision.Blocked)
        assertTrue(rules.evaluate("   ") is ConfirmationDecision.Blocked)
        assertTrue(rules.evaluate(null) is ConfirmationDecision.Blocked)

        val policyEngine = engine(config())
        for (blank in listOf(null, "", "   ")) {
            val decision = policyEngine.evaluateWireOperation(
                operationWireName = blank,
                repo = "acme/widgets",
                rawPath = "src/App.kt",
                branch = "feature/x",
            )
            assertFalse(decision.allowed)
            assertFalse(decision.requiresApproval)
            assertEquals(ErrorCode.VALIDATION_FAILED, decision.errorCode)
        }
    }

    @Test
    fun `confirmation default rules match canonical ToolOperation wire names exactly`() {
        val expected = ToolOperation.entries.map { it.wireName }.toSet()
        val actual = ConfirmationRules.DEFAULT_RULES.map { it.operation }.toSet()
        assertEquals(expected, actual)
        assertEquals(ToolOperation.entries.size, ConfirmationRules.DEFAULT_RULES.size)
    }

    @Test
    fun `PolicyConfig validation rejects non-contract confirmation rule operation`() {
        val badConfig = config(
            confirmationRules = ConfirmationRules(
                rules = listOf(ConfirmationRule("get_file", ConfirmationLevel.NONE)),
            ),
        )
        val validation = badConfig.validate()
        assertTrue(validation is PolicyConfigValidationResult.Invalid)
    }

    @Test
    fun `pathless operations evaluate without a fabricated path`() = runTest(UnconfinedTestDispatcher()) {
        val permissiveMutations = ConfirmationRules(
            rules = listOf(
                ConfirmationRule(ToolOperation.LIST_BRANCHES.wireName, ConfirmationLevel.NONE),
                ConfirmationRule(ToolOperation.CREATE_BRANCH.wireName, ConfirmationLevel.NONE),
                ConfirmationRule(ToolOperation.READ_FILE.wireName, ConfirmationLevel.NONE),
                ConfirmationRule(ToolOperation.WRITE_FILE.wireName, ConfirmationLevel.NONE),
                ConfirmationRule(ToolOperation.DELETE_FILE.wireName, ConfirmationLevel.REQUIRED),
                ConfirmationRule(ToolOperation.CREATE_PULL_REQUEST.wireName, ConfirmationLevel.REQUIRED),
            ),
        )
        val policyEngine = engine(config(confirmationRules = permissiveMutations))

        val listBranches = policyEngine.evaluate(
            request(operation = ToolOperation.LIST_BRANCHES),
            canonicalPath = null,
        )
        assertTrue("list_branches should be allowed without path: ${listBranches.reason}", listBranches.allowed)
        assertFalse(listBranches.requiresApproval)

        val createBranch = policyEngine.evaluate(
            request(operation = ToolOperation.CREATE_BRANCH, branch = "feature/new"),
            canonicalPath = null,
        )
        assertTrue("create_branch should be allowed without path: ${createBranch.reason}", createBranch.allowed)
        assertFalse(createBranch.requiresApproval)

        val createPr = policyEngine.evaluate(
            request(operation = ToolOperation.CREATE_PULL_REQUEST, branch = "feature/target"),
            canonicalPath = null,
        )
        assertTrue("create_pull_request should be allowed with approval without path: ${createPr.reason}", createPr.allowed)
        assertTrue(createPr.requiresApproval)
    }

    @Test
    fun `evaluation order enforces allow-list then path normalization then branch then protected path then operation`() = runTest(UnconfinedTestDispatcher()) {
        val cfg = config(
            allowList = listOf("acme/widgets"),
            confirmationRules = ConfirmationRules(
                rules = ToolOperation.entries.map {
                    ConfirmationRule(it.wireName, ConfirmationLevel.BLOCKED, "Op blocked")
                },
            ),
            protectedPaths = ProtectedPaths(
                rules = listOf(ProtectedPathRule(".git/**", "Path blocked", ProtectionMode.BLOCKED)),
            ),
            branchRules = BranchRules(
                rules = listOf(BranchRule("main", BranchProtectionLevel.BLOCKED, "Branch blocked")),
            ),
        )
        val policyEngine = engine(cfg)

        // 1. Unlisted repo fails allow-list before invalid path / blocked branch / blocked path / blocked op.
        val step1 = policyEngine.evaluate(
            request(operation = ToolOperation.WRITE_FILE, repo = "unlisted/repo", branch = "main", path = "../evil"),
            canonicalPath = "../evil",
        )
        assertFalse(step1.allowed)
        assertEquals(ErrorCode.POLICY_DENIED, step1.errorCode)

        // 2. Listed repo + invalid path fails path normalization before blocked branch / blocked path / blocked op.
        val step2 = policyEngine.evaluate(
            request(operation = ToolOperation.WRITE_FILE, branch = "main", path = "../evil"),
            canonicalPath = "../evil",
        )
        assertFalse(step2.allowed)
        assertEquals(ErrorCode.VALIDATION_FAILED, step2.errorCode)

        // 3. Listed repo + valid path + blocked branch fails branch before blocked path / blocked op.
        val step3 = policyEngine.evaluate(
            request(operation = ToolOperation.WRITE_FILE, branch = "main", path = ".git/config"),
            canonicalPath = ".git/config",
        )
        assertFalse(step3.allowed)
        assertEquals(ErrorCode.POLICY_DENIED, step3.errorCode)
        assertTrue("Expected branch denial, got: ${step3.reason}", step3.reason.contains("Branch", ignoreCase = true))

        // 4. Safe branch + blocked path fails path before blocked op.
        val step4 = policyEngine.evaluate(
            request(operation = ToolOperation.WRITE_FILE, branch = "feature/x", path = ".git/config"),
            canonicalPath = ".git/config",
        )
        assertFalse(step4.allowed)
        assertEquals(ErrorCode.POLICY_DENIED, step4.errorCode)
        assertTrue("Expected path denial, got: ${step4.reason}", step4.reason.contains("Path", ignoreCase = true))

        // 5. Safe branch + safe path + blocked op fails operation permission.
        val step5 = policyEngine.evaluate(
            request(operation = ToolOperation.WRITE_FILE, branch = "feature/x", path = "src/App.kt"),
            canonicalPath = "src/App.kt",
        )
        assertFalse(step5.allowed)
        assertEquals(ErrorCode.POLICY_DENIED, step5.errorCode)
        assertTrue("Expected op denial, got: ${step5.reason}", step5.reason.contains("Operation", ignoreCase = true))
    }

    @Test
    fun `unsupported operation and argument combinations are denied with VALIDATION_FAILED`() = runTest(UnconfinedTestDispatcher()) {
        val policyEngine = engine(config())
        val mismatched = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "req-mismatch",
            issuedAtMillis = 0L,
            expiresAtMillis = Long.MAX_VALUE,
            principal = Principal("local-client:test", TransportKind.LOCALHOST),
            operation = ToolOperation.READ_FILE,
            arguments = ListBranchesArgs(repo = "acme/widgets"),
        )
        val mismatchDecision = policyEngine.evaluate(mismatched, canonicalPath = "src/App.kt")
        assertFalse(mismatchDecision.allowed)
        assertEquals(ErrorCode.VALIDATION_FAILED, mismatchDecision.errorCode)

        val badPr = RequestEnvelope(
            contractVersion = ContractVersion.CURRENT,
            requestId = "req-bad-pr",
            issuedAtMillis = 0L,
            expiresAtMillis = Long.MAX_VALUE,
            principal = Principal("local-client:test", TransportKind.LOCALHOST),
            operation = ToolOperation.CREATE_PULL_REQUEST,
            arguments = CreatePullRequestArgs(
                repo = "acme/widgets",
                head = "../bad-head",
                base = "feature/x",
                title = "Valid title",
            ),
        )
        val badPrDecision = policyEngine.evaluate(badPr, canonicalPath = null)
        assertFalse(badPrDecision.allowed)
        assertEquals(ErrorCode.VALIDATION_FAILED, badPrDecision.errorCode)
    }

    @Test
    fun `session active enforces approval on all mutations even when confirmation rules are NONE`() = runTest(UnconfinedTestDispatcher()) {
        val permissiveRules = ConfirmationRules(
            rules = ToolOperation.entries.map {
                ConfirmationRule(it.wireName, ConfirmationLevel.NONE)
            },
        )
        val policyEngine = engine(config(confirmationRules = permissiveRules))

        // Reads stay unprompted inside an active session when path/branch are unprotected.
        val readDecision = policyEngine.evaluate(
            request(operation = ToolOperation.READ_FILE, branch = "feature/x", path = "src/App.kt"),
            canonicalPath = "src/App.kt",
            sessionActive = true,
        )
        assertTrue(readDecision.allowed)
        assertFalse(readDecision.requiresApproval)

        val listDecision = policyEngine.evaluate(
            request(operation = ToolOperation.LIST_BRANCHES),
            canonicalPath = null,
            sessionActive = true,
        )
        assertTrue(listDecision.allowed)
        assertFalse(listDecision.requiresApproval)

        // Every mutating operation requires approval when sessionActive == true.
        for (mutatingOp in listOf(
            ToolOperation.CREATE_BRANCH,
            ToolOperation.WRITE_FILE,
            ToolOperation.DELETE_FILE,
            ToolOperation.CREATE_PULL_REQUEST,
        )) {
            val decision = policyEngine.evaluate(
                request(operation = mutatingOp, branch = "feature/x", path = "src/App.kt"),
                canonicalPath = if (PolicyEngineImpl.requiresPath(mutatingOp)) "src/App.kt" else null,
                sessionActive = true,
            )
            assertTrue("Expected $mutatingOp allowed with approval", decision.allowed)
            assertTrue("Expected $mutatingOp to require approval inside active session", decision.requiresApproval)
            assertTrue(decision.reason.contains("session", ignoreCase = true))
        }
    }

    @Test
    fun `denied policy decisions never invoke GitHubAdapter or ApprovalGate in RequestPipeline`() = runTest(UnconfinedTestDispatcher()) {
        val githubCalls = AtomicInteger(0)
        val approvalCalls = AtomicInteger(0)
        val cfg = config(
            allowList = listOf("acme/widgets"),
            branchRules = BranchRules(
                rules = listOf(BranchRule("main", BranchProtectionLevel.BLOCKED, "Main blocked")),
            ),
        )
        val clock = TestClock()
        val service = BridgeService(
            RequestPipeline(
                policyEngine = PolicyEngineImpl { cfg },
                approvalGate = object : ApprovalGate {
                    override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult {
                        approvalCalls.incrementAndGet()
                        return ApprovalResult.APPROVED
                    }
                },
                githubAdapter = object : GitHubAdapter {
                    override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                        githubCalls.incrementAndGet()
                        return ToolResult.BranchList(listOf("feature/x"), hasMore = false)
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

        val unapprovedRepo = service.submit(
            request(operation = ToolOperation.LIST_BRANCHES, repo = "evil/repo").copy(requestId = "req-deny-1"),
        )
        assertEquals(RequestState.REJECTED, unapprovedRepo.state)
        assertEquals(ErrorCode.POLICY_DENIED, unapprovedRepo.error?.code)

        val blockedBranch = service.submit(
            request(operation = ToolOperation.CREATE_BRANCH, branch = "main").copy(requestId = "req-deny-2"),
        )
        assertEquals(RequestState.REJECTED, blockedBranch.state)
        assertEquals(ErrorCode.POLICY_DENIED, blockedBranch.error?.code)

        val blockedPath = service.submit(
            request(operation = ToolOperation.WRITE_FILE, branch = "feature/x", path = ".git/config")
                .copy(requestId = "req-deny-3"),
        )
        assertEquals(RequestState.REJECTED, blockedPath.state)
        assertEquals(ErrorCode.POLICY_DENIED, blockedPath.error?.code)

        assertEquals(0, approvalCalls.get())
        assertEquals(0, githubCalls.get())

        // Pathless list_branches succeeds through full RequestPipeline without any fabricated path.
        val allowedListBranches = service.submit(
            request(operation = ToolOperation.LIST_BRANCHES).copy(requestId = "req-allow-list"),
        )
        assertEquals(RequestState.SUCCEEDED, allowedListBranches.state)
        assertEquals(1, githubCalls.get())
    }

    @Test
    fun `blocked path is denied`() = runTest(UnconfinedTestDispatcher()) {
        val decision = engine(config()).evaluate(
            request(operation = ToolOperation.READ_FILE, path = ".git/config"),
            canonicalPath = ".git/config",
        )
        assertFalse(decision.allowed)
    }

    @Test
    fun `blocked branch is denied`() = runTest(UnconfinedTestDispatcher()) {
        // default level is ALLOWED, so inject an explicit block rule for `main`
        val rules = BranchRules(
            rules = listOf(
                BranchRule("main", BranchProtectionLevel.BLOCKED, "Primary branch"),
            ),
        )
        val decision = engine(config(branchRules = rules)).evaluate(
            request(operation = ToolOperation.READ_FILE, branch = "main"),
            canonicalPath = "src/App.kt",
        )
        assertFalse(decision.allowed)
    }

    // ------------------------------------------------------------------
    // Stage 3 – every approval branch
    // ------------------------------------------------------------------

    @Test
    fun `write operation requires approval even on safe path and branch`() = runTest(UnconfinedTestDispatcher()) {
        val decision = engine(config()).evaluate(
            request(operation = ToolOperation.WRITE_FILE, branch = "feature/x", path = "src/App.kt"),
            canonicalPath = "src/App.kt",
        )
        assertTrue(decision.allowed)
        assertTrue(decision.requiresApproval)
    }

    @Test
    fun `protected path requires approval even for read operations`() = runTest(UnconfinedTestDispatcher()) {
        val decision = engine(config()).evaluate(
            request(operation = ToolOperation.READ_FILE, path = ".github/workflows/ci.yml"),
            canonicalPath = ".github/workflows/ci.yml",
        )
        assertTrue(decision.allowed)
        assertTrue(decision.requiresApproval)
    }

    @Test
    fun `protected branch requires approval even for read operations`() = runTest(UnconfinedTestDispatcher()) {
        val decision = engine(config()).evaluate(
            request(operation = ToolOperation.READ_FILE, branch = "main", path = "src/App.kt"),
            canonicalPath = "src/App.kt",
        )
        assertTrue(decision.allowed)
        assertTrue(decision.requiresApproval)
    }

    @Test
    fun `approval reasons from multiple sources are concatenated`() = runTest(UnconfinedTestDispatcher()) {
        val decision = engine(config()).evaluate(
            // write_file → REQUIRED, main → REQUIRES_APPROVAL,
            // .github/workflows/** → REQUIRES_APPROVAL
            request(operation = ToolOperation.WRITE_FILE, branch = "main",
                    path = ".github/workflows/ci.yml"),
            canonicalPath = ".github/workflows/ci.yml",
        )
        assertTrue(decision.allowed)
        assertTrue(decision.requiresApproval)
        assertTrue(decision.reason.contains("operation"))
        assertTrue(decision.reason.contains("path"))
        assertTrue(decision.reason.contains("branch"))
    }
}
