package com.inscopexlabs.gitana.bbranch.contract

/**
 * A minimal JSON reader and writer.
 *
 * The contract digest is computed over a canonical serialization, so the serialization has
 * to be deterministic and has to survive a parse and write again without changing a byte.
 * The reader and the writer of this file provide exactly that: the keys are written in
 * sorted order, the numbers keep the literal that was read, and nothing else is normalised
 * behind the back of the caller.
 *
 * The file exists because the platform offers a JSON implementation, but that one escapes
 * the forward slash and does not promise a stable order of the keys.
 *
 * Standard 2, Stage 5: the reader and the writer hold no state, so that a contract can be
 * built, serialized, digested and read again inside a unit test.
 */
sealed interface JsonValue {

    /** A string value. */
    data class Text(val value: String) : JsonValue

    /** A number value. The literal is kept, so that the canonical form stays stable. */
    data class Num(val literal: String) : JsonValue

    /** A boolean value. */
    data class Bool(val value: Boolean) : JsonValue

    /** The null value. */
    data object Null : JsonValue

    /** An array value. */
    data class Arr(val items: List<JsonValue>) : JsonValue

    /** An object value. */
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue
}

/**
 * The failure of a JSON document that cannot be read.
 */
class JsonParseException(message: String) : IllegalArgumentException(message)

/**
 * The reader and the writer of JSON documents.
 */
object Json {

    /**
     * Reads [text] and returns the value it holds.
     *
     * @throws JsonParseException when the document is not valid JSON.
     */
    fun parse(text: String): JsonValue = Reader(text).readDocument()

    /**
     * Writes [value] in the canonical form.
     *
     * The keys of an object are written in sorted order, so that the same value always
     * produces the same bytes.
     */
    fun write(value: JsonValue): String = StringBuilder().also { writeTo(it, value) }.toString()

    private fun writeTo(builder: StringBuilder, value: JsonValue) {
        when (value) {
            is JsonValue.Text -> writeString(builder, value.value)
            is JsonValue.Num -> builder.append(value.literal)
            is JsonValue.Bool -> builder.append(if (value.value) "true" else "false")
            is JsonValue.Null -> builder.append("null")
            is JsonValue.Arr -> {
                builder.append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) {
                        builder.append(',')
                    }
                    writeTo(builder, item)
                }
                builder.append(']')
            }
            is JsonValue.Obj -> {
                builder.append('{')
                value.fields.keys.sorted().forEachIndexed { index, key ->
                    if (index > 0) {
                        builder.append(',')
                    }
                    writeString(builder, key)
                    builder.append(':')
                    writeTo(builder, value.fields.getValue(key))
                }
                builder.append('}')
            }
        }
    }

    private fun writeString(builder: StringBuilder, value: String) {
        builder.append('"')
        for (character in value) {
            when {
                character == '"' -> builder.append("\\\"")
                character == BACKSLASH -> builder.append(BACKSLASH).append(BACKSLASH)
                character == '\n' -> builder.append(BACKSLASH).append('n')
                character == '\r' -> builder.append(BACKSLASH).append('r')
                character == '\t' -> builder.append(BACKSLASH).append('t')
                character < ' ' -> {
                    builder.append(BACKSLASH).append('u')
                    builder.append(character.code.toString(16).padStart(4, '0'))
                }
                else -> builder.append(character)
            }
        }
        builder.append('"')
    }

    /** The backslash character, used to build the escape sequences. */
    private const val BACKSLASH: Char = 92.toChar()

    /**
     * The reader of a JSON document.
     */
    private class Reader(private val text: String) {

        private var position = 0

        fun readDocument(): JsonValue {
            skipWhitespace()
            val value = readValue()
            skipWhitespace()
            if (position < text.length) {
                fail("Unexpected content after the document.")
            }
            return value
        }

        private fun readValue(): JsonValue {
            skipWhitespace()
            if (position >= text.length) {
                fail("The document ends unexpectedly.")
            }
            return when (val character = text[position]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> JsonValue.Text(readString())
                't' -> readLiteral("true", JsonValue.Bool(true))
                'f' -> readLiteral("false", JsonValue.Bool(false))
                'n' -> readLiteral("null", JsonValue.Null)
                else -> if (character == '-' || character.isDigit()) {
                    readNumber()
                } else {
                    fail("Unexpected character.")
                }
            }
        }

        private fun readObject(): JsonValue.Obj {
            expect('{')
            val fields = linkedMapOf<String, JsonValue>()
            skipWhitespace()
            if (peek() == '}') {
                position++
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                expect(':')
                fields[key] = readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> position++
                    '}' -> {
                        position++
                        return JsonValue.Obj(fields)
                    }
                    else -> fail("A comma or a closing brace was expected.")
                }
            }
        }

        private fun readArray(): JsonValue.Arr {
            expect('[')
            val items = mutableListOf<JsonValue>()
            skipWhitespace()
            if (peek() == ']') {
                position++
                return JsonValue.Arr(items)
            }
            while (true) {
                items += readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> position++
                    ']' -> {
                        position++
                        return JsonValue.Arr(items)
                    }
                    else -> fail("A comma or a closing bracket was expected.")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val builder = StringBuilder()
            while (true) {
                if (position >= text.length) {
                    fail("The string ends unexpectedly.")
                }
                when (val character = text[position]) {
                    '"' -> {
                        position++
                        return builder.toString()
                    }
                    BACKSLASH -> {
                        position++
                        if (position >= text.length) {
                            fail("The escape sequence ends unexpectedly.")
                        }
                        when (val escaped = text[position]) {
                            '"' -> builder.append('"')
                            BACKSLASH -> builder.append(BACKSLASH)
                            '/' -> builder.append('/')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'u' -> {
                                if (position + 4 >= text.length) {
                                    fail("The escape sequence ends unexpectedly.")
                                }
                                val code = text.substring(position + 1, position + 5).toIntOrNull(16)
                                    ?: fail("The escape sequence is not a valid code point.")
                                builder.append(code.toChar())
                                position += 4
                            }
                            else -> fail("The escape sequence is not known.")
                        }
                        position++
                    }
                    else -> {
                        if (character < ' ') {
                            fail("The string holds a control character.")
                        }
                        builder.append(character)
                        position++
                    }
                }
            }
        }

        private fun readNumber(): JsonValue.Num {
            val start = position
            if (peek() == '-') {
                position++
            }
            while (position < text.length && text[position].isDigit()) {
                position++
            }
            if (position < text.length && text[position] == '.') {
                position++
                while (position < text.length && text[position].isDigit()) {
                    position++
                }
            }
            if (position < text.length && (text[position] == 'e' || text[position] == 'E')) {
                position++
                if (position < text.length && (text[position] == '+' || text[position] == '-')) {
                    position++
                }
                while (position < text.length && text[position].isDigit()) {
                    position++
                }
            }
            val literal = text.substring(start, position)
            if (literal.isEmpty() || literal == "-") {
                fail("The number is not valid.")
            }
            return JsonValue.Num(literal)
        }

        private fun <T> readLiteral(literal: String, value: T): T {
            if (!text.startsWith(literal, position)) {
                fail("The literal is not valid.")
            }
            position += literal.length
            return value
        }

        private fun peek(): Char? = if (position < text.length) text[position] else null

        private fun expect(character: Char) {
            if (peek() != character) {
                fail("The character " + character + " was expected.")
            }
            position++
        }

        private fun skipWhitespace() {
            while (position < text.length && text[position].isWhitespace()) {
                position++
            }
        }

        private fun fail(message: String): Nothing =
            throw JsonParseException(message + " (position " + position + ")")
    }
}

