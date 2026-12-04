package com.inscopexlabs.gitana.gitbridge.local.mapping

/**
 * Checks that a request body is exactly one strict JSON object (RFC 8259) before `org.json`
 * reads it.
 *
 * `org.json` is lenient, and differently so on Android and on the JVM: it can accept text after
 * the object, unquoted or single-quoted strings and comments, and it recurses once per nesting
 * level. This check refuses all of that, repeated keys, nesting deeper than [MAX_DEPTH] and
 * numbers longer than [MAX_NUMBER_CHARS].
 */
internal object StrictJson {
    const val MAX_DEPTH = 8
    const val MAX_NUMBER_CHARS = 32

    fun isStrictObject(text: String): Boolean = Reader(text).readDocument()

    private class Reader(private val text: String) {
        private var at = 0

        fun readDocument(): Boolean {
            skipWhitespace()
            if (peek() != '{' || !readObject(1)) return false
            skipWhitespace()
            return at == text.length
        }

        private fun readValue(depth: Int): Boolean = when (peek()) {
            '{' -> readObject(depth + 1)
            '[' -> readArray(depth + 1)
            '"' -> readString() != null
            't' -> readLiteral("true")
            'f' -> readLiteral("false")
            'n' -> readLiteral("null")
            else -> readNumber()
        }

        private fun readObject(depth: Int): Boolean {
            if (depth > MAX_DEPTH) return false
            at++
            skipWhitespace()
            if (take('}')) return true
            val keys = HashSet<String>()
            while (true) {
                skipWhitespace()
                if (peek() != '"') return false
                val key = readString() ?: return false
                if (!keys.add(key)) return false
                skipWhitespace()
                if (!take(':')) return false
                skipWhitespace()
                if (!readValue(depth)) return false
                skipWhitespace()
                if (take('}')) return true
                if (!take(',')) return false
            }
        }

        private fun readArray(depth: Int): Boolean {
            if (depth > MAX_DEPTH) return false
            at++
            skipWhitespace()
            if (take(']')) return true
            while (true) {
                skipWhitespace()
                if (!readValue(depth)) return false
                skipWhitespace()
                if (take(']')) return true
                if (!take(',')) return false
            }
        }

        /** The decoded string starting at the current quote, or null if it is malformed. */
        private fun readString(): String? {
            at++
            val out = StringBuilder()
            while (at < text.length) {
                val c = text[at++]
                when {
                    c == '"' -> return out.toString()
                    c < ' ' -> return null
                    c != '\\' -> out.append(c)
                    else -> out.append(readEscape() ?: return null)
                }
            }
            return null
        }

        private fun readEscape(): Char? {
            if (at >= text.length) return null
            return when (text[at++]) {
                '"' -> '"'
                '\\' -> '\\'
                '/' -> '/'
                'b' -> '\b'
                'f' -> '\u000c'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> readUnicodeEscape()
                else -> null
            }
        }

        private fun readUnicodeEscape(): Char? {
            if (at + 4 > text.length) return null
            var code = 0
            repeat(4) {
                val digit = HEX_DIGITS.indexOf(text[at++].lowercaseChar())
                if (digit < 0) return null
                code = code * 16 + digit
            }
            return code.toChar()
        }

        private fun readNumber(): Boolean {
            val start = at
            take('-')
            if (!take('0') && readDigits() == 0) return false
            if (take('.') && readDigits() == 0) return false
            if (take('e') || take('E')) {
                if (!take('+')) take('-')
                if (readDigits() == 0) return false
            }
            return at - start <= MAX_NUMBER_CHARS
        }

        private fun readDigits(): Int {
            val start = at
            while (at < text.length && text[at] in '0'..'9') at++
            return at - start
        }

        private fun readLiteral(literal: String): Boolean {
            if (!text.startsWith(literal, at)) return false
            at += literal.length
            return true
        }

        private fun skipWhitespace() {
            while (at < text.length && text[at] in WHITESPACE) at++
        }

        private fun peek(): Char? = text.getOrNull(at)

        private fun take(expected: Char): Boolean {
            if (peek() != expected) return false
            at++
            return true
        }
    }

    private const val WHITESPACE = " \t\r\n"
    private const val HEX_DIGITS = "0123456789abcdef"
}
