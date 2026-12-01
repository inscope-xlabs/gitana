// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/PathNormalizer.kt
package com.inscopexlabs.gitana.gitbridge.core.policy

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.text.Normalizer

/**
 * Standard 1 – Stage 1: Exact RTB-49 canonical path normalization and containment checks.
 * Standard 1 – Stage 2: Result is exposed through sealed types; bounds are immutable
 *                       and injected via constructor.
 * Standard 1 – Stage 3: Every invalid, traversal, backslash, control-character, invalid
 *                       percent-encoding, absolute-path, and symlink-escape edge case
 *                       fails closed with [ErrorCode.VALIDATION_FAILED].
 * Standard 2 – Stage 4: The normalizer is a pure function. It starts no coroutine, owns no
 *                       scope and blocks on nothing, so it is safe to call from any
 *                       dispatcher, and it never outlives the call that started it.
 * Standard 2 – Stage 5: The filesystem root and the bounds are constructor-injected and
 *                       nothing is read from a global, so the normalizer is exercised
 *                       directly against the 26 published vectors
 *                       ([PathNormalizationVectorsTest]).
 */
sealed class PathNormalizationResult {

    /** The path was normalized successfully. */
    data class Normalized(val path: String) : PathNormalizationResult()

    /** The path was rejected. Reason is user-visible and sanitized. */
    data class Rejected(
        val reason: String,
        val errorCode: ErrorCode = ErrorCode.VALIDATION_FAILED,
    ) : PathNormalizationResult()
}

/** Result of resolving and verifying real-filesystem containment (RTB-49 step 7). */
sealed class ContainmentResult {
    data class Contained(
        val relativePath: String,
        val resolvedTarget: Path,
    ) : ContainmentResult()

    data class Rejected(
        val reason: String,
        val errorCode: ErrorCode = ErrorCode.VALIDATION_FAILED,
    ) : ContainmentResult()
}

/**
 * Implements the authoritative RTB-49 canonical path normalization algorithm
 * (spec 7.2, RTB-T10, `schemas/path-normalization-test-vectors.v1.json`).
 *
 * Step order:
 *  1. Reject null, empty/blank strings, NUL, and C0/DEL control characters (`\u0000`..`\u001f`, `\u007f`).
 *  2. Reject any backslash (`\`); never convert `\` to `/`.
 *  3. Percent-encoding boundary:
 *     - [normalize] (raw `RepoPath` inputs) does NOT percent-decode.
 *     - [normalizeUriPath] rejects invalid/truncated `%` sequences and percent-decodes once
 *       (preserving literal `+`), then re-runs steps 1–2 on the decoded string.
 *  4. Normalize to Unicode NFC.
 *  5. Preserve exact character case (containment is always case-sensitive).
 *  6. Reject leading `/`. Split on `/`, discard empty (`//` and trailing `/`) and `.` segments,
 *     resolve `..` on a stack (reject immediately on empty stack as root escape), reject empty result.
 *  7. Keep symlink/real-filesystem containment separate via [verifyContainment] / [resolveContainedTarget].
 *  8. Join canonical segments with `/`.
 */
