package com.inscopexlabs.gitana.rorg.model

/**
 * Canonical repository identity for RORG Phase 2 (`github:<owner>/<repo>`).
 *
 * All segments are normalized to lowercase so repository associations cannot
 * diverge by casing. Once persisted on a credential record, the canonical
 * repository ID is immutable.
 */
@ConsistentCopyVisibility
data class CanonicalRepoId private constructor(
    val provider: String,
    val owner: String,
    val repo: String,
) {
    /** Normalized `owner/repo` slug used in GitHub REST API paths. */
    val slug: String get() = "$owner/$repo"

    /** Full canonical URI-like identifier (`github:<owner>/<repo>`). */
    val value: String get() = "$provider:$owner/$repo"

    /** Returns true if [other] parses to the exact same canonical repository. */
    fun matches(other: String?): Boolean {
        val parsed = parse(other) ?: return false
        return parsed == this
    }

    override fun toString(): String = value

    companion object {
        const val PROVIDER_GITHUB = "github"
        private const val PROVIDER_PREFIX = "$PROVIDER_GITHUB:"
        private val UNSAFE_SEGMENT_CHARS = setOf('\\', '?', '#', '%', ' ', '\t', '\r', '\n', ':')
        private val VALID_OWNER_REPO_CHARS = Regex("[a-z0-9._-]+")

        /**
         * Parse either `owner/repo` or `github:owner/repo` into a normalized
         * [CanonicalRepoId], or return null if malformed or unsafe.
         */
        fun parse(raw: String?): CanonicalRepoId? {
            if (raw.isNullOrBlank()) return null
            if (raw.any { it.code < 0x20 || it.code == 0x7F }) return null
            val trimmed = raw.trim().lowercase()
            val body = when {
                trimmed.startsWith(PROVIDER_PREFIX) -> trimmed.removePrefix(PROVIDER_PREFIX)
                trimmed.contains(":") -> return null // Unknown / unsupported provider prefix.
                else -> trimmed
            }
            val parts = body.split("/")
            if (parts.size != 2) return null
            val owner = parts[0]
            val repo = parts[1]
            if (!isSafeSegment(owner) || !isSafeSegment(repo)) return null
            return CanonicalRepoId(
                provider = PROVIDER_GITHUB,
                owner = owner,
                repo = repo,
            )
        }

        private fun isSafeSegment(segment: String): Boolean {
            if (segment.isBlank() || segment == "." || segment == "..") return false
            if (segment.length > 100) return false
            if (segment.any { it in UNSAFE_SEGMENT_CHARS || it.code < 0x20 }) return false
            return VALID_OWNER_REPO_CHARS.matches(segment)
        }
    }
}
