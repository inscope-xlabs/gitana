package com.inscopexlabs.gitana.gitbridge.core.application

import com.inscopexlabs.gitana.gitbridge.contracts.envelope.RequestEnvelope
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreateBranchArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.CreatePullRequestArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.DeleteFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ListBranchesArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.contracts.tool.WriteFileArgs
import com.inscopexlabs.gitana.gitbridge.core.policy.PathNormalizationResult
import com.inscopexlabs.gitana.gitbridge.core.policy.PathNormalizer
import com.inscopexlabs.gitana.gitbridge.core.policy.RepoCanonicalizationResult
import com.inscopexlabs.gitana.gitbridge.core.policy.RepositoryAllowList
import com.inscopexlabs.gitana.gitbridge.core.ports.ClockPort
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.Locale

/**
 * RTB-45 duplicate detection & idempotent replay (`Q33`, `Q34`, `RTB-43`, `RTB-44`, `RTB-D26`).
 *
 * Call after B2 path normalization when available; falls back to [PathNormalizer] for path-bearing
 * operations. Default retention window is 24 hours (`86_400_000` ms per `DV-RTB-DUPLICATE-WINDOW-S`,
 * owner default P7).
 *
 * Standard 1 – Stage 1: fingerprint + claim/complete/replay happy path for all six operations;
 *                       content is nested-hashed, never stored (`Q33`).
 * Standard 1 – Stage 2: [DuplicateRecordStore] injected; [ClockPort]/constructor wiring;
 *                       BridgeService / RequestPipeline / BridgeGraph bound; process-memory only.
 * Standard 1 – Stage 3: blank requestId refused; requestId/fingerprint conflict → REPLAY_DETECTED;
 *                       capacity exceeded fails closed; OUTCOME_UNKNOWN never blindly replayed or
 *                       pruned; SUCCEEDED expires after retention; clock rollback retains entries;
 *                       confirmed FAILED releases only via [releaseConfirmedFailure] (B9).
 *                       Covered by [DuplicateDetectionB8Test].
 */
