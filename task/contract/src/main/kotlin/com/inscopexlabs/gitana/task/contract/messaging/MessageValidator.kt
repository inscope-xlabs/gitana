package com.inscopexlabs.gitana.task.contract.messaging

/**
 * Single validator for the shared messaging format (plan revision 2).
 * Rejects unknown fields, wrong types, and repeated keys (via [StrictJson]).
 * A batch is all-or-nothing.
 */
object MessageValidator {

    /**
     * Parses and validates a request body. Returns [ValidationResult.Ok] only when
     * the entire batch is acceptable.
     */
    fun parseAndValidate(json: String): ValidationResult {
        if (!StrictJson.isStrictObject(json)) {
            return fail("VALIDATION_FAILED", "Request body is not valid JSON.")
        }
        val root = try {
            JsonReader(json).readObject()
        } catch (e: IllegalArgumentException) {
            return fail("VALIDATION_FAILED", e.message ?: "Request body is not valid JSON.")
        }

        val unknown = root.keys - setOf("v", "messages")
        if (unknown.isNotEmpty()) {
            return fail("VALIDATION_FAILED", "Unknown field(s): ${unknown.sorted().joinToString(", ")}.")
        }

        val v = root["v"]
        if (v !is JsonNumber || v.asInt() != MessageFormat.VERSION) {
            return fail("VALIDATION_FAILED", "v must be ${MessageFormat.VERSION}.")
        }

        val messagesNode = root["messages"]
        if (messagesNode !is JsonArray) {
            return fail("VALIDATION_FAILED", "messages must be an array.")
        }
        if (messagesNode.items.isEmpty() || messagesNode.items.size > MessageFormat.MAX_BATCH) {
            return fail(
                "VALIDATION_FAILED",
                "messages must hold 1 to ${MessageFormat.MAX_BATCH} items.",
            )
        }

        val parsed = ArrayList<IncomingMessage>(messagesNode.items.size)
        val seenRefs = HashSet<String>()
        for (item in messagesNode.items) {
            if (item !is JsonObject) {
                return fail("VALIDATION_FAILED", "each messages item must be an object.")
            }
            when (val one = validateOne(item, seenRefs)) {
                is ValidationResult.Fail -> return one
                is ValidationResult.Ok -> parsed.add(one.request.messages.single())
            }
        }
        return ValidationResult.Ok(MessageBatchRequest(MessageFormat.VERSION, parsed))
    }

    /** Validates an already-structured batch (no JSON). */
    fun validate(request: MessageBatchRequest): ValidationResult {
        if (request.version != MessageFormat.VERSION) {
            return fail("VALIDATION_FAILED", "v must be ${MessageFormat.VERSION}.")
        }
        if (request.messages.isEmpty() || request.messages.size > MessageFormat.MAX_BATCH) {
            return fail(
                "VALIDATION_FAILED",
                "messages must hold 1 to ${MessageFormat.MAX_BATCH} items.",
            )
        }
        val seen = HashSet<String>()
        for (m in request.messages) {
            val err = validateFields(m, seen)
            if (err != null) return ValidationResult.Fail(err)
        }
        return ValidationResult.Ok(request)
    }

