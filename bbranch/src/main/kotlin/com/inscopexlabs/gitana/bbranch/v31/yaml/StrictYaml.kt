package com.inscopexlabs.gitana.bbranch.v31.yaml

import com.inscopexlabs.gitana.bbranch.contract.JsonValue

/**
 * The document is not a dossier document that the POC accepts.
 */
class StrictYamlException(message: String) : IllegalArgumentException(message)

/**
 * A parser for the JSON compatible subset of YAML 1.2 that the dossier documents use.
 *
 * The Phase 0 specification, section 4.1, defines the safe authoring profile: the YAML
 * 1.2 core schema, no duplicate keys, no anchors, no aliases, no merge keys, no tags, no
 * second document and no explicit null. This parser implements exactly that profile and
 * refuses everything else rather than guessing.
 *
 * The accepted subset covers block mappings, block sequences, flow mappings, flow
 * sequences, plain scalars and quoted scalars. Block scalars, anchors, aliases, merge keys
 * and tags are refused. Only the lower case words true and false are booleans, so the
 * words yes, no, on and off stay the strings that they are, and a sexagesimal such as
 * 12:30 stays a string.
 */
object StrictYaml {

    private val INTEGER = Regex("^[-+]?(0|[1-9][0-9]*)$")
    private val FLOAT = Regex("^[-+]?(\\.[0-9]+|[0-9]+(\\.[0-9]*)?)([eE][-+]?[0-9]+)?$")

    /**
     * Parses a document.
     *
     * @throws StrictYamlException when the document breaks the profile.
     */
    fun parse(text: String): JsonValue = Parser(text).parseDocument()

    /**
     * Parses a document and refuses an explicit null.
     *
     * No Phase 0 schema permits a null, so a null anywhere in a dossier document is a
     * refusal rather than a value that the schema may later reject.
     */
    fun parseStrict(text: String): JsonValue {
        val value = parse(text)
        if (containsNull(value)) {
            throw StrictYamlException("An explicit null is not permitted in a dossier document.")
        }
        return value
    }

    private fun containsNull(value: JsonValue): Boolean = when (value) {
        is JsonValue.Null -> true
        is JsonValue.Arr -> value.items.any { item -> containsNull(item) }
        is JsonValue.Obj -> value.fields.values.any { item -> containsNull(item) }
        else -> false
    }

    /** The parser of one document. */
    private class Parser(source: String) {

        private val lines: MutableList<String> = mutableListOf()
        private var index = 0

        init {
            if (source.isNotEmpty() && source[0] == BYTE_ORDER_MARK) {
                throw StrictYamlException("The document starts with a byte order mark.")
            }
            val normalised = source.replace(CRLF, LF.toString())
            if (normalised.contains(CR)) {
                throw StrictYamlException("The document contains a carriage return.")
            }
            lines.addAll(normalised.split(LF))
            checkMarkers()
        }

        /** Refuses a second document and a second end marker. */
        private fun checkMarkers() {
            var documents = 0
            var ended = false
            for ((position, line) in lines.withIndex()) {
                when (line.trim()) {
                    "---" -> {
                        documents++
                        if (documents > 1) {
                            throw StrictYamlException("The document holds more than one document.")
                        }
                    }

                    "..." -> {
                        if (ended) {
                            throw StrictYamlException("The document holds more than one end marker.")
                        }
                        ended = true
                        for (rest in position + 1 until lines.size) {
                            if (lines[rest].isNotBlank()) {
                                throw StrictYamlException("The document continues after its end marker.")
                            }
                        }
                        while (lines.isNotEmpty() && lines.last().isBlank()) {
                            lines.removeAt(lines.size - 1)
                        }
                        lines.removeAt(lines.size - 1)
                    }
                }
            }
        }

        /** Parses the whole document. */
        fun parseDocument(): JsonValue {
            skipIgnorable()
            if (index >= lines.size) {
                return JsonValue.Obj(emptyMap())
            }
            val value = parseBlock(indentOf(lines[index]))
            skipIgnorable()
            if (index < lines.size) {
                throw StrictYamlException("The line " + (index + 1) + " does not belong to the document.")
            }
            return value
        }

        /** Parses a block that starts at the given indentation. */
        private fun parseBlock(indent: Int): JsonValue {
            skipIgnorable()
            val line = peek() ?: return JsonValue.Obj(emptyMap())
            val trimmed = line.trimStart()
            return if (trimmed == "-" || trimmed.startsWith(DASH_PREFIX)) {
                parseSequence(indentOf(line))
            } else {
                parseMapping(indentOf(line))
            }
        }