class DuplicateDetector(
    private val store: DuplicateRecordStore = InMemoryDuplicateRecordStore(),
    val retentionWindowMillis: Long = DEFAULT_RETENTION_WINDOW_MILLIS,
    private val clockMillis: () -> Long = System::currentTimeMillis,
) {
    constructor(
        store: DuplicateRecordStore = InMemoryDuplicateRecordStore(),
        retentionWindowMillis: Long = DEFAULT_RETENTION_WINDOW_MILLIS,
        clock: ClockPort,
    ) : this(store, retentionWindowMillis, clock::nowMillis)

    private val pathNormalizer = PathNormalizer()

    init {
        require(retentionWindowMillis > 0) { "Duplicate retention window must be positive" }
    }

    /** Hashes operation + typed canonical arguments; content/bodies are nested-hashed, never stored. */
    fun fingerprint(request: RequestEnvelope, normalizedPath: String? = null): String {
        val fields = CanonicalFields()
        fields.add("operation", request.operation.wireName)
        fields.add("repo", canonicalRepo(request.arguments.repo))
        when (val a = request.arguments) {
            is ListBranchesArgs -> {
                require(request.operation == ToolOperation.LIST_BRANCHES) { "Operation/arguments mismatch" }
                fields.add("page", a.page?.toString())
                fields.add("per_page", a.perPage?.toString())
            }
            is CreateBranchArgs -> {
                require(request.operation == ToolOperation.CREATE_BRANCH) { "Operation/arguments mismatch" }
                fields.add("base", canonicalBranch(a.base))
                fields.add("new_branch", canonicalBranch(a.newBranch))
            }
            is ReadFileArgs -> {
                require(request.operation == ToolOperation.READ_FILE) { "Operation/arguments mismatch" }
                fields.add("path", canonicalPath(normalizedPath, a.path))
                fields.add("ref", canonicalBranch(a.ref))
            }
            is WriteFileArgs -> {
                require(request.operation == ToolOperation.WRITE_FILE) { "Operation/arguments mismatch" }
                fields.add("path", canonicalPath(normalizedPath, a.path))
                fields.add("content_sha256", sha256(a.content))
                fields.add("branch", canonicalBranch(a.branch))
                fields.add("message", a.message)
            }
            is DeleteFileArgs -> {
                require(request.operation == ToolOperation.DELETE_FILE) { "Operation/arguments mismatch" }
                fields.add("path", canonicalPath(normalizedPath, a.path))
                fields.add("branch", canonicalBranch(a.branch))
                fields.add("message", a.message)
            }
            is CreatePullRequestArgs -> {
                require(request.operation == ToolOperation.CREATE_PULL_REQUEST) { "Operation/arguments mismatch" }
                fields.add("head", canonicalBranch(a.head))
                fields.add("base", canonicalBranch(a.base))
                fields.add("title", a.title)
                fields.add("body_sha256", a.body?.let(::sha256))
            }
        }
        return sha256(fields.value())
    }

    fun check(request: RequestEnvelope, normalizedPath: String? = null): DuplicateDecision {
        require(request.requestId.isNotBlank()) { "request_id must not be blank" }
        val now = clockMillis()
        val candidate = DuplicateRecord(
            requestId = request.requestId,
            fingerprint = fingerprint(request, normalizedPath),
            createdAtMillis = now,
            status = DuplicateStatus.IN_PROGRESS,
            result = null,
        )
        return when (val claim = store.claim(candidate, now, retentionWindowMillis)) {
            DuplicateClaim.Claimed -> DuplicateDecision.NewRequest(candidate.fingerprint)
            DuplicateClaim.ExistingInProgress -> DuplicateDecision.InProgress(candidate.fingerprint)
            DuplicateClaim.ExistingOutcomeUnknown -> DuplicateDecision.OutcomeUnknown(candidate.fingerprint)
            is DuplicateClaim.ExistingSucceeded -> DuplicateDecision.Replay(candidate.fingerprint, claim.result)
            DuplicateClaim.RequestIdConflict -> DuplicateDecision.RequestIdConflict
            DuplicateClaim.CapacityExceeded -> DuplicateDecision.CapacityExceeded
        }
    }

    fun recordSuccess(requestId: String, fingerprint: String, result: ToolResult): Boolean =
        store.complete(requestId, fingerprint, result, clockMillis(), retentionWindowMillis)

    fun markOutcomeUnknown(requestId: String, fingerprint: String): Boolean =
        store.markOutcomeUnknown(requestId, fingerprint, clockMillis())

    fun cachedResult(requestId: String, fingerprint: String): ToolResult? =
        store.findSucceededResult(requestId, fingerprint, clockMillis(), retentionWindowMillis)

    /** Only for a definitive pre-dispatch failure. Never releases OUTCOME_UNKNOWN or SUCCEEDED. */
    fun releaseBeforeDispatch(requestId: String, fingerprint: String): Boolean =
        store.releaseBeforeDispatch(requestId, fingerprint)

    /** Releases an OUTCOME_UNKNOWN entry only after B9 read-back proves the mutation definitely FAILED. */
    fun releaseConfirmedFailure(requestId: String, fingerprint: String): Boolean =
        store.releaseConfirmedFailure(requestId, fingerprint)

    private fun canonicalRepo(rawRepo: String): String =
        when (val result = RepositoryAllowList.canonicalize(rawRepo)) {
            is RepoCanonicalizationResult.Canonical -> result.canonicalName
            is RepoCanonicalizationResult.Rejected -> rawRepo.trim().lowercase(Locale.ROOT)
        }

    private fun canonicalPath(normalizedPath: String?, rawPath: String): String =
        normalizedPath ?: when (val norm = pathNormalizer.normalize(rawPath)) {
            is PathNormalizationResult.Normalized -> norm.path
            is PathNormalizationResult.Rejected -> rawPath
        }

    private fun canonicalBranch(rawBranch: String): String =
        rawBranch.removePrefix("refs/heads/")

    companion object {
        /** `DV-RTB-DUPLICATE-WINDOW-S` = 86,400 seconds (24 hours), approved in `Q34` / `RTB-D26`. */
        const val DEFAULT_RETENTION_WINDOW_MILLIS: Long = 24L * 60L * 60L * 1000L
    }
}

