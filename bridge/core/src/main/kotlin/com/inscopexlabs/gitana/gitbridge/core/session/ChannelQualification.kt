// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/ChannelQualification.kt
package com.inscopexlabs.gitana.gitbridge.core.session

/**
 * Result of a single channel-qualification probe (XGN-30).
 */
enum class ProbeResult {
    PASS,
    FAIL,
    INCONCLUSIVE,
}

/**
 * Channel tier granted to a chat application after the application probes
 * (PRB-01 … PRB-12). Tier C is required before agent-written content is enabled.
 */
enum class ChannelTier {
    /** Not usable for Composed GET. */
    NONE,

    /** Status and simple navigation only; no agent-written content. */
    A,

    /** Limited composition; agent-written content still off. */
    B,

    /** Full composition including agent-written content (after E9 probe pass). */
    C,
}

/**
 * One recorded probe observation.
 *
 * @property probeId PRB-01 … PRB-28.
 * @property result PASS / FAIL / INCONCLUSIVE.
 * @property measured Optional measured values (URL length, prompt count, …).
 * @property notes Sanitized operator-visible note; never contains credentials,
 *   query strings or agent-written content (E9 / XGN-20 §12).
 */
data class ProbeObservation(
    val probeId: String,
    val result: ProbeResult,
    val measured: Map<String, String> = emptyMap(),
    val notes: String = "",
)

/**
 * Qualification record for one (application, plan, mode) combination.
 */
data class ChannelQualificationRecord(
    val applicationId: String,
    val plan: String,
    val mode: String,
    val observations: List<ProbeObservation>,
    val applicationTier: ChannelTier,
    val implementationQualified: Boolean,
    val agentContentEnabled: Boolean,
    val recordedAtMillis: Long,
)

/**
 * Why a concurrent-delivery decision was made.
 */
enum class ConcurrentDeliveryDecision {
    /** This delivery is the single one that may proceed. */
    FORWARD,

    /** A sibling delivery already claimed the capability; refuse. */
    REJECT_CONCURRENT,
}

/**
 * Outcome of the concurrent-delivery check (E9: two concurrent deliveries
 * forward exactly one).
 */
sealed class ConcurrentDeliveryResult {
    data class Forward(val claimId: String) : ConcurrentDeliveryResult()
    data class Reject(val reason: String) : ConcurrentDeliveryResult()
}

/**
 * Phone-side channel qualification and verification controls (E9, XGN-30, XGN-20 §12).
 *
 * Responsibilities:
 * - Record probe results PRB-01 … PRB-28 for a named chat application.
 * - Apply the deterministic channel decision matrix (XGN-30 §4).
 * - Gate agent-written content: enabled only when the application reaches
 *   tier C **and** the implementation probes qualify.
 * - Prove (by construction) that no content or query strings are stored or
 *   logged in this component: only probe IDs, results and sanitized notes.
 * - Offline fail-fast: when the device reports offline, every probe and every
 *   concurrent-delivery claim fails immediately.
 * - Two concurrent deliveries forward exactly one (claim registry).
 *
 * Standard 1 – Stage 1: record probes, compute tier, gate agent content;
 *                       concurrent claim forwards exactly one.
 * Standard 1 – Stage 2: decision matrix wired from XGN-30; offline flag and
 *                       claim registry injected; records are immutable.
 * Standard 1 – Stage 3: missing decisive probes → not tier C; offline →
 *                       fail-fast; duplicate concurrent claim → reject;
 *                       notes never carry query strings or content.
 *
 * No probe in this suite is executed by this class; it only records outcomes
 * supplied by the operator or by an external probe harness (XGN-30 §1).
 */