        /** Parses a block mapping. */
        private fun parseMapping(indent: Int): JsonValue {
            val fields = LinkedHashMap<String, JsonValue>()
            while (true) {
                skipIgnorable()
                val line = peek() ?: break
                val currentIndent = indentOf(line)
                if (currentIndent < indent) {
                    break
                }
                if (currentIndent > indent) {
                    throw StrictYamlException("The line " + (index + 1) + " is indented too deeply.")
                }
                val trimmed = line.trimStart()
                if (trimmed == "-" || trimmed.startsWith(DASH_PREFIX)) {
                    break
                }
                val pair = splitKey(line)
                    ?: throw StrictYamlException("The line " + (index + 1) + " is not a mapping entry.")
                val (key, rest) = pair
                if (fields.containsKey(key)) {
                    throw StrictYamlException("The key '" + key + "' appears more than once.")
                }
                advance()
                fields[key] = parseValue(rest, indent)
            }
            return JsonValue.Obj(fields)
        }

        /** Parses a block sequence. */
        private fun parseSequence(indent: Int): JsonValue {
            val items = mutableListOf<JsonValue>()
            while (true) {
                skipIgnorable()
                val line = peek() ?: break
                val currentIndent = indentOf(line)
                if (currentIndent < indent) {
                    break
                }
                if (currentIndent > indent) {
                    throw StrictYamlException("The line " + (index + 1) + " is indented too deeply.")
                }
                val trimmed = line.trimStart()
                if (trimmed != "-" && !trimmed.startsWith(DASH_PREFIX)) {
                    break
                }
                val rest = if (trimmed == "-") "" else trimmed.removePrefix(DASH_PREFIX).trim()
                if (rest.isEmpty()) {
                    advance()
                    skipIgnorable()
                    val next = peek()
                    if (next != null && indentOf(next) > currentIndent) {
                        items += parseBlock(indentOf(next))
                    } else {
                        items += JsonValue.Null
                    }
                } else if (splitKey(rest) != null) {
                    // A compact mapping: the key of the first entry sits on the dash line.
                    val column = currentIndent + 2
                    lines[index] = " ".repeat(column) + rest
                    items += parseMapping(column)
                } else {
                    advance()
                    items += parseScalarOrFlow(rest)
                }
            }
            return JsonValue.Arr(items)
        }

        /** Parses the value of a mapping entry. */
        private fun parseValue(rest: String, indent: Int): JsonValue {
            val trimmed = rest.trim()
            if (trimmed.isNotEmpty()) {
                return parseScalarOrFlow(trimmed)
            }
            skipIgnorable()
            val next = peek()
            if (next != null) {
                val nextIndent = indentOf(next)
                val nextTrimmed = next.trimStart()
                if (nextIndent > indent) {
                    return parseBlock(nextIndent)
                }
                if (nextIndent == indent && (nextTrimmed == "-" || nextTrimmed.startsWith(DASH_PREFIX))) {
                    return parseSequence(indent)
                }
            }
            return JsonValue.Null
        }

        /** Parses a scalar or a flow collection. */
        private fun parseScalarOrFlow(text: String): JsonValue {
            val trimmed = text.trim()
            if (trimmed[0] == OPENING_BRACE) {
                val (value, end) = parseFlowMapping(trimmed, 0)
                requireOnlyComment(trimmed.substring(end))
                return value
            }
            if (trimmed[0] == OPENING_BRACKET) {
                val (value, end) = parseFlowSequence(trimmed, 0)
                requireOnlyComment(trimmed.substring(end))
                return value
            }
            if (trimmed[0] == DOUBLE_QUOTE) {
                val (value, end) = readQuoted(trimmed, 0)
                    ?: throw StrictYamlException("The quoted scalar is not closed.")
                requireOnlyComment(trimmed.substring(end))
                return JsonValue.Text(value)
            }
            if (trimmed[0] == SINGLE_QUOTE) {
                val (value, end) = readQuoted(trimmed, 0)
                    ?: throw StrictYamlException("The quoted scalar is not closed.")
                requireOnlyComment(trimmed.substring(end))
                return JsonValue.Text(value)
            }
            when (trimmed[0]) {
                '&' -> throw StrictYamlException("An anchor is not permitted in a dossier document.")
                '*' -> throw StrictYamlException("An alias is not permitted in a dossier document.")
                '!' -> throw StrictYamlException("A tag is not permitted in a dossier document.")
                '>' -> throw StrictYamlException("A folded scalar is not permitted in a dossier document.")
                '|' -> throw StrictYamlException("A literal scalar is not permitted in a dossier document.")
            }
            val plain = stripComment(trimmed).trim()
            return resolvePlain(plain)
        }