sealed interface DuplicateDecision {
    data class NewRequest(val fingerprint: String) : DuplicateDecision
    data class InProgress(val fingerprint: String) : DuplicateDecision
    data class OutcomeUnknown(val fingerprint: String) : DuplicateDecision
    data class Replay(val fingerprint: String, val result: ToolResult) : DuplicateDecision
    data object RequestIdConflict : DuplicateDecision
    data object CapacityExceeded : DuplicateDecision
}

enum class DuplicateStatus { IN_PROGRESS, SUCCEEDED, OUTCOME_UNKNOWN }

/** Result is process-memory-only (`Q33`); do not persist this object or log its result. */
data class DuplicateRecord(
    val requestId: String,
    val fingerprint: String,
    val createdAtMillis: Long,
    val status: DuplicateStatus,
    val result: ToolResult?,
) {
    override fun toString(): String =
        "DuplicateRecord(requestId=$requestId, fingerprint=$fingerprint, createdAtMillis=$createdAtMillis, status=$status, result=<redacted>)"
}

sealed interface DuplicateClaim {
    data object Claimed : DuplicateClaim
    data object ExistingInProgress : DuplicateClaim
    data object ExistingOutcomeUnknown : DuplicateClaim
    data class ExistingSucceeded(val result: ToolResult) : DuplicateClaim
    data object RequestIdConflict : DuplicateClaim
    data object CapacityExceeded : DuplicateClaim
}

/** Atomic repository boundary. Durable implementations may persist metadata, never result content (`Q33`). */
interface DuplicateRecordStore {
    fun claim(candidate: DuplicateRecord, nowMillis: Long, retentionWindowMillis: Long): DuplicateClaim
    fun complete(requestId: String, fingerprint: String, result: ToolResult, nowMillis: Long, retentionWindowMillis: Long): Boolean
    fun markOutcomeUnknown(requestId: String, fingerprint: String, nowMillis: Long): Boolean
    fun findSucceededResult(requestId: String, fingerprint: String, nowMillis: Long, retentionWindowMillis: Long): ToolResult?
    fun releaseBeforeDispatch(requestId: String, fingerprint: String): Boolean
    fun releaseConfirmedFailure(requestId: String, fingerprint: String): Boolean = false
}

/**
 * Bounded process-local implementation holding cached replay results (`Q33`).
 *
 * Standard 1 – Stage 1: claim / complete / replay / release happy paths.
 * Standard 1 – Stage 3: capacity ceiling, fingerprint conflict, SUCCEEDED-only prune,
 *                       OUTCOME_UNKNOWN retention, clock-rollback safety.
 */
class InMemoryDuplicateRecordStore(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) : DuplicateRecordStore {
    private val records = LinkedHashMap<String, DuplicateRecord>()

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    @Synchronized
    override fun claim(candidate: DuplicateRecord, nowMillis: Long, retentionWindowMillis: Long): DuplicateClaim {
        prune(nowMillis, retentionWindowMillis)
        val old = records[candidate.requestId]
        if (old != null) {
            if (old.fingerprint != candidate.fingerprint) return DuplicateClaim.RequestIdConflict
            return when (old.status) {
                DuplicateStatus.IN_PROGRESS -> DuplicateClaim.ExistingInProgress
                DuplicateStatus.OUTCOME_UNKNOWN -> DuplicateClaim.ExistingOutcomeUnknown
                DuplicateStatus.SUCCEEDED -> old.result?.let(DuplicateClaim::ExistingSucceeded)
                    ?: DuplicateClaim.ExistingInProgress
            }
        }
        if (records.size >= maxEntries) return DuplicateClaim.CapacityExceeded
        records[candidate.requestId] = candidate
        return DuplicateClaim.Claimed
    }

