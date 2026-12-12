package com.inscopexlabs.gitana.gitbridge.storage.policy

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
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
import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowListEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.Instant
import java.util.Base64

/**
 * Storage-module implementation of [PolicyConfigSource] backed by a serialized
 * [PolicySnapshotStore].
 *
 * B4 establishes the single authoritative [PolicyConfig] model, validation,
 * CAS versioning, and corrupt-payload fail-closed decoding; B11 provides
 * [AndroidPolicySnapshotStore] backed by Android DataStore Preferences.
 *
 * Standard 2 – Stage 4: Every read and write runs in the caller's scope under a
 *                       mutex, so a cancelled load cancels rather than leaving a
 *                       half-applied configuration behind. [PolicyDataStore] launches
 *                       no coroutine; [AndroidPolicySnapshotStore] owns the one scope
 *                       DataStore needs, on an injected dispatcher, and ends it in a
 *                       suspending [AndroidPolicySnapshotStore.close] that blocks no thread.
 * Standard 2 – Stage 5: The snapshot store is constructor-injected, so the
 *                       serialization, the validation and the version-conflict
 *                       behaviour are driven in unit tests by [InMemoryPolicySnapshotStore]
 *                       and in Robolectric by [AndroidPolicySnapshotStore] ([PolicyDataStoreTest],
 *                       `PolicyDataStoreStage5B11Test`).
 */
interface PolicySnapshotStore {
    suspend fun readRaw(): String?
    suspend fun writeRaw(encoded: String)
}

/**
 * Non-durable in-memory [PolicySnapshotStore] for pure-JVM unit tests.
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

/**
 * Durable [PolicySnapshotStore] backed by Android DataStore Preferences (`RTB-07`, `Q30`).
 *
 * Intentionally provides no `ReplaceFileCorruptionHandler`: corrupt DataStore files
 * raise [CorruptionException] and cause [PolicyDataStore.load] to fail closed rather
 * than silently wiping persisted policy rules.
 */
class AndroidPolicySnapshotStore private constructor(
    private val dataStore: DataStore<Preferences>,
    private val scope: CoroutineScope,
) : PolicySnapshotStore {

    override suspend fun readRaw(): String? = dataStore.data.first()[POLICY_SNAPSHOT_KEY]

    override suspend fun writeRaw(encoded: String) {
        dataStore.edit { preferences ->
            preferences[POLICY_SNAPSHOT_KEY] = encoded
        }
    }

    /** Ends DataStore's scope and waits for it, after which the same file can be opened again. */
    suspend fun close() {
        scope.coroutineContext[Job]?.cancelAndJoin()
    }

    companion object {
        const val DEFAULT_FILE_NAME: String = "gitbridge_policy"
        private val POLICY_SNAPSHOT_KEY = stringPreferencesKey("policy_snapshot")

        fun storageFile(
            context: Context,
            name: String = DEFAULT_FILE_NAME,
        ): File = context.applicationContext.preferencesDataStoreFile(name)

        fun create(
            context: Context,
            name: String = DEFAULT_FILE_NAME,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): AndroidPolicySnapshotStore = create(storageFile(context, name), ioDispatcher)

        fun create(
            file: File,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): AndroidPolicySnapshotStore {
            val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
            val store = PreferenceDataStoreFactory.create(
                corruptionHandler = null,
                scope = scope,
                produceFile = { file },
            )
            return AndroidPolicySnapshotStore(store, scope)
        }
    }
}

