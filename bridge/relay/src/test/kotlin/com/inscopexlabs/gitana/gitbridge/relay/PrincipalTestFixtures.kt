/**
 * E5 — Shared fixtures for RelayPrincipalMapper schema validation, freshness,
 * scope-shape, rejection, ownership, and BridgeService policy gate tests.
 *
 * Reuses [TestRelayClock], [assertNoSecretLeaks], and [EnvelopeTestFixtures].
 */
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.Principal
import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.version.ContractVersion
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalGate
import com.inscopexlabs.gitana.gitbridge.core.approval.ApprovalResult
import com.inscopexlabs.gitana.gitbridge.core.application.AuditSink
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.application.GitHubAdapter
import com.inscopexlabs.gitana.gitbridge.core.application.GuardDecision
import com.inscopexlabs.gitana.gitbridge.core.application.InMemoryWriteCoordinator
import com.inscopexlabs.gitana.gitbridge.core.application.RequestGuard
import com.inscopexlabs.gitana.gitbridge.core.application.RequestPipeline
import com.inscopexlabs.gitana.gitbridge.core.audit.AuditEmitter
import com.inscopexlabs.gitana.gitbridge.core.audit.PipelineAuditSink
import com.inscopexlabs.gitana.gitbridge.core.audit.ValidatingAuditSink
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRules
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationRule
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationRules
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyDecision
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngineImpl
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPaths
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.ports.AuditSinkPort
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import com.inscopexlabs.gitana.gitbridge.core.ports.InMemoryRequestStore
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object PrincipalTestFixtures {
    const val DEFAULT_AGENT_ID: String = "agent_e5_1"
    const val DEFAULT_PHONE_SESSION_ID: String = "ses_phone_e5_owned"
    const val DEFAULT_SESSION_PRINCIPAL_ID: String = "relay-agent:agent_phone_session_owner"
    const val ALLOWED_REPO: String = "example-org/sandbox"
    const val UNALLOWED_REPO: String = "other-org/forbidden-repo"
    const val SAFE_BRANCH: String = "feature/e5"
    const val SAFE_READ_PATH: String = "README.md"
    const val PROTECTED_GIT_PATH: String = ".git/config"

    fun newClock(nowMillis: Long = TestRelayClock.DEFAULT_NOW_MILLIS): TestRelayClock =
        TestRelayClock(nowMillis)

    fun newMapper(
        clock: ClockPort = newClock(),
        maxAssertionAgeMillis: Long = RelayPrincipalMapper.DEFAULT_MAX_ASSERTION_AGE_MILLIS,
        maxFutureSkewMillis: Long = RelayPrincipalMapper.DEFAULT_MAX_FUTURE_SKEW_MILLIS,
    ): RelayPrincipalMapper = RelayPrincipalMapper(
        clock = clock,
        maxAssertionAgeMillis = maxAssertionAgeMillis,
        maxFutureSkewMillis = maxFutureSkewMillis,
    )

    fun fakeAssertion(
        agentId: String = DEFAULT_AGENT_ID,
        scopes: List<String> = listOf("read:repo"),
        assertedBy: String = RelayPrincipalMapper.REQUIRED_ASSERTED_BY,
        assertedAt: String = Instant.ofEpochMilli(TestRelayClock.DEFAULT_NOW_MILLIS).toString(),
    ): RelayPrincipalAssertion = RelayPrincipalAssertion(
        agentId = agentId,
        scopes = scopes,
        assertedBy = assertedBy,
        assertedAt = assertedAt,
    )

    fun requestFrameJson(
        agentId: String = DEFAULT_AGENT_ID,
        assertedBy: String = RelayPrincipalMapper.REQUIRED_ASSERTED_BY,
        assertedAt: String = Instant.ofEpochMilli(TestRelayClock.DEFAULT_NOW_MILLIS).toString(),
        includeScopes: Boolean = true,
        scopesElement: JsonElement = JsonArray(listOf(JsonPrimitive("read:repo"))),
        includeAssertion: Boolean = true,
        assertionOverride: JsonElement? = null,
        issuedAtMillis: Long = TestRelayClock.DEFAULT_NOW_MILLIS,
    ): String {
        val assertionObj = assertionOverride ?: buildJsonObject {
            put("agent_id", agentId)
            put("asserted_by", assertedBy)
            put("asserted_at", assertedAt)
            if (includeScopes) {
                put("scopes", scopesElement)
            }
        }
        val payloadObj = buildJsonObject {
            put("request_id", "req_wire_1")
            put("operation", "read_file")
        }
        return buildJsonObject {
            put("relay_version", RelayEnvelopeMapper.RELAY_VERSION)
            put("type", RelayFrameType.REQUEST.wireName)
            put("device_id", EnvelopeTestFixtures.DEFAULT_DEVICE_ID)
            put("session_id", EnvelopeTestFixtures.DEFAULT_SESSION_ID)
            put("seq", 1L)
            put("correlation_id", EnvelopeTestFixtures.DEFAULT_CORRELATION_ID)
            put("issued_at", Instant.ofEpochMilli(issuedAtMillis).toString())
            put(
                "expires_at",
                Instant.ofEpochMilli(issuedAtMillis + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L).toString(),
            )
            if (includeAssertion) {
                put("principal_assertion", assertionObj)
            }
            put("payload", payloadObj)
        }.toString()
    }

    data class PhoneSessionState(
        val sessionId: String = DEFAULT_PHONE_SESSION_ID,
        val agentId: String = "agent_phone_session_owner",
        val principalId: String = "relay-agent:agent_phone_session_owner",
        val deviceId: String = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
    )

    data class PhoneMappedOperation(
        val mappingResult: PrincipalMappingResult,
        val sessionId: String?,
        val requestEnvelope: RequestEnvelope?,
    )

    class PhoneIdentityAssembler(
        private val mapper: RelayPrincipalMapper,
        private val clock: ClockPort,
        private val requestIdCounter: AtomicInteger = AtomicInteger(1),
    ) {
        fun mapFromNavigationFrame(
            phoneSession: PhoneSessionState,
            frame: RelayFrame,
            forgedRequestId: String? = null,
            forgedSessionId: String? = null,
            forgedIssuedAtMillis: Long? = null,
            forgedExpiresAtMillis: Long? = null,
        ): PhoneMappedOperation {
            val mapping = mapper.mapFromSession(
                sessionPrincipalId = phoneSession.principalId,
                assertionIfPresent = frame.principalAssertion,
            )
            if (mapping !is PrincipalMappingResult.Mapped) {
                return PhoneMappedOperation(mappingResult = mapping, sessionId = null, requestEnvelope = null)
            }
            // Phone-owned session id, request id, and timestamps completely ignore frame-supplied metadata.
            @Suppress("UNUSED_VARIABLE")
            val ignored = listOf(forgedRequestId, forgedSessionId, forgedIssuedAtMillis, forgedExpiresAtMillis)
            val now = clock.nowMillis()
            val phoneRequestId = "req-phone-${requestIdCounter.getAndIncrement()}"
            val envelope = RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = phoneRequestId,
                issuedAtMillis = now,
                expiresAtMillis = now + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L,
                principal = mapping.principal,
                operation = ToolOperation.READ_FILE,
                arguments = ReadFileArgs(ALLOWED_REPO, SAFE_READ_PATH, SAFE_BRANCH),
            )
            return PhoneMappedOperation(
                mappingResult = mapping,
                sessionId = phoneSession.sessionId,
                requestEnvelope = envelope,
            )
        }
    }

    data class RecordedPolicyCall(
        val request: RequestEnvelope,
        val canonicalPath: String?,
        val sessionActive: Boolean,
    )

    class PolicySpyHarness(
        val clock: TestRelayClock = newClock(),
        deleteBlockedByPolicy: Boolean = true,
        approvalResult: ApprovalResult = ApprovalResult.APPROVED,
    ) {
        val policyCalls = CopyOnWriteArrayList<RecordedPolicyCall>()
        val callSequence = CopyOnWriteArrayList<String>()
        val dispatchCount = AtomicInteger(0)
        val approvalCount = AtomicInteger(0)
        val auditEvents = CopyOnWriteArrayList<AuditEvent>()

        private val confirmationRules = ConfirmationRules(
            rules = buildList {
                add(ConfirmationRule(ToolOperation.LIST_BRANCHES.wireName, ConfirmationLevel.NONE))
                add(ConfirmationRule(ToolOperation.READ_FILE.wireName, ConfirmationLevel.NONE))
                add(ConfirmationRule(ToolOperation.CREATE_BRANCH.wireName, ConfirmationLevel.REQUIRED, "Creates branch"))
                add(ConfirmationRule(ToolOperation.WRITE_FILE.wireName, ConfirmationLevel.REQUIRED, "Writes file"))
                add(
                    ConfirmationRule(
                        ToolOperation.DELETE_FILE.wireName,
                        if (deleteBlockedByPolicy) ConfirmationLevel.BLOCKED else ConfirmationLevel.REQUIRED,
                        "Deletes file",
                    ),
                )
                add(ConfirmationRule(ToolOperation.CREATE_PULL_REQUEST.wireName, ConfirmationLevel.REQUIRED, "Creates PR"))
            },
        )

        val policyConfig: PolicyConfig = PolicyConfig.default(Instant.ofEpochMilli(clock.nowMillis())).withChanges(
            repositoryAllowList = RepositoryAllowList(listOf(RepositoryAllowListEntry(ALLOWED_REPO))),
            protectedPaths = ProtectedPaths(),
            branchRules = BranchRules(),
            confirmationRules = confirmationRules,
        )

        private val realPolicyEngine = PolicyEngineImpl(configProvider = { policyConfig })

        private val spyingPolicyEngine = object : PolicyEngine {
            override suspend fun evaluate(request: RequestEnvelope, canonicalPath: String?): PolicyDecision =
                evaluate(request, canonicalPath, sessionActive = false)

            override suspend fun evaluate(
                request: RequestEnvelope,
                canonicalPath: String?,
                sessionActive: Boolean,
            ): PolicyDecision {
                callSequence += "policy"
                policyCalls += RecordedPolicyCall(request, canonicalPath, sessionActive)
                return realPolicyEngine.evaluate(request, canonicalPath, sessionActive)
            }
        }

        private val auditSinkPort = object : AuditSinkPort {
            override suspend fun record(event: AuditEvent) {
                auditEvents += event
            }
        }

        private val auditEmitter = AuditEmitter(ValidatingAuditSink(auditSinkPort), clock)

        private val pipeline = RequestPipeline(
            policyEngine = spyingPolicyEngine,
            approvalGate = object : ApprovalGate {
                override suspend fun requestApproval(request: RequestEnvelope, reason: String): ApprovalResult {
                    callSequence += "approval"
                    approvalCount.incrementAndGet()
                    return approvalResult
                }
            },
            githubAdapter = object : GitHubAdapter {
                override suspend fun dispatch(request: RequestEnvelope, canonicalPath: String?): ToolResult {
                    callSequence += "dispatch"
                    dispatchCount.incrementAndGet()
                    return when (request.operation) {
                        ToolOperation.READ_FILE -> ToolResult.FileContent(
                            canonicalPath ?: SAFE_READ_PATH,
                            SAFE_BRANCH,
                            "0123456789abcdef0123456789abcdef01234567",
                            "aGVsbG8=",
                        )
                        ToolOperation.WRITE_FILE -> ToolResult.FileWritten(
                            canonicalPath ?: "docs/out.md",
                            "0123456789abcdef0123456789abcdef01234567",
                        )
                        ToolOperation.DELETE_FILE -> ToolResult.FileDeleted(
                            canonicalPath ?: "docs/out.md",
                            "0123456789abcdef0123456789abcdef01234567",
                        )
                        ToolOperation.LIST_BRANCHES -> ToolResult.BranchList(listOf(SAFE_BRANCH), false)
                        ToolOperation.CREATE_BRANCH -> ToolResult.BranchCreated(
                            SAFE_BRANCH,
                            "0123456789abcdef0123456789abcdef01234567",
                        )
                        ToolOperation.CREATE_PULL_REQUEST -> ToolResult.PullRequestCreated(1, "https://example.invalid/pr/1")
                    }
                }
            },
            auditSink = PipelineAuditSink(auditEmitter),
            writeCoordinator = InMemoryWriteCoordinator(),
            clock = clock,
        )

        val bridgeService: BridgeService = BridgeService(
            pipeline = pipeline,
            clock = clock,
            requestStore = InMemoryRequestStore(),
            audit = auditEmitter,
        )

        fun permitGuard(owner: String = DEFAULT_PHONE_SESSION_ID): RequestGuard = object : RequestGuard {
            override val owner: String = owner
            override fun check(request: RequestEnvelope, canonicalPath: String?): GuardDecision {
                callSequence += "guard"
                return GuardDecision.Permit(requiresApproval = request.operation.mutating)
            }

            override fun admit(request: RequestEnvelope): GuardDecision = GuardDecision.Permit()
            override fun filter(result: ToolResult): ToolResult = result
        }

        fun requestEnvelope(
            requestId: String,
            principal: Principal,
            operation: ToolOperation = ToolOperation.READ_FILE,
            repo: String = ALLOWED_REPO,
            path: String = SAFE_READ_PATH,
            branch: String = SAFE_BRANCH,
        ): RequestEnvelope {
            val args = when (operation) {
                ToolOperation.READ_FILE -> ReadFileArgs(repo = repo, path = path, ref = branch)
                ToolOperation.WRITE_FILE -> WriteFileArgs(
                    repo = repo,
                    path = path,
                    content = "aGVsbG8=",
                    branch = branch,
                    message = "update",
                )
                ToolOperation.DELETE_FILE -> DeleteFileArgs(
                    repo = repo,
                    path = path,
                    branch = branch,
                    message = "delete",
                )
                ToolOperation.LIST_BRANCHES -> ListBranchesArgs(repo = repo)
                ToolOperation.CREATE_BRANCH -> CreateBranchArgs(repo = repo, newBranch = branch, base = "main")
                ToolOperation.CREATE_PULL_REQUEST -> CreatePullRequestArgs(
                    repo = repo,
                    title = "Test PR",
                    head = branch,
                    base = "main",
                )
            }
            val now = clock.nowMillis()
            return RequestEnvelope(
                contractVersion = ContractVersion.CURRENT,
                requestId = requestId,
                issuedAtMillis = now,
                expiresAtMillis = now + FrameLimits.RELAY_REQUEST_EXPIRY_SECONDS * 1_000L,
                principal = principal,
                operation = operation,
                arguments = args,
            )
        }
    }
}
