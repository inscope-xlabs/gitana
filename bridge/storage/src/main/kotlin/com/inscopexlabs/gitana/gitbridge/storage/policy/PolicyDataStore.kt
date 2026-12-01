package com.inscopexlabs.gitana.gitbridge.storage.policy

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchProtectionLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRule
import com.inscopexlabs.gitana.gitbridge.core.policy.BranchRules
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationLevel
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationRule
import com.inscopexlabs.gitana.gitbridge.core.policy.ConfirmationRules
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigLoadResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigSource
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfigValidationResult
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPathRule
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectedPaths
import com.inscopexlabs.gitana.gitbridge.core.policy.ProtectionMode
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import com.inscopexlabs.gitana.gitbridge.core.policy.ResourceLimits
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.Base64

/**
 * Storage-module implementation of [PolicyConfigSource] backed by a serialized
 * [PolicySnapshotStore].
 *
 * B4 establishes the single authoritative [PolicyConfig] model, validation,
 * CAS versioning, and corrupt-payload fail-closed decoding; B11 swaps the
 * default in-memory [PolicySnapshotStore] for durable Android DataStore backing.
 *
 * Standard 2 – Stage 4: Every read and write runs in the caller's scope under a
 *                       mutex, so a cancelled load cancels rather than leaving a
 *                       half-applied configuration behind, and the store never
 *                       launches a coroutine or owns a scope of its own.
 * Standard 2 – Stage 5: The snapshot store is constructor-injected, so the
 *                       serialization, the validation and the version-conflict
 *                       behaviour are all driven in tests by an in-memory double
 *                       with no Android runtime ([PolicyDataStoreTest]).
 */
interface PolicySnapshotStore {
    suspend fun readRaw(): String?
    suspend fun writeRaw(encoded: String)
}

/**
 * Non-durable in-memory [PolicySnapshotStore] placeholder prior to B11 DataStore wiring.
 */
class InMemoryPolicySnapshotStore(
    initialRaw: String? = null,
) : PolicySnapshotStore {
    private var raw: String? = initialRaw

    override suspend fun readRaw(): String? = raw

    override suspend fun writeRaw(encoded: String) {
        raw = encoded
    }
}

