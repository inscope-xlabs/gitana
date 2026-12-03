package com.inscopexlabs.gitana.gitbridge.core.policy

import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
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

@OptIn(ExperimentalCoroutinesApi::class)
class ProtectedPathsAndBranchRulesTest {

    @Test
    fun `docs hello md is not protected and docs hello is writable`() {
        val protectedPaths = ProtectedPaths()
        assertEquals(ProtectionDecision.NotProtected, protectedPaths.evaluate("docs/hello.md"))
        assertEquals(ProtectionDecision.NotProtected, protectedPaths.evaluate("docs/hello"))

        runTest(UnconfinedTestDispatcher()) {
            val config = PolicyConfig(
                version = 1L,
                repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("acme/widgets"))),
                protectedPaths = ProtectedPaths(),
                branchRules = BranchRules(),
                confirmationRules = ConfirmationRules(),
                resourceLimits = ResourceLimits.DEFAULT,
            )
            val decision = PolicyEngineImpl { config }.evaluate(
                writeRequest(path = "docs/hello", branch = "feature/docs"),
                canonicalPath = "docs/hello",
            )
            assertTrue(decision.allowed)
        }
    }

    @Test
    fun `default protected paths match RTB-D15 including workflows git and gitana`() {
        val protectedPaths = ProtectedPaths()

        val workflowDecision = protectedPaths.evaluate(".github/workflows/ci.yml")
        assertTrue(workflowDecision is ProtectionDecision.Protected)

        val gitDecision = protectedPaths.evaluate(".git/config")
        assertTrue(gitDecision is ProtectionDecision.Protected)
        assertEquals(
            ProtectionMode.BLOCKED,
            (gitDecision as ProtectionDecision.Protected).rule.mode,
        )

        val gitanaDecision = protectedPaths.evaluate(".gitana/policy.json")
        assertTrue(
            "Expected .gitana/policy.json to be protected per RTB-D15",
            gitanaDecision is ProtectionDecision.Protected,
        )
        assertEquals(
            ProtectionMode.BLOCKED,
            (gitanaDecision as ProtectionDecision.Protected).rule.mode,
        )
    }

    @Test
    fun `main is denied or gated before any GitHub call`() = runTest(UnconfinedTestDispatcher()) {
        val githubCalls = AtomicInteger(0)
        val config = PolicyConfig(
            version = 1L,
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("acme/widgets"))),
            protectedPaths = ProtectedPaths(),
            branchRules = BranchRules(),
            confirmationRules = ConfirmationRules(),
            resourceLimits = ResourceLimits.DEFAULT,
        )
        val pipeline = RequestPipeline(
            policyEngine = PolicyEngineImpl { config },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(
                    request: RequestEnvelope,
                    reason: String,
                ): ApprovalResult = ApprovalResult.DENIED
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    githubCalls.incrementAndGet()
                    error("GitHub must not be called")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = TestClock(),
        )

        val result = pipeline.execute(writeRequest(path = "docs/hello.md", branch = "main"))
        assertTrue(result is RequestPipeline.PipelineResult.Reject)
        assertEquals(0, githubCalls.get())

        val blockedConfig = config.copy(
            branchRules = BranchRules(
                rules = listOf(BranchRule("main", BranchProtectionLevel.BLOCKED, "Primary branch")),
            ),
        )
        val blockedPipeline = RequestPipeline(
            policyEngine = PolicyEngineImpl { blockedConfig },
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(
                    request: RequestEnvelope,
                    reason: String,
                ): ApprovalResult = ApprovalResult.APPROVED
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    githubCalls.incrementAndGet()
                    error("GitHub must not be called")
                }
            },
            auditSink = object : AuditSink {
                override suspend fun record(request: RequestEnvelope, result: ToolResult) = Unit
            },
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = TestClock(),
        )
        val blockedResult = blockedPipeline.execute(writeRequest(path = "docs/hello.md", branch = "main"))
        assertTrue(blockedResult is RequestPipeline.PipelineResult.Reject)
        assertEquals(ErrorCode.POLICY_DENIED, (blockedResult as RequestPipeline.PipelineResult.Reject).errorCode)
        assertEquals(0, githubCalls.get())
    }

    @Test
    fun `overlapping BLOCKED and REQUIRES_APPROVAL rules resolve to BLOCKED regardless of order`() {
        val blockedRule = ProtectedPathRule(".github/**", "All CI blocked", ProtectionMode.BLOCKED)
        val approvalRule = ProtectedPathRule(".github/workflows/**", "Workflow approval", ProtectionMode.REQUIRES_APPROVAL)

        val blockedFirst = ProtectedPaths(listOf(blockedRule, approvalRule))
        val approvalFirst = ProtectedPaths(listOf(approvalRule, blockedRule))

        val decision1 = blockedFirst.evaluate(".github/workflows/ci.yml")
        val decision2 = approvalFirst.evaluate(".github/workflows/ci.yml")

        assertTrue(decision1 is ProtectionDecision.Protected)
        assertTrue(decision2 is ProtectionDecision.Protected)
        assertEquals(ProtectionMode.BLOCKED, (decision1 as ProtectionDecision.Protected).rule.mode)
        assertEquals(ProtectionMode.BLOCKED, (decision2 as ProtectionDecision.Protected).rule.mode)
        assertEquals(decision1, decision2)
    }

    @Test
    fun `overlapping BLOCKED and ALLOWED rules resolve to BLOCKED`() {
        val blockedRule = ProtectedPathRule(".github/**", "CI blocked", ProtectionMode.BLOCKED)
        val allowRule = ProtectedPathRule(".github/workflows/**", "Workflow allow", ProtectionMode.ALLOWED)

        val d1 = ProtectedPaths(listOf(blockedRule, allowRule)).evaluate(".github/workflows/ci.yml")
        val d2 = ProtectedPaths(listOf(allowRule, blockedRule)).evaluate(".github/workflows/ci.yml")
        assertTrue(d1 is ProtectionDecision.Protected)
        assertEquals(ProtectionMode.BLOCKED, (d1 as ProtectionDecision.Protected).rule.mode)
        assertEquals(d1, d2)

        val bBlock = BranchRule("main", BranchProtectionLevel.BLOCKED, "Primary blocked")
        val bAllow = BranchRule("*", BranchProtectionLevel.ALLOWED, "All allowed")
        val bd1 = BranchRules(listOf(bBlock, bAllow)).evaluate("main")
        val bd2 = BranchRules(listOf(bAllow, bBlock)).evaluate("main")
        assertEquals(BranchProtectionLevel.BLOCKED, (bd1 as BranchDecision.Matched).level)
        assertEquals(bd1, bd2)
    }

    @Test
    fun `overlapping REQUIRES_APPROVAL and ALLOWED rules resolve to REQUIRES_APPROVAL`() {
        val approvalRule = ProtectedPathRule(".github/**", "CI approval", ProtectionMode.REQUIRES_APPROVAL)
        val allowRule = ProtectedPathRule(".github/workflows/**", "Workflow allow", ProtectionMode.ALLOWED)

        val d1 = ProtectedPaths(listOf(approvalRule, allowRule)).evaluate(".github/workflows/ci.yml")
        val d2 = ProtectedPaths(listOf(allowRule, approvalRule)).evaluate(".github/workflows/ci.yml")
        assertTrue(d1 is ProtectionDecision.Protected)
        assertEquals(ProtectionMode.REQUIRES_APPROVAL, (d1 as ProtectionDecision.Protected).rule.mode)
        assertEquals(d1, d2)

        assertEquals(
            ProtectionDecision.NotProtected,
            ProtectedPaths(listOf(allowRule)).evaluate(".github/workflows/ci.yml"),
        )

        val bApproval = BranchRule("release/*", BranchProtectionLevel.REQUIRES_APPROVAL, "Release approval")
        val bAllow = BranchRule("release/**", BranchProtectionLevel.ALLOWED, "Allow release")
        val bd1 = BranchRules(listOf(bApproval, bAllow)).evaluate("release/v1")
        val bd2 = BranchRules(listOf(bAllow, bApproval)).evaluate("release/v1")
        assertEquals(BranchProtectionLevel.REQUIRES_APPROVAL, (bd1 as BranchDecision.Matched).level)
        assertEquals(bd1, bd2)
    }

    @Test
    fun `rule order permutations produce identical outcomes for protected paths and branch rules`() {
        val pathRuleA = ProtectedPathRule(".github/**", "Rule A", ProtectionMode.BLOCKED)
        val pathRuleB = ProtectedPathRule("**/ci.yml", "Rule B", ProtectionMode.BLOCKED)
        val pathRuleC = ProtectedPathRule(".github/workflows/*", "Rule C", ProtectionMode.REQUIRES_APPROVAL)
        val pathRuleD = ProtectedPathRule(".github/workflows/ci.yml", "Rule D", ProtectionMode.ALLOWED)

        val pathPermutations = listOf(
            listOf(pathRuleA, pathRuleB, pathRuleC, pathRuleD),
            listOf(pathRuleD, pathRuleC, pathRuleB, pathRuleA),
            listOf(pathRuleB, pathRuleD, pathRuleA, pathRuleC),
            listOf(pathRuleC, pathRuleA, pathRuleD, pathRuleB),
        )
        val pathOutcomes = pathPermutations.map { ProtectedPaths(it).evaluate(".github/workflows/ci.yml") }
        assertTrue(pathOutcomes.all { it == pathOutcomes.first() })
        assertEquals(ProtectionMode.BLOCKED, (pathOutcomes.first() as ProtectionDecision.Protected).rule.mode)

        val branchRuleA = BranchRule("release/*", BranchProtectionLevel.BLOCKED, "Release A")
        val branchRuleB = BranchRule("**/v1", BranchProtectionLevel.BLOCKED, "V1 B")
        val branchRuleC = BranchRule("release/**", BranchProtectionLevel.REQUIRES_APPROVAL, "Release all")
        val branchRuleD = BranchRule("release/v1", BranchProtectionLevel.ALLOWED, "Allow attempt")

        val branchPermutations = listOf(
            listOf(branchRuleA, branchRuleB, branchRuleC, branchRuleD),
            listOf(branchRuleD, branchRuleC, branchRuleB, branchRuleA),
            listOf(branchRuleC, branchRuleA, branchRuleD, branchRuleB),
        )
        val branchOutcomes = branchPermutations.map { BranchRules(it).evaluate("release/v1") }
        assertTrue(branchOutcomes.all { it == branchOutcomes.first() })
        assertEquals(BranchProtectionLevel.BLOCKED, (branchOutcomes.first() as BranchDecision.Matched).level)
    }

    @Test
    fun `glob edge cases respect exact nested sibling and similarly prefixed segment boundaries`() {
        val rules = ProtectedPaths(
            rules = listOf(
                ProtectedPathRule("CODEOWNERS", "Root owners", ProtectionMode.REQUIRES_APPROVAL),
                ProtectedPathRule(".github/workflows/*", "Direct workflow", ProtectionMode.REQUIRES_APPROVAL),
                ProtectedPathRule("secrets/**/token.json", "Nested token", ProtectionMode.BLOCKED),
                ProtectedPathRule("**/local.env", "Env anywhere", ProtectionMode.BLOCKED),
            ),
        )

        // Exact match vs nested/prefixed for CODEOWNERS
        assertTrue(rules.evaluate("CODEOWNERS") is ProtectionDecision.Protected)
        assertEquals(ProtectionDecision.NotProtected, rules.evaluate("docs/CODEOWNERS"))
        assertEquals(ProtectionDecision.NotProtected, rules.evaluate("CODEOWNERS2"))
        assertEquals(ProtectionDecision.NotProtected, rules.evaluate("MY_CODEOWNERS"))

        // Single-segment '*' does not cross '/' or match similarly prefixed sibling directory
        assertTrue(rules.evaluate(".github/workflows/ci.yml") is ProtectionDecision.Protected)
        assertEquals(ProtectionDecision.NotProtected, rules.evaluate(".github/workflows/sub/ci.yml"))
        assertEquals(ProtectionDecision.NotProtected, rules.evaluate(".github/workflows-backup/ci.yml"))
        assertEquals(ProtectionDecision.NotProtected, rules.evaluate(".github/other/ci.yml"))

        // Double-star segment boundaries: zero or more intermediate segments
        assertTrue(rules.evaluate("secrets/token.json") is ProtectionDecision.Protected)
        assertTrue(rules.evaluate("secrets/prod/us-east/token.json") is ProtectionDecision.Protected)
        assertEquals(ProtectionDecision.NotProtected, rules.evaluate("secrets-backup/token.json"))

        assertTrue(rules.evaluate("local.env") is ProtectionDecision.Protected)
        assertTrue(rules.evaluate("config/local.env") is ProtectionDecision.Protected)
        assertEquals(ProtectionDecision.NotProtected, rules.evaluate("config/my-local.env"))

        // Branch glob boundaries
        val branchRules = BranchRules()
        assertEquals(BranchProtectionLevel.REQUIRES_APPROVAL, (branchRules.evaluate("release/v1.0") as BranchDecision.Matched).level)
        assertEquals(BranchProtectionLevel.ALLOWED, (branchRules.evaluate("release-candidate/v1.0") as BranchDecision.Default).level)
        assertEquals(BranchProtectionLevel.ALLOWED, (branchRules.evaluate("release/v1.0/sub") as BranchDecision.Default).level)
        assertEquals(BranchProtectionLevel.ALLOWED, (branchRules.evaluate("main-dev") as BranchDecision.Default).level)
        assertEquals(BranchProtectionLevel.ALLOWED, (branchRules.evaluate("feature/main") as BranchDecision.Default).level)
    }

    @Test
    fun `protectedPaths normalizes dot-dot traversal and fails closed on invalid paths`() {
        val protectedPaths = ProtectedPaths()
        val disguisedWorkflow = protectedPaths.evaluate("docs/../.github/workflows/ci.yml")
        assertTrue(disguisedWorkflow is ProtectionDecision.Protected)
        assertEquals(ProtectionMode.REQUIRES_APPROVAL, (disguisedWorkflow as ProtectionDecision.Protected).rule.mode)

        for (invalid in listOf(null, "", "   ", "../../.git/config", "/etc/passwd", "docs\\a.md", "docs/\u0000a.md")) {
            val decision = protectedPaths.evaluate(invalid)
            assertTrue("Expected blocked for $invalid", decision is ProtectionDecision.Protected)
            assertEquals(ProtectionMode.BLOCKED, (decision as ProtectionDecision.Protected).rule.mode)
        }
    }

    @Test
    fun `branchRules normalizes refs heads prefix and fails closed on malformed branches`() {
        val branchRules = BranchRules()
        val fullRefDecision = branchRules.evaluate("refs/heads/main")
        assertTrue(fullRefDecision is BranchDecision.Matched)
        assertEquals(BranchProtectionLevel.REQUIRES_APPROVAL, (fullRefDecision as BranchDecision.Matched).level)

        for (malformed in listOf(null, "", "  ", "refs/heads/", "main/../dev", " main", "feature\\x", "a//b", "a.lock")) {
            val decision = branchRules.evaluate(malformed)
            assertTrue("Expected default BLOCKED for $malformed", decision is BranchDecision.Default)
            assertEquals(BranchProtectionLevel.BLOCKED, (decision as BranchDecision.Default).level)
        }
    }

    @Test
    fun `branch protection and path protection are evaluated separately in PolicyEngine`() = runTest(UnconfinedTestDispatcher()) {
        val config = PolicyConfig(
            version = 1L,
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry("acme/widgets"))),
            protectedPaths = ProtectedPaths(
                rules = listOf(ProtectedPathRule("main", "Literal main file", ProtectionMode.BLOCKED)),
            ),
            branchRules = BranchRules(
                rules = listOf(BranchRule("src/*", BranchProtectionLevel.BLOCKED, "Branch named src/*")),
            ),
            confirmationRules = ConfirmationRules(),
            resourceLimits = ResourceLimits.DEFAULT,
        )
        val decision = PolicyEngineImpl { config }.evaluate(
            writeRequest(path = "src/App.kt", branch = "feature/ok"),
            canonicalPath = "src/App.kt",
        )
        assertTrue(decision.allowed)
    }

    private fun writeRequest(path: String, branch: String) = RequestEnvelope(
        contractVersion = ContractVersion.CURRENT,
        requestId = "req-b3-test-01",
        issuedAtMillis = 0L,
        expiresAtMillis = Long.MAX_VALUE,
        principal = Principal("local-client:test", TransportKind.LOCALHOST),
        operation = ToolOperation.WRITE_FILE,
        arguments = WriteFileArgs(
            repo = "acme/widgets",
            path = path,
            content = "aGVsbG8=",
            branch = branch,
            message = "test",
        ),
    )
}