class ChannelQualificationService(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val isOffline: () -> Boolean = { false },
) {

    private val records = LinkedHashMap<String, ChannelQualificationRecord>()
    /** In-flight capability claims: capability value → claim id. */
    private val claims = LinkedHashMap<String, String>()

    /**
     * Records the full probe suite for one application and returns the
     * resulting qualification. Offline → every probe treated as INCONCLUSIVE
     * and agent content stays off.
     */
    fun record(
        applicationId: String,
        plan: String,
        mode: String,
        observations: List<ProbeObservation>,
    ): ChannelQualificationRecord {
        if (isOffline()) {
            val offlineObs = observations.map {
                it.copy(
                    result = ProbeResult.INCONCLUSIVE,
                    measured = emptyMap(),
                    notes = "offline; probe not run",
                )
            }.ifEmpty {
                listOf(
                    ProbeObservation(
                        probeId = "PRB-OFFLINE",
                        result = ProbeResult.INCONCLUSIVE,
                        notes = "device offline; fail-fast",
                    ),
                )
            }
            val record = ChannelQualificationRecord(
                applicationId = applicationId,
                plan = plan,
                mode = mode,
                observations = offlineObs,
                applicationTier = ChannelTier.NONE,
                implementationQualified = false,
                agentContentEnabled = false,
                recordedAtMillis = clock(),
            )
            synchronized(records) {
                records[key(applicationId, plan, mode)] = record
            }
            return record
        }

        val sanitized = observations.map { obs ->
            obs.copy(
                measured = obs.measured.mapValues { (_, v) -> sanitizeNote(v) },
                notes = sanitizeNote(obs.notes),
            )
        }
        val byId = sanitized.associateBy { it.probeId }
        val appTier = decideApplicationTier(byId)
        val implOk = decideImplementationQualified(byId)
        val agentOk = appTier == ChannelTier.C && implOk

        val record = ChannelQualificationRecord(
            applicationId = applicationId,
            plan = plan,
            mode = mode,
            observations = sanitized,
            applicationTier = appTier,
            implementationQualified = implOk,
            agentContentEnabled = agentOk,
            recordedAtMillis = clock(),
        )
        synchronized(records) {
            records[key(applicationId, plan, mode)] = record
        }
        return record
    }

    /** Latest qualification for the application, or null. */
    fun qualification(applicationId: String, plan: String = "", mode: String = ""): ChannelQualificationRecord? =
        synchronized(records) {
            records[key(applicationId, plan, mode)]
        }

    /** Immutable snapshot of all recorded qualifications, newest first. */
    fun listRecords(): List<ChannelQualificationRecord> =
        synchronized(records) {
            records.values.sortedByDescending { it.recordedAtMillis }
        }

    /**
     * Whether agent-written content is enabled for this application.
     * Used by [DraftCommandService] as the per-session opt-in gate (E7/E9).
     */
    fun agentContentEnabled(applicationId: String, plan: String = "", mode: String = ""): Boolean =
        qualification(applicationId, plan, mode)?.agentContentEnabled == true

    /**
     * Concurrent-delivery claim: exactly one of two concurrent presentations
     * of the same capability may proceed (E9, XGN-10 P-18, PRB-15).
     *
     * Returns [ConcurrentDeliveryResult.Forward] for the winner and
     * [ConcurrentDeliveryResult.Reject] for the loser. Offline → reject.
     */
    fun claimDelivery(capabilityValue: String, claimId: String): ConcurrentDeliveryResult {
        if (isOffline()) {
            return ConcurrentDeliveryResult.Reject("device offline; fail-fast")
        }
        if (capabilityValue.isBlank() || claimId.isBlank()) {
            return ConcurrentDeliveryResult.Reject("missing capability or claim id")
        }
        synchronized(claims) {
            val existing = claims[capabilityValue]
            return when {
                existing == null -> {
                    claims[capabilityValue] = claimId
                    ConcurrentDeliveryResult.Forward(claimId)
                }
                existing == claimId -> ConcurrentDeliveryResult.Forward(claimId)
                else -> ConcurrentDeliveryResult.Reject(
                    "concurrent delivery; claim $existing already holds the capability",
                )
            }
        }
    }

    /** Releases a claim after the delivery completes (success or refusal). */
    fun releaseDelivery(capabilityValue: String, claimId: String) {
        synchronized(claims) {
            if (claims[capabilityValue] == claimId) {
                claims.remove(capabilityValue)
            }
        }
    }

    /**
     * Redacts any substring that looks like a query string, capability or
     * long content blob. E9 / XGN-20 §12: no content or query strings stored
     * or logged.
     */
    internal fun sanitizeNote(raw: String): String {
        if (raw.isEmpty()) return raw
        var s = raw
        // Strip query-string-like segments.
        s = QUERY_LIKE.replace(s, "[redacted-query]")
        // Strip capability values.
        s = CAP_LIKE.replace(s, "cap_[redacted]")
        // Bound length so a note cannot hold agent content.
        if (s.length > MAX_NOTE_CHARS) {
            s = s.take(MAX_NOTE_CHARS) + "…"
        }
        return s
    }

    // --- decision matrix (XGN-30 §4) ------------------------------------------

    private fun decideApplicationTier(byId: Map<String, ProbeObservation>): ChannelTier {
        fun r(id: String): ProbeResult = byId[id]?.result ?: ProbeResult.INCONCLUSIVE

        // A1
        if (r("PRB-01") != ProbeResult.PASS || r("PRB-03") != ProbeResult.PASS) {
            return ChannelTier.NONE
        }
        // A2
        val prb12 = byId["PRB-12"]
        if (prb12 != null && prb12.measured["execution"] != null &&
            prb12.measured["execution"] != "none"
        ) {
            return ChannelTier.NONE
        }
        // A3
        if (prb12 != null && prb12.measured["consumption"] != null &&
            prb12.measured["consumption"] != "none"
        ) {
            return ChannelTier.A
        }
        // A4
        if (r("PRB-11") != ProbeResult.PASS) return ChannelTier.A
        // A5
        val promptBudgetExceeded = byId["PRB-05"]?.measured["prompt_count"]
            ?.toIntOrNull()?.let { it > 3 } == true
        val urlLimitLow = byId["PRB-06"]?.measured["max_url_chars"]
            ?.toIntOrNull()?.let { it < 250 } == true
        if (r("PRB-04") != ProbeResult.PASS ||
            r("PRB-05") != ProbeResult.PASS ||
            r("PRB-07") != ProbeResult.PASS ||
            r("PRB-09") != ProbeResult.PASS ||
            promptBudgetExceeded ||
            urlLimitLow
        ) {
            return ChannelTier.B
        }
        // A6
        return ChannelTier.C
    }

    private fun decideImplementationQualified(byId: Map<String, ProbeObservation>): Boolean {
        fun pass(id: String): Boolean = byId[id]?.result == ProbeResult.PASS

        // B1
        if (!pass("PRB-15") || !pass("PRB-20") || !pass("PRB-21") || !pass("PRB-22")) return false
        // B2
        if (!pass("PRB-14") || !pass("PRB-19")) return false
        // B3
        if (!pass("PRB-24") || !pass("PRB-25")) return false
        // B4
        if (!pass("PRB-16") || !pass("PRB-26") || !pass("PRB-27") || !pass("PRB-28")) return false
        // B5
        if (!pass("PRB-13") || !pass("PRB-17") || !pass("PRB-18") || !pass("PRB-23")) return false
        // B6
        return true
    }

    private fun key(applicationId: String, plan: String, mode: String): String =
        "$applicationId|$plan|$mode"

    companion object {
        private const val MAX_NOTE_CHARS = 200
        private val QUERY_LIKE = Regex("""[?&][^=\s]{1,64}=[^\s&]{1,256}""")
        private val CAP_LIKE = Regex("""cap_[A-Za-z0-9_-]{22}""")
    }
}