/** Builds an object value out of the given pairs. */
fun jsonObject(vararg pairs: Pair<String, JsonValue>): JsonValue.Obj =
    JsonValue.Obj(linkedMapOf(*pairs))

/** Builds an array value out of the given items. */
fun jsonArray(items: List<JsonValue>): JsonValue.Arr = JsonValue.Arr(items)

/** The value of a string. */
fun String.toJson(): JsonValue.Text = JsonValue.Text(this)

/** The value of a whole number. */
fun Int.toJson(): JsonValue.Num = JsonValue.Num(this.toString())

/** The value of a whole number. */
fun Long.toJson(): JsonValue.Num = JsonValue.Num(this.toString())

/** The value of a flag. */
fun Boolean.toJson(): JsonValue.Bool = JsonValue.Bool(this)

/** The value of a list of strings. */
fun List<String>.toJson(): JsonValue.Arr = JsonValue.Arr(map { it.toJson() })

/**
 * The string of this value, or null when it is not a string.
 */
fun JsonValue.asString(): String? = (this as? JsonValue.Text)?.value

/**
 * The list of this value, or null when it is not an array.
 */
fun JsonValue.asArray(): List<JsonValue>? = (this as? JsonValue.Arr)?.items

/**
 * The object of this value, or null when it is not an object.
 */
fun JsonValue.asObject(): JsonValue.Obj? = this as? JsonValue.Obj

/**
 * The string of the field [key], or null when it is missing or not a string.
 */
fun JsonValue.Obj.string(key: String): String? = fields[key]?.asString()

/**
 * The list of the field [key], or null when it is missing or not an array.
 */
fun JsonValue.Obj.array(key: String): List<JsonValue>? = fields[key]?.asArray()

/**
 * The object of the field [key], or null when it is missing or not an object.
 */
fun JsonValue.Obj.obj(key: String): JsonValue.Obj? = fields[key] as? JsonValue.Obj

/**
 * The whole number of the field [key], or null when it is missing or not a number.
 */
fun JsonValue.Obj.long(key: String): Long? = (fields[key] as? JsonValue.Num)?.literal?.toLongOrNull()

/**
 * The flag of the field [key], or null when it is missing or not a flag.
 */
fun JsonValue.Obj.bool(key: String): Boolean? = (fields[key] as? JsonValue.Bool)?.value
