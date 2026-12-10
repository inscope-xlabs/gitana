package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.v31.delivery.SecretScanStatus

/**
 * A secret scanner that looks for the shapes of well-known credentials.
 *
 * The scanner is conservative on purpose. It refuses what looks like a secret, and it refuses
 * what it cannot read: a file that is too large to scan is reported as
 * [SecretScanStatus.INDETERMINATE], never as clean. It is a pattern matcher, not an entropy
 * detector, so it reduces the risk of a leaked credential and does not remove it. The text of
 * a match is never kept or returned, so a finding cannot leak the secret it found.
 *
 * Files are read as ISO-8859-1, which maps every byte to one character, so an ASCII token is
 * found inside a binary file as well as inside a text file.
 *
 * @param maxFileBytes the largest file that the scanner reads.
 */
class PatternSecretScanner(
    private val maxFileBytes: Int = DEFAULT_MAX_FILE_BYTES,
) : V31SecretScan {

    /** A file that matched a rule. The match itself is deliberately not part of the finding. */
    data class Finding(val path: String, val rule: String)

    override fun scan(files: Map<String, ByteArray>): SecretScanStatus {
        if (files.values.any { it.size > maxFileBytes }) {
            return SecretScanStatus.INDETERMINATE
        }
        return if (findings(files).isEmpty()) SecretScanStatus.CLEAN else SecretScanStatus.FINDINGS
    }

    /** The files that matched a rule, with the name of the rule and never the matched text. */
    fun findings(files: Map<String, ByteArray>): List<Finding> {
        val result = mutableListOf<Finding>()
        for ((path, bytes) in files.toSortedMap()) {
            if (bytes.size > maxFileBytes) {
                continue
            }
            val text = String(bytes, Charsets.ISO_8859_1)
            for ((name, pattern) in RULES) {
                if (pattern.containsMatchIn(text)) {
                    result += Finding(path, name)
                }
            }
        }
        return result
    }

    companion object {

        /** The default limit of the size of one scanned file: 8 MiB. */
        const val DEFAULT_MAX_FILE_BYTES: Int = 8 * 1024 * 1024

        private val RULES: List<Pair<String, Regex>> = listOf(
            "github-token" to Regex("""\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{36,255}\b"""),
            "github-fine-grained-token" to Regex("""\bgithub_pat_[A-Za-z0-9_]{50,255}\b"""),
            "aws-access-key-id" to Regex("""\b(?:AKIA|ASIA)[0-9A-Z]{16}\b"""),
            "private-key-block" to Regex("""-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY(?: BLOCK)?-----"""),
            "slack-token" to Regex("""\bxox[abprs]-[A-Za-z0-9-]{10,}\b"""),
            "google-api-key" to Regex("""\bAIza[0-9A-Za-z_\-]{35}\b"""),
            "anthropic-api-key" to Regex("""\bsk-ant-[A-Za-z0-9_\-]{20,}\b"""),
            "json-web-token" to Regex("""\beyJ[A-Za-z0-9_\-]{10,}\.eyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\b"""),
            "quoted-credential-assignment" to Regex(
                """(?i)\b(?:password|passwd|secret|api[_-]?key|access[_-]?token|auth[_-]?token)\b""" +
                    """["']?\s*[:=]\s*["'][A-Za-z0-9/+_\-]{20,}["']""",
            ),
        )
    }
}