    private fun validateOne(obj: JsonObject, seenRefs: MutableSet<String>): ValidationResult {
        val allowed = setOf("ref", "code", "text", "severity", "choices")
        val unknown = obj.keys - allowed
        if (unknown.isNotEmpty()) {
            return fail(
                "VALIDATION_FAILED",
                "Unknown field(s): ${unknown.sorted().joinToString(", ")}.",
            )
        }

        val refNode = obj["ref"]
        if (refNode !is JsonString) {
            return fail("VALIDATION_FAILED", "ref must be a string.")
        }
        val ref = refNode.value
        if (!MessageFormat.isValidRef(ref)) {
            return fail(
                "VALIDATION_FAILED",
                "ref must be 1 to ${MessageFormat.MAX_REF} letters or digits.",
                ref,
            )
        }
        if (!seenRefs.add(ref)) {
            return fail("VALIDATION_FAILED", "ref must be unique in the batch.", ref)
        }

        val codeNode = obj["code"]
        if (codeNode !is JsonString) {
            return fail("VALIDATION_FAILED", "code must be a string.", ref)
        }
        val code = MessageCode.fromWire(codeNode.value)
            ?: return fail("VALIDATION_FAILED", "code must be NOTE, ASK or DECIDE.", ref)

        val textNode = obj["text"]
        if (textNode !is JsonString) {
            return fail("VALIDATION_FAILED", "text must be a string.", ref)
        }
        val text = textNode.value.trim()
        if (text.isEmpty() || text.length > MessageFormat.MAX_TEXT) {
            return fail(
                "VALIDATION_FAILED",
                "text must be 1 to ${MessageFormat.MAX_TEXT} characters.",
                ref,
            )
        }

        var severity: MessageSeverity? = null
        if (obj.containsKey("severity")) {
            val s = obj["severity"]
            if (s !is JsonString) {
                return fail("VALIDATION_FAILED", "severity must be a string.", ref)
            }
            severity = MessageSeverity.fromWire(s.value)
                ?: return fail(
                    "VALIDATION_FAILED",
                    "severity must be info, warning or error.",
                    ref,
                )
        }

        var choices: List<String> = emptyList()
        if (obj.containsKey("choices")) {
            val c = obj["choices"]
            if (c !is JsonArray) {
                return fail("VALIDATION_FAILED", "choices must be an array of strings.", ref)
            }
            choices = c.items.map {
                if (it !is JsonString) {
                    return fail("VALIDATION_FAILED", "each choice must be a string.", ref)
                }
                it.value
            }
        }

        val msg = IncomingMessage(ref, code, text, severity, choices.map { it.trim() })
        val pure = validateCodeRules(msg)
        if (pure != null) return ValidationResult.Fail(pure)

        return ValidationResult.Ok(MessageBatchRequest(MessageFormat.VERSION, listOf(msg)))
    }

    private fun validateFields(m: IncomingMessage, seenRefs: MutableSet<String>): MessageError? {
        if (!MessageFormat.isValidRef(m.ref)) {
            return MessageError(
                "VALIDATION_FAILED",
                "ref must be 1 to ${MessageFormat.MAX_REF} letters or digits.",
                m.ref,
            )
        }
        if (!seenRefs.add(m.ref)) {
            return MessageError("VALIDATION_FAILED", "ref must be unique in the batch.", m.ref)
        }
        return validateCodeRules(m)
    }

    private fun validateCodeRules(m: IncomingMessage): MessageError? {
        val text = m.text.trim()
        if (text.isEmpty() || text.length > MessageFormat.MAX_TEXT) {
            return MessageError(
                "VALIDATION_FAILED",
                "text must be 1 to ${MessageFormat.MAX_TEXT} characters.",
                m.ref,
            )
        }
        when (m.code) {
            MessageCode.NOTE -> {
                if (m.severity == null) {
                    return MessageError(
                        "VALIDATION_FAILED",
                        "severity is required for NOTE.",
                        m.ref,
                    )
                }
                if (m.choices.isNotEmpty()) {
                    return MessageError(
                        "VALIDATION_FAILED",
                        "NOTE must not include choices.",
                        m.ref,
                    )
                }
            }
            MessageCode.ASK -> {
                if (m.severity != null) {
                    return MessageError(
                        "VALIDATION_FAILED",
                        "ASK must not include severity.",
                        m.ref,
                    )
                }
                if (m.choices.isNotEmpty()) {
                    return MessageError(
                        "VALIDATION_FAILED",
                        "ASK must not include choices.",
                        m.ref,
                    )
                }
            }
            MessageCode.DECIDE -> {
                if (m.severity != null) {
                    return MessageError(
                        "VALIDATION_FAILED",
                        "DECIDE must not include severity.",
                        m.ref,
                    )
                }
                if (m.choices.size !in 2..3) {
                    return MessageError(
                        "VALIDATION_FAILED",
                        "choices must hold 2 or 3 items.",
                        m.ref,
                    )
                }
                val trimmed = m.choices.map { it.trim() }
                if (trimmed.toSet().size != trimmed.size) {
                    return MessageError(
                        "VALIDATION_FAILED",
                        "choices must be distinct.",
                        m.ref,
                    )
                }
                for (c in trimmed) {
                    if (c.isEmpty() || c.length > MessageFormat.MAX_CHOICE) {
                        return MessageError(
                            "VALIDATION_FAILED",
                            "each choice must be 1 to ${MessageFormat.MAX_CHOICE} characters.",
                            m.ref,
                        )
                    }
                }
            }
        }
        return null
    }

    private fun fail(code: String, message: String, ref: String? = null) =
        ValidationResult.Fail(MessageError(code, message, ref))

    // --- Minimal JSON reader for our schema (no external JSON library) ---