        /** Resolves a plain scalar under the core schema of YAML 1.2. */
        private fun resolvePlain(plain: String): JsonValue = when {
            plain.isEmpty() -> JsonValue.Null
            plain == "true" -> JsonValue.Bool(true)
            plain == "false" -> JsonValue.Bool(false)
            plain == "null" || plain == "~" -> JsonValue.Null
            INTEGER.matches(plain) -> JsonValue.Num(plain)
            FLOAT.matches(plain) -> JsonValue.Num(plain)
            else -> JsonValue.Text(plain)
        }

        /** Parses a flow mapping and returns the value and the position behind it. */
        private fun parseFlowMapping(text: String, start: Int): Pair<JsonValue, Int> {
            val fields = LinkedHashMap<String, JsonValue>()
            var position = skipFlowSpace(text, start + 1)
            if (position < text.length && text[position] == CLOSING_BRACE) {
                return JsonValue.Obj(fields) to position + 1
            }
            while (true) {
                position = skipFlowSpace(text, position)
                val (key, afterKey) = readFlowKey(text, position)
                position = skipFlowSpace(text, afterKey)
                if (position >= text.length || text[position] != COLON) {
                    throw StrictYamlException("A flow mapping entry has no value.")
                }
                position++
                position = skipFlowSpace(text, position)
                val (value, afterValue) = readFlowValue(text, position)
                position = afterValue
                if (fields.containsKey(key)) {
                    throw StrictYamlException("The key '" + key + "' appears more than once.")
                }
                fields[key] = value
                position = skipFlowSpace(text, position)
                if (position < text.length && text[position] == COMMA) {
                    position++
                    continue
                }
                if (position < text.length && text[position] == CLOSING_BRACE) {
                    return JsonValue.Obj(fields) to position + 1
                }
                throw StrictYamlException("A flow mapping is not closed.")
            }
        }

        /** Parses a flow sequence and returns the value and the position behind it. */
        private fun parseFlowSequence(text: String, start: Int): Pair<JsonValue, Int> {
            val items = mutableListOf<JsonValue>()
            var position = skipFlowSpace(text, start + 1)
            if (position < text.length && text[position] == CLOSING_BRACKET) {
                return JsonValue.Arr(items) to position + 1
            }
            while (true) {
                position = skipFlowSpace(text, position)
                val (value, afterValue) = readFlowValue(text, position)
                position = afterValue
                items += value
                position = skipFlowSpace(text, position)
                if (position < text.length && text[position] == COMMA) {
                    position++
                    continue
                }
                if (position < text.length && text[position] == CLOSING_BRACKET) {
                    return JsonValue.Arr(items) to position + 1
                }
                throw StrictYamlException("A flow sequence is not closed.")
            }
        }

        /** Reads the key of a flow mapping entry. */
        private fun readFlowKey(text: String, start: Int): Pair<String, Int> {
            if (start >= text.length) {
                throw StrictYamlException("A flow mapping entry has no key.")
            }
            if (text[start] == DOUBLE_QUOTE || text[start] == SINGLE_QUOTE) {
                val (value, end) = readQuoted(text, start)
                    ?: throw StrictYamlException("The quoted key is not closed.")
                return value to end
            }
            var position = start
            while (position < text.length && text[position] != COLON && text[position] != COMMA) {
                position++
            }
            return text.substring(start, position).trim() to position
        }

        /** Reads the value of a flow entry. */
        private fun readFlowValue(text: String, start: Int): Pair<JsonValue, Int> {
            if (start >= text.length) {
                throw StrictYamlException("A flow entry has no value.")
            }
            if (text[start] == OPENING_BRACE) {
                return parseFlowMapping(text, start)
            }
            if (text[start] == OPENING_BRACKET) {
                return parseFlowSequence(text, start)
            }
            if (text[start] == DOUBLE_QUOTE || text[start] == SINGLE_QUOTE) {
                val (value, end) = readQuoted(text, start)
                    ?: throw StrictYamlException("The quoted scalar is not closed.")
                return JsonValue.Text(value) to end
            }
            var position = start
            while (position < text.length && text[position] != COMMA && text[position] != CLOSING_BRACE &&
                text[position] != CLOSING_BRACKET
            ) {
                position++
            }
            val plain = text.substring(start, position).trim()
            return resolvePlain(plain) to position
        }

