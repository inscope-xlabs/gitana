package com.inscopexlabs.gitana.bbranch.v31.freeze

import kotlin.math.log2

/**
 * The pre-flight secret scanner of the device.
 *
 * The scanner is the fast, on-device half of the secret control that V31-OI-08 proposes.
 * It never replaces the authoritative scan of gitleaks in the validation runner: it only
 * refuses a dossier that carries an obvious credential before the dossier leaves the
 * device. An indeterminate result is not a clean result: the scanner answers with findings
 * or with nothing, and a failure to read the content is a finding.
 */
object SecretPreflight {

    /** The version of the scanner. */
    const val VERSION: String = "gitana-secret-preflight@1"

    /** The patterns that the scanner looks for. */
    private val PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("gh[pousr]_[A-Za-z0-9]{36,}") to "a GitHub token",
        Regex("github_pat_[A-Za-z0-9_]{40,}") to "a GitHub fine grained token",
        Regex("AKIA[0-9A-Z]{16}") to "an Amazon access key",
        Regex("ASIA[0-9A-Z]{16}") to "an Amazon session key",
        Regex("AIza[0-9A-Za-z_\\-]{35}") to "a Google API key",
        Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----") to "a private key",
        Regex("(?i)(authorization|api[_-]?key|access[_-]?token|secret|password|passwd|pwd)\\s*[:=]\\s*[\"']?([A-Za-z0-9+/=_\\-]{16,})")
        to "a credential in an assignment",
    )

    /** The least entropy, in bits per character, that an assigned secret must have. */
    private const val ENTROPY_THRESHOLD: Double = 3.5

    /** The least length of an assigned secret that the entropy check looks at. */
    private const val ENTROPY_MINIMUM_LENGTH: Int = 20

    /**
     * Scans a block of content.
     *
     * @return the findings; an empty list means that the scanner found nothing.
     */
    fun scan(bytes: ByteArray): List<String> {
        val text = String(bytes, Charsets.UTF_8)
        return scanText(text)
    }

    /**
     * Scans a text.
     *
     * @return the findings; an empty list means that the scanner found nothing.
     */
    fun scanText(text: String): List<String> {
        val findings = mutableListOf<String>()
        for ((pattern, name) in PATTERNS) {
            for (match in pattern.findAll(text)) {
                val captured = match.groups.lastOrNull { candidate ->
                    candidate != null && candidate.value.isNotEmpty() && candidate.value != match.value
                }
                val candidate = captured?.value ?: match.value
                if (captured != null && candidate.contains(" ") && candidate.length >= ENTROPY_MINIMUM_LENGTH &&
                    shannonEntropy(candidate) < ENTROPY_THRESHOLD
                ) {
                    // Ordinary prose in an assignment is not a credential. A pattern without a
                    // captured value is a fixed shape, and it is never dismissed this way.
                    continue
                }
                findings += name + " at offset " + match.range.first
            }
        }
        return findings
    }

    /**
     * The Shannon entropy of a text, in bits per character.
     *
     * The counter is the plain one: the entropy of the distribution of the characters.
     */
    fun shannonEntropy(text: String): Double {
        if (text.isEmpty()) {
            return 0.0
        }
        val counts = mutableMapOf<Char, Int>()
        for (character in text) {
            counts[character] = (counts[character] ?: 0) + 1
        }
        var entropy = 0.0
        for (count in counts.values) {
            val probability = count.toDouble() / text.length
            entropy -= probability * log2(probability)
        }
        return entropy
    }
}
