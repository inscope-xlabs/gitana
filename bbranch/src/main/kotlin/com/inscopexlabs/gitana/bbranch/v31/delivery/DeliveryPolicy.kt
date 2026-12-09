package com.inscopexlabs.gitana.bbranch.v31.delivery

import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Policy governing how final PR delivery responds when `main` advances after task freeze
 * (`V31-OI-12`, section 7.2 of the addendum).
 */
enum class StaleMainPolicy {

    /**
     * If `main` has advanced past `base_sha`, delivery pauses automatically (Gate P6 fails
     * closed) until an authenticated operator authorizes a controlled rebuild against the new
     * `main` SHA or aborts/recreates the task.
     */
    STRICT_BASE,

    /**
     * Accepted work is reapplied cleanly onto a fresh delivery branch at the current target
     * head, followed by full gate and acceptance revalidation.
     */
    CONTROLLED_INTEGRATION;

    /** Wire identifier recorded in trusted store records. */
    val wire: String get() = name.lowercase()
}

/**
 * Validates that branch base references use explicit commit SHAs rather than pseudo-refs
 * (`main@<sha>`) or symbolic names (section 7.1 of the addendum).
 */
object GitRefValidator {

    private val COMMIT_SHA_REGEX: Regex = Regex("^[0-9a-f]{40}([0-9a-f]{24})?$")

    /** Returns true when [sha] is a full 40-char or 64-char lowercase hexadecimal commit SHA. */
    fun isExplicitCommitSha(sha: String): Boolean = COMMIT_SHA_REGEX.matches(sha)
}

/**
 * Policy enforcing delivery isolation, reserved namespace exclusion, content leakage checks,
 * binary/generated artifact checks, and delivery trailer parsing (sections 7.1–7.5).
 */
object DeliveryExclusionPolicy {

    private val GENERATED_DIRS: Set<String> = setOf(
        "build",
        ".gradle",
        "node_modules",
        "dist",
        "target",
        "out",
    )

    private val GENERATED_EXTENSIONS: List<String> = listOf(
        ".class",
        ".dex",
        ".apk",
        ".aab",
        ".jar",
        ".so",
        ".o",
        ".a",
        ".dylib",
        ".dll",
        ".exe",
        ".pyc",
        ".pyo",
    )

    /** Returns true when [path] touches `.build-branch` anywhere in its segments or prefix. */
    fun isReservedNamespacePath(path: String): Boolean {
        val canonical = PathPolicy.canonical(path).trimStart('/')
        if (canonical == ".build-branch" || canonical.startsWith(V31.NAMESPACE)) {
            return true
        }
        val segments = canonical.split('/').filter { it.isNotEmpty() }.map { it.lowercase() }
        return segments.any { segment -> segment == ".build-branch" || segment == ".bbranch" }
    }

    /**
     * Detects whether any non-empty changed file at a non-dossier path has identical SHA-256
     * content to a frozen dossier file (section 7.4: copied dossier content detection).
     */
    fun copiedDossierPaths(
        changedFiles: Map<String, ByteArray>,
        baseline: TaskBaselineRecord,
    ): List<String> {
        val dossierDigests = baseline.dossierFiles
            .filter { file -> file.sizeBytes > 0 }
            .map { file -> file.sha256 }
            .toSet()
        if (dossierDigests.isEmpty()) {
            return emptyList()
        }
        return changedFiles.entries
            .filter { (_, bytes) -> bytes.isNotEmpty() && sha256Hex(bytes) in dossierDigests }
            .map { (path, _) -> path }
    }

    /** Returns true when [bytes] contain NUL bytes or invalid UTF-8 sequences. */
    fun isBinaryContent(bytes: ByteArray): Boolean {
        if (bytes.any { byte -> byte == 0.toByte() }) {
            return true
        }
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes))
            false
        } catch (_: CharacterCodingException) {
            true
        }
    }

    /** Returns true when [path] targets a prohibited generated build artifact or directory. */
    fun isGeneratedArtifactPath(path: String): Boolean {
        val canonical = PathPolicy.canonical(path)
        val segments = canonical.split('/').filter { it.isNotEmpty() }.map { it.lowercase() }
        if (segments.any { segment -> segment in GENERATED_DIRS }) {
            return true
        }
        val lower = canonical.lowercase()
        return GENERATED_EXTENSIONS.any { ext -> lower.endsWith(ext) }
    }
}

/**
 * Formatting and parsing of section 7.5 delivery commit trailers.
 *
 * Trailers are searchable metadata only; Gate P7 verifies every trailer value against trusted
 * task, response, sign-off, and transfer records.
 */
object DeliveryTrailers {

    const val TASK: String = "Build-Branch-Task"
    const val CONTRACT_SHA: String = "Build-Branch-Contract-SHA"
    const val BASE_SHA: String = "Build-Branch-Base-SHA"
    const val DELIVERY_BASE_SHA: String = "Build-Branch-Delivery-Base-SHA"
    const val RESPONSES: String = "Build-Branch-Responses"

    /** Formats a delivery commit message carrying all section 7.5 provenance trailers. */
    fun formatCommitMessage(
        taskId: String,
        contractSha: String,
        originalBaseSha: String,
        deliveryBaseSha: String,
        responseIds: List<String>,
        summary: String = "Deliver accepted work for task $taskId",
    ): String = buildString {
        appendLine(summary)
        appendLine()
        appendLine("$TASK: $taskId")
        appendLine("$CONTRACT_SHA: $contractSha")
        appendLine("$BASE_SHA: $originalBaseSha")
        appendLine("$DELIVERY_BASE_SHA: $deliveryBaseSha")
        appendLine("$RESPONSES: ${responseIds.joinToString(",")}")
    }

    /** Parses `Key: Value` trailers from a commit message. */
    fun parse(message: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for (rawLine in message.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            if (key.startsWith("Build-Branch-")) {
                result[key] = value
            }
        }
        return result
    }
}