        /** Reads a quoted scalar and returns its value and the position behind it. */
        private fun readQuoted(text: String, start: Int): Pair<String, Int>? {
            val quote = text[start]
            val builder = StringBuilder()
            var position = start + 1
            while (position < text.length) {
                val character = text[position]
                if (character == quote) {
                    if (quote == SINGLE_QUOTE && position + 1 < text.length && text[position + 1] == SINGLE_QUOTE) {
                        builder.append(SINGLE_QUOTE)
                        position += 2
                        continue
                    }
                    return builder.toString() to position + 1
                }
                if (quote == DOUBLE_QUOTE && character == BACKSLASH) {
                    position++
                    if (position >= text.length) {
                        return null
                    }
                    when (text[position]) {
                        'n' -> builder.append(LF)
                        't' -> builder.append(TAB)
                        'r' -> builder.append(CR)
                        '"' -> builder.append(DOUBLE_QUOTE)
                        BACKSLASH -> builder.append(BACKSLASH)
                        '/' -> builder.append('/')
                        'u' -> {
                            val hex = text.substring(position + 1, minOf(position + 5, text.length))
                            val code = hex.toIntOrNull(16)
                                ?: throw StrictYamlException("The escape sequence is not hexadecimal.")
                            builder.append(code.toChar())
                            position += 4
                        }

                        else -> throw StrictYamlException("The escape sequence is not permitted.")
                    }
                    position++
                    continue
                }
                builder.append(character)
                position++
            }
            return null
        }

        /** Splits a mapping entry into its key and the rest of the line. */
        private fun splitKey(line: String): Pair<String, String>? {
            val trimmed = line.trimStart()
            if (trimmed.isEmpty()) {
                return null
            }
            var position = 0
            val key: String
            if (trimmed[0] == DOUBLE_QUOTE || trimmed[0] == SINGLE_QUOTE) {
                val quoted = readQuoted(trimmed, 0) ?: return null
                key = quoted.first
                position = quoted.second
                while (position < trimmed.length && trimmed[position] == ' ') {
                    position++
                }
                if (position >= trimmed.length || trimmed[position] != COLON) {
                    return null
                }
                position++
            } else {
                var found = -1
                var scan = 0
                while (scan < trimmed.length) {
                    val character = trimmed[scan]
                    if (character == COLON && (scan + 1 == trimmed.length || trimmed[scan + 1] == ' ')) {
                        found = scan
                        break
                    }
                    if (character == '#' && scan > 0 && trimmed[scan - 1] == ' ') {
                        break
                    }
                    scan++
                }
                if (found < 0) {
                    return null
                }
                key = trimmed.substring(0, found).trim()
                position = found + 1
            }
            if (key.isEmpty()) {
                return null
            }
            if (key == MERGE_KEY) {
                throw StrictYamlException("A merge key is not permitted in a dossier document.")
            }
            return key to trimmed.substring(position)
        }

        /** Removes a trailing comment from a plain scalar. */
        private fun stripComment(text: String): String {
            var position = 0
            while (position < text.length) {
                if (text[position] == '#' && (position == 0 || text[position - 1] == ' ')) {
                    return text.substring(0, position)
                }
                position++
            }
            return text
        }

        /** Refuses anything but a comment behind a closed scalar. */
        private fun requireOnlyComment(tail: String) {
            val rest = tail.trim()
            if (rest.isNotEmpty() && !rest.startsWith("#")) {
                throw StrictYamlException("There is text after a closed scalar.")
            }
        }

        /** Skips the spaces of a flow collection. */
        private fun skipFlowSpace(text: String, start: Int): Int {
            var position = start
            while (position < text.length && text[position] == ' ') {
                position++
            }
            return position
        }

        /** Skips the lines that carry no content. */
        private fun skipIgnorable() {
            while (index < lines.size) {
                val line = lines[index]
                if (line.isBlank() || line.trimStart().startsWith("#")) {
                    index++
                } else {
                    return
                }
            }
        }

        /** The current line, or null at the end of the document. */
        private fun peek(): String? = lines.getOrNull(index)

        /** Moves to the next line. */
        private fun advance() {
            index++
        }

        /** The indentation of a line. */
        private fun indentOf(line: String): Int = line.length - line.trimStart().length
    }

    private const val BYTE_ORDER_MARK: Char = 0xFEFF.toChar()
    private const val CR: Char = 13.toChar()
    private const val LF: Char = 10.toChar()
    private const val CRLF: String = "\r\n"
    private const val TAB: Char = 9.toChar()
    private const val BACKSLASH: Char = 92.toChar()
    private const val DOUBLE_QUOTE: Char = 34.toChar()
    private const val SINGLE_QUOTE: Char = 39.toChar()
    private const val COLON: Char = 58.toChar()
    private const val COMMA: Char = 44.toChar()
    private const val OPENING_BRACE: Char = 123.toChar()
    private const val CLOSING_BRACE: Char = 125.toChar()
    private const val OPENING_BRACKET: Char = 91.toChar()
    private const val CLOSING_BRACKET: Char = 93.toChar()
    private const val DASH_PREFIX: String = "- "

    /** The merge key of YAML, which the safe profile refuses. */
    private const val MERGE_KEY: String = "<<"
}