    @Synchronized
    override fun complete(
        requestId: String,
        fingerprint: String,
        result: ToolResult,
        nowMillis: Long,
        retentionWindowMillis: Long,
    ): Boolean {
        prune(nowMillis, retentionWindowMillis)
        val old = records[requestId] ?: return false
        if (old.fingerprint != fingerprint) return false
        if (old.status != DuplicateStatus.IN_PROGRESS && old.status != DuplicateStatus.OUTCOME_UNKNOWN) return false
        records[requestId] = old.copy(
            createdAtMillis = nowMillis,
            status = DuplicateStatus.SUCCEEDED,
            result = result,
        )
        return true
    }

    @Synchronized
    override fun markOutcomeUnknown(requestId: String, fingerprint: String, nowMillis: Long): Boolean {
        val old = records[requestId]
        if (old == null) {
            if (records.size >= maxEntries) return false
            records[requestId] = DuplicateRecord(
                requestId = requestId,
                fingerprint = fingerprint,
                createdAtMillis = nowMillis,
                status = DuplicateStatus.OUTCOME_UNKNOWN,
                result = null,
            )
            return true
        }
        if (old.fingerprint != fingerprint || old.status == DuplicateStatus.SUCCEEDED) return false
        records[requestId] = old.copy(status = DuplicateStatus.OUTCOME_UNKNOWN, result = null)
        return true
    }

    @Synchronized
    override fun findSucceededResult(
        requestId: String,
        fingerprint: String,
        nowMillis: Long,
        retentionWindowMillis: Long,
    ): ToolResult? {
        prune(nowMillis, retentionWindowMillis)
        val old = records[requestId] ?: return null
        if (old.fingerprint != fingerprint || old.status != DuplicateStatus.SUCCEEDED) return null
        return old.result
    }

    @Synchronized
    override fun releaseBeforeDispatch(requestId: String, fingerprint: String): Boolean {
        val old = records[requestId] ?: return false
        if (old.fingerprint != fingerprint || old.status != DuplicateStatus.IN_PROGRESS) return false
        records.remove(requestId)
        return true
    }

    @Synchronized
    override fun releaseConfirmedFailure(requestId: String, fingerprint: String): Boolean {
        val old = records[requestId] ?: return false
        if (old.fingerprint != fingerprint || old.status != DuplicateStatus.OUTCOME_UNKNOWN) return false
        records.remove(requestId)
        return true
    }

    private fun prune(now: Long, window: Long) {
        val iterator = records.entries.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next().value
            // Only expire SUCCEEDED records past retention; active and OUTCOME_UNKNOWN entries survive for safety/reconciliation.
            // Clock rollback retains entries (fail closed).
            if (record.status == DuplicateStatus.SUCCEEDED &&
                now >= record.createdAtMillis &&
                now - record.createdAtMillis >= window
            ) {
                iterator.remove()
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 1_024
    }
}

/** Length-prefixing makes the canonical input unambiguous, including nullable fields. */
private class CanonicalFields {
    private val value = StringBuilder()
    fun add(name: String, field: String?) {
        value.append(name.length).append(':').append(name)
        if (field == null) {
            value.append("-1:")
        } else {
            val length = field.toByteArray(StandardCharsets.UTF_8).size
            value.append(length).append(':').append(field)
        }
    }
    fun value(): String = value.toString()
}

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(StandardCharsets.UTF_8))
    .joinToString("") { "%02x".format(it) }