    private sealed class JsonValue
    private data class JsonObject(val map: Map<String, JsonValue>) : JsonValue() {
        val keys: Set<String> get() = map.keys
        operator fun get(key: String): JsonValue? = map[key]
        fun containsKey(key: String) = map.containsKey(key)
    }
    private data class JsonArray(val items: List<JsonValue>) : JsonValue()
    private data class JsonString(val value: String) : JsonValue()
    private data class JsonNumber(val raw: String) : JsonValue() {
        fun asInt(): Int = raw.toInt()
    }
    private data class JsonBool(val value: Boolean) : JsonValue()
    private object JsonNull : JsonValue()

    private class JsonReader(private val text: String) {
        private var at = 0

        fun readObject(): JsonObject {
            skipWs()
            return readValue() as? JsonObject
                ?: throw IllegalArgumentException("Root must be an object.")
        }

        private fun readValue(): JsonValue {
            skipWs()
            return when (peek()) {
                '{' -> readObj()
                '[' -> readArr()
                '"' -> JsonString(readString())
                't' -> { expect("true"); JsonBool(true) }
                'f' -> { expect("false"); JsonBool(false) }
                'n' -> { expect("null"); JsonNull }
                in '0'..'9', '-' -> JsonNumber(readNumber())
                else -> throw IllegalArgumentException("Unexpected character.")
            }
        }

        private fun readObj(): JsonObject {
            expect('{')
            skipWs()
            if (take('}')) return JsonObject(emptyMap())
            val map = LinkedHashMap<String, JsonValue>()
            while (true) {
                skipWs()
                if (peek() != '"') throw IllegalArgumentException("Expected string key.")
                val key = readString()
                if (map.containsKey(key)) {
                    throw IllegalArgumentException("Repeated key: $key.")
                }
                skipWs()
                expect(':')
                map[key] = readValue()
                skipWs()
                if (take('}')) return JsonObject(map)
                expect(',')
            }
        }

        private fun readArr(): JsonArray {
            expect('[')
            skipWs()
            if (take(']')) return JsonArray(emptyList())
            val items = ArrayList<JsonValue>()
            while (true) {
                items.add(readValue())
                skipWs()
                if (take(']')) return JsonArray(items)
                expect(',')
            }
        }

        private fun readString(): String {
            expect('"')
            val out = StringBuilder()
            while (at < text.length) {
                val c = text[at++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (at >= text.length) throw IllegalArgumentException("Bad escape.")
                        when (val e = text[at++]) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (at + 4 > text.length) throw IllegalArgumentException("Bad unicode.")
                                val hex = text.substring(at, at + 4)
                                out.append(hex.toInt(16).toChar())
                                at += 4
                            }
                            else -> throw IllegalArgumentException("Bad escape.")
                        }
                    }
                    else -> {
                        if (c.code < 0x20) throw IllegalArgumentException("Control character in string.")
                        out.append(c)
                    }
                }
            }
            throw IllegalArgumentException("Unterminated string.")
        }

        private fun readNumber(): String {
            val start = at
            if (peek() == '-') at++
            if (peek() == '0') {
                at++
            } else {
                if (peek()?.digitToIntOrNull() == null) throw IllegalArgumentException("Bad number.")
                while (peek()?.digitToIntOrNull() != null) at++
            }
            if (peek() == '.') {
                at++
                if (peek()?.digitToIntOrNull() == null) throw IllegalArgumentException("Bad number.")
                while (peek()?.digitToIntOrNull() != null) at++
            }
            if (peek() == 'e' || peek() == 'E') {
                at++
                if (peek() == '+' || peek() == '-') at++
                if (peek()?.digitToIntOrNull() == null) throw IllegalArgumentException("Bad number.")
                while (peek()?.digitToIntOrNull() != null) at++
            }
            return text.substring(start, at)
        }

        private fun expect(s: String) {
            for (ch in s) {
                if (at >= text.length || text[at] != ch) {
                    throw IllegalArgumentException("Expected '$s'.")
                }
                at++
            }
        }

        private fun expect(c: Char) {
            skipWs()
            if (at >= text.length || text[at] != c) {
                throw IllegalArgumentException("Expected '$c'.")
            }
            at++
        }

        private fun take(c: Char): Boolean {
            skipWs()
            if (at < text.length && text[at] == c) {
                at++
                return true
            }
            return false
        }

        private fun peek(): Char? = text.getOrNull(at)

        private fun skipWs() {
            while (at < text.length && text[at].isWhitespace()) at++
        }
    }
}