class PathNormalizer(
    private val maxPathLength: Int = 4096,
    private val maxSegmentLength: Int = 255,
    private val maxSegments: Int = 64,
) {

    /** Normalizes a raw repository-relative path (`raw_path`, no percent-decoding). */
    fun normalize(rawPath: String?): PathNormalizationResult {
        val checked = validateControlAndBackslash(rawPath)
        if (checked is PathNormalizationResult.Rejected) return checked
        return normalizeSteps4To8((checked as PathNormalizationResult.Normalized).path)
    }

    /**
     * Normalizes a URI-derived path (`uri_path`): rejects invalid or truncated percent-encoding,
     * percent-decodes strictly once (preserving `+` literally), re-runs steps 1–2, then runs
     * steps 4–8.
     */
    fun normalizeUriPath(uriPath: String?): PathNormalizationResult {
        val preCheck = validateControlAndBackslash(uriPath)
        if (preCheck is PathNormalizationResult.Rejected) return preCheck

        val decoded = decodePercentOnce((preCheck as PathNormalizationResult.Normalized).path)
            ?: return reject("Path contains invalid or truncated percent-encoding")

        val postDecodeCheck = validateControlAndBackslash(decoded)
        if (postDecodeCheck is PathNormalizationResult.Rejected) return postDecodeCheck

        return normalizeSteps4To8((postDecodeCheck as PathNormalizationResult.Normalized).path)
    }

    /**
     * Case-sensitive canonical containment check (RTB-49 steps 5 & 7), independent of
     * lexical normalization and host filesystem case-folding.
     */
    fun verifyContainment(
        canonicalRepoRoot: String,
        canonicalTarget: String,
    ): PathNormalizationResult {
        if (canonicalRepoRoot.isBlank() || canonicalTarget.isBlank()) {
            return reject("Canonical root and target must not be blank")
        }
        if (hasControlOrBackslash(canonicalRepoRoot) || hasControlOrBackslash(canonicalTarget)) {
            return reject("Canonical path contains invalid control characters or backslash")
        }
        if (!canonicalRepoRoot.startsWith('/') || !canonicalTarget.startsWith('/')) {
            return reject("Canonical containment paths must be rooted")
        }

        val normalizedRoot = if (canonicalRepoRoot.length > 1) {
            canonicalRepoRoot.trimEnd('/')
        } else {
            canonicalRepoRoot
        }
        val normalizedTarget = if (canonicalTarget.length > 1) {
            canonicalTarget.trimEnd('/')
        } else {
            canonicalTarget
        }

        val relative = when {
            normalizedRoot == "/" -> {
                if (normalizedTarget == "/") {
                    return reject("Target path equals repository root")
                }
                normalizedTarget.substring(1)
            }
            normalizedTarget == normalizedRoot -> {
                return reject("Target path equals repository root")
            }
            normalizedTarget.startsWith("$normalizedRoot/") -> {
                normalizedTarget.substring(normalizedRoot.length + 1)
            }
            else -> {
                return reject("Target path escapes canonical repository root")
            }
        }

        return normalize(relative)
    }

    /**
     * Resolves [rawPath] against [repoRoot] on a real filesystem (RTB-49 step 7), verifying
     * symlink containment case-sensitively and returning the exact verified [Path] target.
     */
    fun resolveContainedTarget(repoRoot: Path, rawPath: String?): ContainmentResult {
        val lexical = when (val result = normalize(rawPath)) {
            is PathNormalizationResult.Normalized -> result.path
            is PathNormalizationResult.Rejected ->
                return ContainmentResult.Rejected(result.reason, result.errorCode)
        }

        val realRoot = try {
            repoRoot.toRealPath()
        } catch (_: IOException) {
            return ContainmentResult.Rejected("Repository root could not be resolved")
        }

        val realRootText = realRoot.toString()
        val segments = lexical.split('/')
        var current = realRoot
        var hitNonExistent = false

        for (segment in segments) {
            val candidate = current.resolve(segment)
            if (!hitNonExistent && Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                val resolved = try {
                    candidate.toRealPath()
                } catch (_: IOException) {
                    return ContainmentResult.Rejected("Target path contains an unresolvable symlink")
                }
                val check = verifyContainment(realRootText, resolved.toString())
                if (check is PathNormalizationResult.Rejected) {
                    return ContainmentResult.Rejected(check.reason, check.errorCode)
                }
                current = resolved
            } else {
                hitNonExistent = true
                current = candidate
            }
        }

        return when (val finalCheck = verifyContainment(realRootText, current.toString())) {
            is PathNormalizationResult.Normalized ->
                ContainmentResult.Contained(finalCheck.path, current)
            is PathNormalizationResult.Rejected ->
                ContainmentResult.Rejected(finalCheck.reason, finalCheck.errorCode)
        }
    }

    private fun validateControlAndBackslash(input: String?): PathNormalizationResult {
        if (input == null) {
            return reject("Path is null")
        }
        if (input.isBlank()) {
            return reject("Path is blank")
        }
        if (input.length > maxPathLength) {
            return reject("Path exceeds maximum length of $maxPathLength characters")
        }
        for (ch in input) {
            if (ch.code in 0x00..0x1f || ch.code == 0x7f) {
                return reject("Path contains control characters")
            }
        }
        if ('\\' in input) {
            return reject("Path contains invalid backslash separator ('\\')")
        }
        return PathNormalizationResult.Normalized(input)
    }

    private fun hasControlOrBackslash(input: String): Boolean =
        input.any { it.code in 0x00..0x1f || it.code == 0x7f || it == '\\' }

    private fun normalizeSteps4To8(input: String): PathNormalizationResult {
        // Step 4: Unicode NFC normalization
        val nfc = Normalizer.normalize(input, Normalizer.Form.NFC)
        if (nfc.length > maxPathLength) {
            return reject("Path exceeds maximum length of $maxPathLength characters")
        }
        if (nfc.isBlank()) {
            return reject("Path is blank")
        }

        // Step 6: Reject leading '/' (absolute paths are invalid)
        if (nfc.startsWith('/')) {
            return reject("Absolute paths with leading '/' are not allowed")
        }

        // Step 6: Split on '/', discard empty ('//', trailing '/') and '.', resolve '..' on stack
        val rawSegments = nfc.split('/')
        if (rawSegments.size > maxSegments) {
            return reject("Path has too many segments (${rawSegments.size} > $maxSegments)")
        }

        val cleanSegments = ArrayDeque<String>(rawSegments.size)
        for (segment in rawSegments) {
            when (segment) {
                "" -> continue
                "." -> continue
                ".." -> {
                    if (cleanSegments.isEmpty()) {
                        return reject("Path escapes repository root ('..')")
                    }
                    cleanSegments.removeLast()
                }
                else -> {
                    if (segment.length > maxSegmentLength) {
                        return reject("Path segment exceeds $maxSegmentLength characters")
                    }
                    cleanSegments.addLast(segment)
                }
            }
        }

        if (cleanSegments.isEmpty()) {
            return reject("Path resolves to empty after normalization")
        }

        // Step 8: Join canonical segments with '/'
        return PathNormalizationResult.Normalized(cleanSegments.joinToString("/"))
    }

    /**
     * Decodes RFC 3986 `%XX` sequences in a single pass using strict UTF-8 decoding.
     * Literal `+` is preserved untouched. Returns null on malformed or truncated `%` sequences.
     */
    private fun decodePercentOnce(input: String): String? {
        if ('%' !in input) return input
        val out = StringBuilder(input.length)
        val byteBuffer = ByteArrayOutputStream()
        val utf8Decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)

        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%') {
                if (i + 2 >= input.length) return null
                val hi = hexDigit(input[i + 1])
                val lo = hexDigit(input[i + 2])
                if (hi < 0 || lo < 0) return null
                byteBuffer.write((hi shl 4) or lo)
                i += 3
            } else {
                if (byteBuffer.size() > 0) {
                    val decoded = try {
                        utf8Decoder.decode(ByteBuffer.wrap(byteBuffer.toByteArray())).toString()
                    } catch (_: CharacterCodingException) {
                        return null
                    }
                    out.append(decoded)
                    byteBuffer.reset()
                }
                out.append(ch)
                i++
            }
        }
        if (byteBuffer.size() > 0) {
            val decoded = try {
                utf8Decoder.decode(ByteBuffer.wrap(byteBuffer.toByteArray())).toString()
            } catch (_: CharacterCodingException) {
                return null
            }
            out.append(decoded)
        }
        return out.toString()
    }

    private fun hexDigit(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    private fun reject(reason: String) = PathNormalizationResult.Rejected(reason)
}