class PolicyDataStore(
    private val snapshotStore: PolicySnapshotStore = InMemoryPolicySnapshotStore(),
) : PolicyConfigSource {
    private val mutex = Mutex()

    override suspend fun load(): PolicyConfigLoadResult = mutex.withLock {
        val raw = try {
            snapshotStore.readRaw()
        } catch (e: Exception) {
            return@withLock PolicyConfigLoadResult.Failed(
                reason = "Policy storage read failed: ${e.message ?: e::class.simpleName}",
                errorCode = ErrorCode.INTERNAL,
            )
        }
        if (raw == null) {
            return@withLock PolicyConfigLoadResult.Ok(PolicyConfig.default())
        }
        return@withLock decode(raw)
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

        val current = when (val existing = loadUnlocked()) {
            is PolicyConfigLoadResult.Ok -> existing.config
            is PolicyConfigLoadResult.Failed -> return@withLock existing
        }
        if (current.version != config.version - 1L) {
            return@withLock PolicyConfigLoadResult.Failed(
                reason = "Version conflict: expected persisted version ${config.version - 1L}, found ${current.version}",
                errorCode = ErrorCode.POLICY_DENIED,
            )
        }

        val encoded = encode(config)
        try {
            snapshotStore.writeRaw(encoded)
        } catch (e: Exception) {
            return@withLock PolicyConfigLoadResult.Failed(
                reason = "Policy storage write failed: ${e.message ?: e::class.simpleName}",
                errorCode = ErrorCode.INTERNAL,
            )
        }
        PolicyConfigLoadResult.Ok(config)
    }

    private suspend fun loadUnlocked(): PolicyConfigLoadResult {
        val raw = try {
            snapshotStore.readRaw()
        } catch (e: Exception) {
            return PolicyConfigLoadResult.Failed(
                reason = "Policy storage read failed: ${e.message ?: e::class.simpleName}",
                errorCode = ErrorCode.INTERNAL,
            )
        }
        if (raw == null) {
            return PolicyConfigLoadResult.Ok(PolicyConfig.default())
        }
        return decode(raw)
    }

    internal fun encode(config: PolicyConfig): String = buildString {
        appendLine("schema=1")
        appendLine("version=${config.version}")
        appendLine("updatedAtMillis=${config.updatedAt.toEpochMilli()}")
        appendLine("branchDefault=${config.branchRules.defaultLevel.name}")
        appendLine("confirmationDefault=${config.confirmationRules.unknownOperationLevel.name}")
        appendLine("maxRequestBytes=${config.resourceLimits.maxRequestBytes}")
        appendLine("maxFilesPerRequest=${config.resourceLimits.maxFilesPerRequest}")
        appendLine("maxConcurrentRequests=${config.resourceLimits.maxConcurrentRequests}")
        appendLine("maxUploadBytes=${config.resourceLimits.maxUploadBytes}")
        appendLine("maxDispatchDurationSeconds=${config.resourceLimits.maxDispatchDurationSeconds}")
        for (entry in config.repositoryAllowList.entries) {
            appendLine("allow=${b64(entry.canonicalName)}|${b64(entry.note)}")
        }
        for (rule in config.protectedPaths.rules) {
            appendLine("path=${b64(rule.pattern)}|${rule.mode.name}|${b64(rule.reason)}")
        }
        for (rule in config.branchRules.rules) {
            appendLine("branch=${b64(rule.pattern)}|${rule.level.name}|${b64(rule.reason)}")
        }
        for (rule in config.confirmationRules.rules) {
            appendLine("confirm=${b64(rule.operation)}|${rule.level.name}|${b64(rule.reason)}")
        }
    }

    internal fun decode(raw: String): PolicyConfigLoadResult = try {
        val lines = raw.lineSequence()
            .map { it.trimEnd('\r') }
            .filter { it.isNotEmpty() }
            .toList()
        require(lines.isNotEmpty()) { "Empty policy payload" }

        var schema: Int? = null
        var version: Long? = null
        var updatedAtMillis: Long? = null
        var branchDefault: BranchProtectionLevel? = null
        var confirmationDefault: ConfirmationLevel? = null
        var maxRequestBytes: Long? = null
        var maxFilesPerRequest: Int? = null
        var maxConcurrentRequests: Int? = null
        var maxUploadBytes: Long? = null
        var maxDispatchDurationSeconds: Long? = null

        val allowEntries = mutableListOf<RepositoryAllowListEntry>()
        val pathRules = mutableListOf<ProtectedPathRule>()
        val branchRules = mutableListOf<BranchRule>()
        val confirmRules = mutableListOf<ConfirmationRule>()

        for (line in lines) {
            val eq = line.indexOf('=')
            require(eq > 0) { "Malformed line in policy payload" }
            val key = line.substring(0, eq)
            val value = line.substring(eq + 1)
            when (key) {
                "schema" -> schema = value.toInt()
                "version" -> version = value.toLong()
                "updatedAtMillis" -> updatedAtMillis = value.toLong()
                "branchDefault" -> branchDefault = BranchProtectionLevel.valueOf(value)
                "confirmationDefault" -> confirmationDefault = ConfirmationLevel.valueOf(value)
                "maxRequestBytes" -> maxRequestBytes = value.toLong()
                "maxFilesPerRequest" -> maxFilesPerRequest = value.toInt()
                "maxConcurrentRequests" -> maxConcurrentRequests = value.toInt()
                "maxUploadBytes" -> maxUploadBytes = value.toLong()
                "maxDispatchDurationSeconds" -> maxDispatchDurationSeconds = value.toLong()
                "allow" -> {
                    val parts = value.split('|')
                    require(parts.size == 2) { "Malformed allow entry" }
                    allowEntries += RepositoryAllowListEntry(
                        pattern = unb64(parts[0]),
                        note = unb64(parts[1]),
                    )
                }
                "path" -> {
                    val parts = value.split('|')
                    require(parts.size == 3) { "Malformed protected path rule" }
                    pathRules += ProtectedPathRule(
                        pattern = unb64(parts[0]),
                        mode = ProtectionMode.valueOf(parts[1]),
                        reason = unb64(parts[2]),
                    )
                }
                "branch" -> {
                    val parts = value.split('|')
                    require(parts.size == 3) { "Malformed branch rule" }
                    branchRules += BranchRule(
                        pattern = unb64(parts[0]),
                        level = BranchProtectionLevel.valueOf(parts[1]),
                        reason = unb64(parts[2]),
                    )
                }
                "confirm" -> {
                    val parts = value.split('|')
                    require(parts.size == 3) { "Malformed confirmation rule" }
                    confirmRules += ConfirmationRule(
                        operation = unb64(parts[0]),
                        level = ConfirmationLevel.valueOf(parts[1]),
                        reason = unb64(parts[2]),
                    )
                }
                else -> throw IllegalArgumentException("Unknown policy key '$key'")
            }
        }

        require(schema == 1) { "Unsupported policy schema version: $schema" }
        val config = PolicyConfig(
            version = requireNotNull(version) { "Missing version" },
            repositoryAllowList = RepositoryAllowList(allowEntries),
            protectedPaths = ProtectedPaths(pathRules),
            branchRules = BranchRules(
                rules = branchRules,
                defaultLevel = requireNotNull(branchDefault) { "Missing branchDefault" },
            ),
            confirmationRules = ConfirmationRules(
                rules = confirmRules,
                unknownOperationLevel = requireNotNull(confirmationDefault) { "Missing confirmationDefault" },
            ),
            resourceLimits = ResourceLimits(
                maxRequestBytes = requireNotNull(maxRequestBytes),
                maxFilesPerRequest = requireNotNull(maxFilesPerRequest),
                maxConcurrentRequests = requireNotNull(maxConcurrentRequests),
                maxUploadBytes = requireNotNull(maxUploadBytes),
                maxDispatchDurationSeconds = requireNotNull(maxDispatchDurationSeconds),
            ),
            updatedAt = Instant.ofEpochMilli(requireNotNull(updatedAtMillis)),
        )
        when (val validation = config.validate()) {
            PolicyConfigValidationResult.Valid -> PolicyConfigLoadResult.Ok(config)
            is PolicyConfigValidationResult.Invalid ->
                PolicyConfigLoadResult.Failed(validation.reason, validation.errorCode)
        }
    } catch (e: Exception) {
        PolicyConfigLoadResult.Failed(
            reason = "Corrupt persisted policy config: ${e.message ?: e::class.simpleName}",
            errorCode = ErrorCode.VALIDATION_FAILED,
        )
    }

    private fun b64(text: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))

    private fun unb64(encoded: String): String =
        String(Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8)
}