class PolicyDataStore(
    private val snapshotStore: PolicySnapshotStore = InMemoryPolicySnapshotStore(),
) : PolicyConfigSource {
    private val mutex = Mutex()

    override suspend fun load(): PolicyConfigLoadResult = mutex.withLock {
        loadUnlocked()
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
        } catch (cancelled: CancellationException) {
            throw cancelled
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
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (corrupt: CorruptionException) {
            return PolicyConfigLoadResult.Failed(
                reason = "Corrupt policy DataStore file: ${corrupt.message ?: corrupt::class.simpleName}",
                errorCode = ErrorCode.VALIDATION_FAILED,
            )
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
        appendLine("schema=2")
        appendLine("version=${config.version}")
        appendLine("updatedAtMillis=${config.updatedAt.toEpochMilli()}")
        appendLine("branchDefault=${config.branchRules.defaultLevel.name}")
        appendLine("confirmationDefault=${config.confirmationRules.unknownOperationLevel.name}")
        appendLine("maxRequestBytes=${config.resourceLimits.maxRequestBytes}")
        appendLine("maxResponseBytes=${config.resourceLimits.maxResponseBytes}")
        appendLine("maxFrameBytes=${config.resourceLimits.maxFrameBytes}")
        appendLine("maxInFlightOperations=${config.resourceLimits.maxInFlightOperations}")
        appendLine("maxLocalHttpConcurrency=${config.resourceLimits.maxLocalHttpConcurrency}")
        appendLine("localRateLimitPerMinute=${config.resourceLimits.localRateLimitPerMinute}")
        appendLine("localRateLimitGlobalPerMinute=${config.resourceLimits.localRateLimitGlobalPerMinute}")
        appendLine("localRateLimitHealthPerMinute=${config.resourceLimits.localRateLimitHealthPerMinute}")
        appendLine("localRateLimitFailedAuthPerMinute=${config.resourceLimits.localRateLimitFailedAuthPerMinute}")
        appendLine("localRateSessionBucketsMax=${config.resourceLimits.localRateSessionBucketsMax}")
        appendLine("localRateSessionIdleMillis=${config.resourceLimits.localRateSessionIdleMillis}")
        appendLine("connectTimeoutMillis=${config.resourceLimits.connectTimeoutMillis}")
        appendLine("githubRequestTimeoutMillis=${config.resourceLimits.githubRequestTimeoutMillis}")
        appendLine("localRequestTimeoutMillis=${config.resourceLimits.localRequestTimeoutMillis}")
        appendLine("relayApprovalWindowMillis=${config.resourceLimits.relayApprovalWindowMillis}")
        appendLine("localApprovalWindowMillis=${config.resourceLimits.localApprovalWindowMillis}")
        appendLine("executionTimeoutMillis=${config.resourceLimits.executionTimeoutMillis}")
        appendLine("relayEndToEndDeadlineMillis=${config.resourceLimits.relayEndToEndDeadlineMillis}")
        appendLine("localEndToEndDeadlineMillis=${config.resourceLimits.localEndToEndDeadlineMillis}")
        appendLine("backoffInitialMillis=${config.resourceLimits.backoffInitialMillis}")
        appendLine("backoffMaxMillis=${config.resourceLimits.backoffMaxMillis}")
        appendLine("backoffMultiplier=${config.resourceLimits.backoffMultiplier}")
        appendLine("backoffMaxAttempts=${config.resourceLimits.backoffMaxAttempts}")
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
        var maxResponseBytes: Long? = null
        var maxFrameBytes: Int? = null
        var maxInFlightOperations: Int? = null
        var maxLocalHttpConcurrency: Int? = null
        var localRateLimitPerMinute: Int? = null
        var localRateLimitGlobalPerMinute: Int? = null
        var localRateLimitHealthPerMinute: Int? = null
        var localRateLimitFailedAuthPerMinute: Int? = null
        var localRateSessionBucketsMax: Int? = null
        var localRateSessionIdleMillis: Long? = null
        var connectTimeoutMillis: Long? = null
        var githubRequestTimeoutMillis: Long? = null
        var localRequestTimeoutMillis: Long? = null
        var relayApprovalWindowMillis: Long? = null
        var localApprovalWindowMillis: Long? = null
        var executionTimeoutMillis: Long? = null
        var relayEndToEndDeadlineMillis: Long? = null
        var localEndToEndDeadlineMillis: Long? = null
        var backoffInitialMillis: Long? = null
        var backoffMaxMillis: Long? = null
        var backoffMultiplier: Double? = null
        var backoffMaxAttempts: Int? = null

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
                "maxResponseBytes" -> maxResponseBytes = value.toLong()
                "maxFrameBytes" -> maxFrameBytes = value.toInt()
                "maxInFlightOperations" -> maxInFlightOperations = value.toInt()
                "maxLocalHttpConcurrency" -> maxLocalHttpConcurrency = value.toInt()
                "localRateLimitPerMinute" -> localRateLimitPerMinute = value.toInt()
                "localRateLimitGlobalPerMinute" -> localRateLimitGlobalPerMinute = value.toInt()
                "localRateLimitHealthPerMinute" -> localRateLimitHealthPerMinute = value.toInt()
                "localRateLimitFailedAuthPerMinute" -> localRateLimitFailedAuthPerMinute = value.toInt()
                "localRateSessionBucketsMax" -> localRateSessionBucketsMax = value.toInt()
                "localRateSessionIdleMillis" -> localRateSessionIdleMillis = value.toLong()
                "connectTimeoutMillis" -> connectTimeoutMillis = value.toLong()
                "githubRequestTimeoutMillis" -> githubRequestTimeoutMillis = value.toLong()
                "localRequestTimeoutMillis" -> localRequestTimeoutMillis = value.toLong()
                "relayApprovalWindowMillis" -> relayApprovalWindowMillis = value.toLong()
                "localApprovalWindowMillis" -> localApprovalWindowMillis = value.toLong()
                "executionTimeoutMillis" -> executionTimeoutMillis = value.toLong()
                "relayEndToEndDeadlineMillis" -> relayEndToEndDeadlineMillis = value.toLong()
                "localEndToEndDeadlineMillis" -> localEndToEndDeadlineMillis = value.toLong()
                "backoffInitialMillis" -> backoffInitialMillis = value.toLong()
                "backoffMaxMillis" -> backoffMaxMillis = value.toLong()
                "backoffMultiplier" -> backoffMultiplier = value.toDouble()
                "backoffMaxAttempts" -> backoffMaxAttempts = value.toInt()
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

        require(schema == 2) { "Unsupported policy schema version: $schema" }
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
            resourceLimits = DefaultResourceLimits(
                maxRequestBytes = requireNotNull(maxRequestBytes),
                maxResponseBytes = requireNotNull(maxResponseBytes),
                maxFrameBytes = requireNotNull(maxFrameBytes),
                maxInFlightOperations = requireNotNull(maxInFlightOperations),
                maxLocalHttpConcurrency = requireNotNull(maxLocalHttpConcurrency),
                localRateLimitPerMinute = requireNotNull(localRateLimitPerMinute),
                // New IR-002 fields: a saved snapshot that lacks them loads the Appendix D defaults
                // rather than failing closed on the whole policy.
                localRateLimitGlobalPerMinute = localRateLimitGlobalPerMinute
                    ?: DefaultResourceLimits.DEFAULT_LOCAL_RATE_LIMIT_GLOBAL_PER_MINUTE,
                localRateLimitHealthPerMinute = localRateLimitHealthPerMinute
                    ?: DefaultResourceLimits.DEFAULT_LOCAL_RATE_LIMIT_HEALTH_PER_MINUTE,
                localRateLimitFailedAuthPerMinute = localRateLimitFailedAuthPerMinute
                    ?: DefaultResourceLimits.DEFAULT_LOCAL_RATE_LIMIT_FAILED_AUTH_PER_MINUTE,
                localRateSessionBucketsMax = localRateSessionBucketsMax
                    ?: DefaultResourceLimits.DEFAULT_LOCAL_RATE_SESSION_BUCKETS_MAX,
                localRateSessionIdleMillis = localRateSessionIdleMillis
                    ?: DefaultResourceLimits.DEFAULT_LOCAL_RATE_SESSION_IDLE_MILLIS,
                connectTimeoutMillis = requireNotNull(connectTimeoutMillis),
                githubRequestTimeoutMillis = requireNotNull(githubRequestTimeoutMillis),
                localRequestTimeoutMillis = requireNotNull(localRequestTimeoutMillis),
                relayApprovalWindowMillis = requireNotNull(relayApprovalWindowMillis),
                localApprovalWindowMillis = requireNotNull(localApprovalWindowMillis),
                executionTimeoutMillis = requireNotNull(executionTimeoutMillis),
                relayEndToEndDeadlineMillis = requireNotNull(relayEndToEndDeadlineMillis),
                localEndToEndDeadlineMillis = requireNotNull(localEndToEndDeadlineMillis),
                backoffInitialMillis = requireNotNull(backoffInitialMillis),
                backoffMaxMillis = requireNotNull(backoffMaxMillis),
                backoffMultiplier = requireNotNull(backoffMultiplier),
                backoffMaxAttempts = requireNotNull(backoffMaxAttempts),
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
