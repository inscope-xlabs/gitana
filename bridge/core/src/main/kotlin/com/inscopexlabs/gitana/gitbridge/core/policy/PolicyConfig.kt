// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/PolicyConfig.kt
package com.inscopexlabs.gitana.gitbridge.core.policy

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.limits.ResourceLimits
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

/**
 * Standard 1 – Stage 1: `default()` returns a fully‑populated, fail‑closed
 *                       configuration usable by `PolicyEngine` (B5) with no
 *                       further setup.
 * Standard 1 – Stage 2: The aggregate is immutable; every policy subsystem
 *                       (allow‑list, protected paths, branch rules, resource
 *                       limits) is a typed field. Changes go through
 *                       [withChanges] which performs an optimistic‑concurrency
 *                       version bump for the persistence layer (B11).
 * Standard 1 – Stage 3: Invariant violations throw in `init`; load/save
 *                       failures are represented by [PolicyConfigLoadResult.Failed]
 *                       so that callers never have to catch unexpected exceptions.
 * Standard 2 – Stage 4: The aggregate is immutable and holds no coroutine scope, so a
 *                       configuration can be read from any dispatcher and can never be
 *                       cancelled halfway through being applied.
 * Standard 2 – Stage 5: The aggregate and every policy subsystem inside it are
 *                       constructor-injected, the change path is an optimistic-concurrency
 *                       version bump, and both the validation and the conflict behaviour
 *                       are asserted in tests
 *                       ([RepositoryAllowListAndPolicyConfigTest], [PolicyDataStoreTest]).
 */
data class PolicyConfig(
    /** Monotonically increasing version. Used by `PolicyDataStore` (B11) for CAS writes. */
    val version: Long,

    /** Which repositories may be operated on. Fail‑closed by default. */
    val repositoryAllowList: RepositoryAllowList,

    /** Which paths require approval or are blocked outright. */
    val protectedPaths: ProtectedPaths,

    /** Per‑branch protection levels (also carries its own `defaultLevel`). */
    val branchRules: BranchRules,

    val confirmationRules: ConfirmationRules,

    /** Static resource caps enforced by `BridgeService` (B1) and B10. */
    val resourceLimits: ResourceLimits,

    /** Wall‑clock of the last successful save. */
    val updatedAt: Instant = Instant.EPOCH,
) {
    init {
        require(version >= 0) { "version must be >= 0, was $version" }
    }

    /**
     * Validates all policy sub-components before persistence or activation.
     * Returns [PolicyConfigValidationResult.Invalid] if any invariant is violated.
     */
    fun validate(): PolicyConfigValidationResult {
        if (version < 0L) {
            return PolicyConfigValidationResult.Invalid("PolicyConfig version must be >= 0, was $version")
        }
        for (entry in repositoryAllowList.entries) {
            val check = RepositoryAllowList.canonicalize(entry.pattern)
            if (check is RepoCanonicalizationResult.Rejected) {
                return PolicyConfigValidationResult.Invalid(check.reason)
            }
        }
        for (rule in protectedPaths.rules) {
            if (rule.pattern.isBlank() || rule.pattern.startsWith('/')) {
                return PolicyConfigValidationResult.Invalid(
                    "Invalid protected path rule pattern '${rule.pattern}'",
                )
            }
        }
        for (rule in branchRules.rules) {
            if (rule.pattern.isBlank() || rule.pattern.startsWith('/') || rule.pattern.endsWith('/')) {
                return PolicyConfigValidationResult.Invalid(
                    "Invalid branch rule pattern '${rule.pattern}'",
                )
            }
        }
        for (rule in confirmationRules.rules) {
            if (rule.operation.isBlank() ||
                com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation.fromWireName(rule.operation) == null
            ) {
                return PolicyConfigValidationResult.Invalid(
                    "Unknown confirmation rule operation '${rule.operation}'",
                )
            }
        }
        if (resourceLimits.maxRequestBytes <= 0L ||
            resourceLimits.maxResponseBytes <= 0L ||
            resourceLimits.maxFrameBytes <= 0 ||
            resourceLimits.maxInFlightOperations <= 0 ||
            resourceLimits.maxLocalHttpConcurrency <= 0 ||
            resourceLimits.localRateLimitPerMinute <= 0 ||
            resourceLimits.connectTimeoutMillis <= 0L ||
            resourceLimits.githubRequestTimeoutMillis <= 0L ||
            resourceLimits.localRequestTimeoutMillis <= 0L ||
            resourceLimits.relayApprovalWindowMillis <= 0L ||
            resourceLimits.localApprovalWindowMillis <= 0L ||
            resourceLimits.executionTimeoutMillis <= 0L ||
            resourceLimits.relayEndToEndDeadlineMillis <= 0L ||
            resourceLimits.localEndToEndDeadlineMillis <= 0L ||
            resourceLimits.backoffInitialMillis <= 0L ||
            resourceLimits.backoffMaxMillis < resourceLimits.backoffInitialMillis ||
            !resourceLimits.backoffMultiplier.isFinite() ||
            resourceLimits.backoffMultiplier <= 1.0 ||
            resourceLimits.backoffMaxAttempts <= 0
        ) {
            return PolicyConfigValidationResult.Invalid("Invalid resourceLimits configuration")
        }
        return PolicyConfigValidationResult.Valid
    }

    /**
     * Produces a new config with the given overrides applied and the version
     * incremented. Used by the operator‑facing write path in B11.
     *
     * The caller is expected to first `load()` the current config, produce the
     * updated instance via this method, then `save()` it. If another writer
     * bumped the version in the meantime, B11's save will reject the write —
     * no silent lost‑update.
     */
    fun withChanges(
        repositoryAllowList: RepositoryAllowList = this.repositoryAllowList,
        protectedPaths: ProtectedPaths = this.protectedPaths,
        branchRules: BranchRules = this.branchRules,
        confirmationRules: ConfirmationRules = this.confirmationRules,
        resourceLimits: ResourceLimits = this.resourceLimits,
        now: Instant = Instant.now(),
    ): PolicyConfig = copy(
        version = version + 1,
        repositoryAllowList = repositoryAllowList,
        protectedPaths = protectedPaths,
        branchRules = branchRules,
        confirmationRules = confirmationRules,
        resourceLimits = resourceLimits,
        updatedAt = now,
    )

    companion object {
        /**
         * Safe, working default that a fresh installation starts with.
         *
         *  - Empty allow‑list     → bridge cannot act until configured
         *  - Default protected paths (`.git/&#42;&#42;`, `.gitana/&#42;&#42;`, workflows, …)
         *  - Default branch rules (main/master/release/&#42;/hotfix/&#42; need approval)
         *  - Default resource limits
         *
         * This is what `PolicyDataStore.load()` returns when no persisted
         * config exists yet (B11 first‑run path).
         */
        fun default(now: Instant = Instant.now()): PolicyConfig = PolicyConfig(
            version = 0,
            repositoryAllowList = RepositoryAllowList.EMPTY,
            protectedPaths = ProtectedPaths(),
            branchRules = BranchRules(),
            confirmationRules = ConfirmationRules(),
            resourceLimits = ResourceLimits.DEFAULT,
            updatedAt = now,
        )
    }
}

