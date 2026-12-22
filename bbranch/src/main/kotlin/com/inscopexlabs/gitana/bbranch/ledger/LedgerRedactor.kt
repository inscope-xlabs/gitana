package com.inscopexlabs.gitana.bbranch.ledger

/**
 * Redacts credentials, tokens, and sensitive header/URL values before text enters the audit ledger
 * or task event payloads (closeout Q14 A, spec §13.2 & §13.8, D-12).
 *
 * Redaction is deterministic and conservative: matched credential material is replaced with
 * [REDACTED] so that an error message, HTTP response body, or operator note can never leak a
 * token into the append-only ledger or its exports.
 */
object LedgerRedactor {

    const val REDACTED: String = "<redacted>"

    private data class RedactionRule(
        val regex: Regex,
        val replacement: (MatchResult) -> String,
    )

    private val RULES: List<RedactionRule> = listOf(
        // PEM private key blocks (closed or truncated).
        RedactionRule(
            Regex("""-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY(?: BLOCK)?-----[\s\S]*?(?:-----END (?:[A-Z0-9]+ )*PRIVATE KEY(?: BLOCK)?-----|\z)"""),
        ) { REDACTED },
        // URLs with embedded userinfo credentials (e.g. https://x-access-token:secret@github.com/...).
        RedactionRule(
            Regex("""(https?://)([^/\s@:]+):([^/\s@]+)@""", RegexOption.IGNORE_CASE),
        ) { match -> "${match.groupValues[1]}${REDACTED}:${REDACTED}@" },
        // HTTP Authorization header values (Bearer, token, Basic, Digest, etc.).
        RedactionRule(
            Regex("""(\bauthorization\s*[:=]\s*(?:bearer|token|basic|digest)\s+)[^\s,;'"<>]+""", RegexOption.IGNORE_CASE),
        ) { match -> "${match.groupValues[1]}$REDACTED" },
        // Stand-alone Bearer / token auth fragments without header prefix.
        RedactionRule(
            Regex("""(\b(?:bearer|token)\s+)(?:gh[pousr]_[A-Za-z0-9_]{6,}|github_pat_[A-Za-z0-9_]{6,}|[A-Za-z0-9._\-+/=]{20,})""", RegexOption.IGNORE_CASE),
        ) { match -> "${match.groupValues[1]}$REDACTED" },
        // GitHub tokens (classic, OAuth, user-to-server, server-to-server, refresh, fine-grained).
        RedactionRule(
            Regex("""\bgh[pousr]_[A-Za-z0-9]{10,255}\b"""),
        ) { REDACTED },
        RedactionRule(
            Regex("""\bgithub_pat_[A-Za-z0-9_]{10,255}\b"""),
        ) { REDACTED },
        // Cloud and third-party API tokens.
        RedactionRule(
            Regex("""\b(?:AKIA|ASIA)[0-9A-Z]{16}\b"""),
        ) { REDACTED },
        RedactionRule(
            Regex("""\bAIza[0-9A-Za-z_\-]{35}\b"""),
        ) { REDACTED },
        RedactionRule(
            Regex("""\bxox[abprs]-[A-Za-z0-9\-]{10,}\b"""),
        ) { REDACTED },
        RedactionRule(
            Regex("""\bsk-ant-[A-Za-z0-9_\-]{12,}\b"""),
        ) { REDACTED },
        RedactionRule(
            Regex("""\bsk-[A-Za-z0-9_\-]{20,}\b"""),
        ) { REDACTED },
        // JSON Web Tokens.
        RedactionRule(
            Regex("""\beyJ[A-Za-z0-9_\-]{10,}\.eyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\b"""),
        ) { REDACTED },
        // Key-value credential assignments (quoted or unquoted).
        RedactionRule(
            Regex(
                """(\b(?:authorization|api[_-]?key|access[_-]?token|auth[_-]?token|github[_-]?token|client[_-]?secret|secret|password|passwd|pwd|private[_-]?key|refresh[_-]?token|token)\b["']?\s*[:=]\s*["']?)([^\s,"'&;}\]]+)""",
                RegexOption.IGNORE_CASE,
            ),
        ) { match ->
            val value = match.groupValues[2]
            if (value == REDACTED) match.value else "${match.groupValues[1]}$REDACTED"
        },
        // Query-string token parameters (e.g. ?access_token=abc&foo=bar).
        RedactionRule(
            Regex("""([?&](?:access_token|token|api_key|key|secret|client_secret|signature|sig)=)([^&#\s]+)""", RegexOption.IGNORE_CASE),
        ) { match -> "${match.groupValues[1]}$REDACTED" },
    )

    /**
     * Returns [input] with all recognized credential shapes and any non-blank [explicitSecrets]
     * replaced by [REDACTED]. Safe on empty strings.
     */
    fun redact(
        input: String,
        explicitSecrets: Collection<String> = emptyList(),
    ): String {
        if (input.isEmpty()) return input
        var current = input
        // Replace longest explicit secrets first so prefixes cannot leave fragments behind.
        explicitSecrets
            .asSequence()
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedByDescending { it.length }
            .forEach { secret ->
                if (current.contains(secret)) {
                    current = current.replace(secret, REDACTED)
                }
            }
        RULES.forEach { rule ->
            current = rule.regex.replace(current, rule.replacement)
        }
        return current
    }

    /** Nullable convenience overload of [redact]. */
    fun redactOrNull(
        input: String?,
        explicitSecrets: Collection<String> = emptyList(),
    ): String? = input?.let { redact(it, explicitSecrets) }
}
