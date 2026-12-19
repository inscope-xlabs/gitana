package com.inscopexlabs.gitana.gitbridge.diagnostics

/**
 * Removes credentials from text before it is logged, stored, shown or shared.
 *
 * Gitana handles GitHub tokens, and an exception message can carry one (a URL, a header, a
 * response body). A crash report is copied and shared by the user, so it must never hold one.
 */
object DiagnosticRedactor {
    const val REDACTED = "[REDACTED]"

    /** GitHub token formats: classic and fine-grained personal access tokens, OAuth, app and refresh tokens. */
    private val githubTokens = Regex("""(?:github_pat_[A-Za-z0-9_]{20,}|gh[pousr]_[A-Za-z0-9]{20,})""")

    /** `Authorization: Bearer abc`, `Authorization=token abc`; the header name is kept. */
    private val authorization = Regex("""(?i)(authorization\s*[:=]\s*)(?:(?:bearer|token|basic)\s+)?[^\s"',;]+""")

    /** `token=abc`, `"password": "abc"`, `api_key: abc`; the key is kept, the value goes. */
    private val keyedSecret = Regex(
        """(?i)((?:access_?token|refresh_?token|token|password|passwd|secret|api[_-]?key)["']?\s*[:=]\s*["']?)[^\s"'&,;]+""",
    )

    /** A bare `Bearer abc` that appears outside a header. */
    private val bearer = Regex("""(?i)\b(bearer\s+)[A-Za-z0-9._~+/=-]{8,}""")

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        return text
            .replace(githubTokens, REDACTED)
            .replace(authorization) { it.groupValues[1] + REDACTED }
            .replace(keyedSecret) { it.groupValues[1] + REDACTED }
            .replace(bearer) { it.groupValues[1] + REDACTED }
    }
}