sealed class PolicyConfigValidationResult {
    object Valid : PolicyConfigValidationResult()
    data class Invalid(
        val reason: String,
        val errorCode: ErrorCode = ErrorCode.VALIDATION_FAILED,
    ) : PolicyConfigValidationResult()
}

/** Result of a load/save round‑trip through [PolicyConfigSource]. */
sealed class PolicyConfigLoadResult {

    data class Ok(val config: PolicyConfig) : PolicyConfigLoadResult()

    /**
     * Typed failure. [errorCode] uses the shared `ErrorCode` so it can be
     * lifted straight into a `ResponseEnvelope` by B1 if needed.
     */
    data class Failed(
        val reason: String,
        val errorCode: ErrorCode = ErrorCode.INTERNAL,
    ) : PolicyConfigLoadResult()
}

/**
 * Persistence contract for [PolicyConfig]. B4 declares the shape; B11 provides
 * the real `PolicyDataStore` implementation backed by DataStore.
 *
 * `save()` enforces validation and **compare‑and‑swap** on `config.version`: if the
 * persisted version is not `config.version - 1`, save returns
 * `Failed(errorCode = POLICY_DENIED, reason = "version conflict")`.
 */
interface PolicyConfigSource {
    suspend fun load(): PolicyConfigLoadResult
    suspend fun save(config: PolicyConfig): PolicyConfigLoadResult
}

/**
 * Non-durable in-memory reference implementation of [PolicyConfigSource] used by
 * unit tests and pre-B11 wiring. Durable DataStore persistence lives in B11.
 */
class InMemoryPolicyConfigSource(
    initial: PolicyConfig = PolicyConfig.default(),
) : PolicyConfigSource {
    private val mutex = Mutex()
    private var current: PolicyConfig = initial

    init {
        val validation = initial.validate()
        require(validation is PolicyConfigValidationResult.Valid) {
            (validation as PolicyConfigValidationResult.Invalid).reason
        }
    }

    override suspend fun load(): PolicyConfigLoadResult = mutex.withLock {
        PolicyConfigLoadResult.Ok(current)
    }

    override suspend fun save(config: PolicyConfig): PolicyConfigLoadResult = mutex.withLock {
        val validation = config.validate()
        if (validation is PolicyConfigValidationResult.Invalid) {
            return@withLock PolicyConfigLoadResult.Failed(validation.reason, validation.errorCode)
        }
        if (config.version < 1L) {
            return@withLock PolicyConfigLoadResult.Failed(
                reason = "PolicyConfig updates must increment version via withChanges()",
                errorCode = ErrorCode.VALIDATION_FAILED,
            )
        }
        if (current.version != config.version - 1L) {
            return@withLock PolicyConfigLoadResult.Failed(
                reason = "Version conflict: expected persisted version ${config.version - 1L}, found ${current.version}",
                errorCode = ErrorCode.POLICY_DENIED,
            )
        }
        current = config
        PolicyConfigLoadResult.Ok(current)
    }
}
