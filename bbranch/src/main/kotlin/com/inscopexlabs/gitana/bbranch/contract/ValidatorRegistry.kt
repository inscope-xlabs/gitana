package com.inscopexlabs.gitana.bbranch.contract

import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * The result of the validation of one file.
 *
 * @property passed true when the content satisfies the validator.
 * @property message the reason of the result, in plain language.
 * @property line the line that carries the problem, when it is known.
 */
data class ValidationOutcome(
    val passed: Boolean,
    val message: String,
    val line: Int? = null,
)

/**
 * One validator of the content of a deliverable.
 *
 * The version of a validator is pinned in the contract, so that the same content is judged
 * the same way on every device and in every later run (addendum, stage 1).
 */
interface ContentValidator {

    /** The name of the validator, as it is written in the contract. */
    val id: String

    /** The version of the validator. */
    val version: Int

    /**
     * Checks the content.
     *
     * @param bytes the content of the file.
     * @return the result of the check.
     */
    fun validate(bytes: ByteArray): ValidationOutcome
}

/**
 * The registry of the validators that the POC knows.
 *
 * The registry is the only place that decides which validator names are known. A contract
 * that names a validator that is not in the registry is refused at publish time.
 *
 * Standard 1, Stage 3: a validator that cannot judge the content reports the reason
 * instead of throwing, so that one broken file never hides the other files.
 */
class ValidatorRegistry(validators: List<ContentValidator>) {

    private val byId: Map<String, ContentValidator> = validators.associateBy { it.id }

    /** The validator with the given name, or null when the name is not known. */
    fun find(id: String): ContentValidator? = byId[id]

    /** The names of the validators that the registry knows. */
    fun knownIds(): List<String> = byId.keys.sorted()

    /** The name of a validator with its version, as it is written in the contract. */
    fun describe(id: String): String? = byId[id]?.let { it.id + "@" + it.version }

    companion object {

        /** The registry with the validators of the POC. */
        fun builtIn(): ValidatorRegistry = ValidatorRegistry(
            listOf(
                Utf8ValidValidator(),
                NonEmptyValidator(),
                JsonParseValidator(),
                YamlParseValidator(),
                MarkdownBasicValidator(),
                PngSignatureValidator(),
                BracketsBalancedValidator(),
            ),
        )
    }
}

/** Accepts content that is valid UTF-8 text. */
class Utf8ValidValidator : ContentValidator {

    override val id: String = "utf8-valid"
    override val version: Int = 1

    override fun validate(bytes: ByteArray): ValidationOutcome {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(java.nio.ByteBuffer.wrap(bytes))
            ValidationOutcome(true, "The content is valid UTF-8.")
        } catch (failure: Exception) {
            ValidationOutcome(false, "The content is not valid UTF-8.")
        }
    }
}

/** Accepts content that is not empty. */
class NonEmptyValidator : ContentValidator {

    override val id: String = "non-empty"
    override val version: Int = 1

    override fun validate(bytes: ByteArray): ValidationOutcome =
        if (bytes.isEmpty()) {
            ValidationOutcome(false, "The file is empty.")
        } else {
            ValidationOutcome(true, "The file is not empty.")
        }
}

/** Accepts content that is a JSON document. */
class JsonParseValidator : ContentValidator {

    override val id: String = "json-parse"
    override val version: Int = 1

    override fun validate(bytes: ByteArray): ValidationOutcome = try {
        Json.parse(String(bytes, StandardCharsets.UTF_8))
        ValidationOutcome(true, "The file is valid JSON.")
    } catch (failure: JsonParseException) {
        ValidationOutcome(false, "The file is not valid JSON: " + failure.message)
    }
}

/**
 * Accepts content that looks like YAML.
 *
 * The check is deliberately conservative: it refuses a tab as the indentation, an
 * unclosed quote and a document that holds no key at all. It is not a full YAML parser, and
 * the contract says so by pinning the version of the validator.
 */
class YamlParseValidator : ContentValidator {

    override val id: String = "yaml-parse"
    override val version: Int = 1

    override fun validate(bytes: ByteArray): ValidationOutcome {
        val text = String(bytes, StandardCharsets.UTF_8)
        if (text.contains('\t')) {
            return ValidationOutcome(false, "The file holds a tab as the indentation.")
        }
        var quote: Char? = null
        text.forEach { character ->
            when {
                quote == null && (character == '"' || character == '\'') -> quote = character
                quote != null && character == quote -> quote = null
            }
        }
        if (quote != null) {
            return ValidationOutcome(false, "The file holds a quote that is never closed.")
        }
        val holdsAKey = text.lineSequence().any { line ->
            val trimmed = line.trim()
            trimmed.isNotEmpty() && !trimmed.startsWith("#") && trimmed.contains(':')
        }
        return if (holdsAKey) {
            ValidationOutcome(true, "The file looks like YAML.")
        } else {
            ValidationOutcome(false, "The file holds no key of the form name: value.")
        }
    }
}

/** Accepts content that is a Markdown document with at least one line of text. */
class MarkdownBasicValidator : ContentValidator {

    override val id: String = "markdown-basic"
    override val version: Int = 1

    override fun validate(bytes: ByteArray): ValidationOutcome {
        val text = String(bytes, StandardCharsets.UTF_8)
        if (text.contains('\u0000')) {
            return ValidationOutcome(false, "The file holds a null character.")
        }
        val holdsText = text.lineSequence().any { it.isNotBlank() }
        return if (holdsText) {
            ValidationOutcome(true, "The file holds Markdown text.")
        } else {
            ValidationOutcome(false, "The file holds no text.")
        }
    }
}

/** Accepts content that starts with the signature of a PNG file. */
class PngSignatureValidator : ContentValidator {

    override val id: String = "png-signature"
    override val version: Int = 1

    override fun validate(bytes: ByteArray): ValidationOutcome {
        val signature = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )
        if (bytes.size < signature.size) {
            return ValidationOutcome(false, "The file is too short to be a PNG file.")
        }
        val matches = signature.indices.all { index -> bytes[index] == signature[index] }
        return if (matches) {
            ValidationOutcome(true, "The file carries the signature of a PNG file.")
        } else {
            ValidationOutcome(false, "The file does not carry the signature of a PNG file.")
        }
    }
}

/**
 * Accepts source code whose brackets are balanced.
 *
 * The brackets inside a string, a character literal or a comment do not count. The check is
 * the lightweight stand-in for a parser of the source language.
 */
class BracketsBalancedValidator : ContentValidator {

    override val id: String = "brackets-balanced"
    override val version: Int = 1

    override fun validate(bytes: ByteArray): ValidationOutcome {
        val text = String(bytes, StandardCharsets.UTF_8)
        val stack = ArrayDeque<String>()
        var line = 1
        var index = 0
        while (index < text.length) {
            val character = text[index]
            when {
                character == '\n' -> line++
                character == '/' && index + 1 < text.length && text[index + 1] == '/' -> {
                    index = text.indexOf('\n', index).let { if (it < 0) text.length else it }
                    continue
                }
                character == '/' && index + 1 < text.length && text[index + 1] == '*' -> {
                    val end = text.indexOf("*/", index + 2)
                    if (end < 0) {
                        return ValidationOutcome(false, "A comment is never closed.", line)
                    }
                    line += text.substring(index, end).count { it == '\n' }
                    index = end + 2
                    continue
                }
                character == '"' || character == '\'' -> {
                    val closing = character
                    index++
                    while (index < text.length && text[index] != closing) {
                        if (text[index] == '\\') {
                            index++
                        }
                        if (index < text.length && text[index] == '\n') {
                            line++
                        }
                        index++
                    }
                    if (index >= text.length) {
                        return ValidationOutcome(false, "A literal is never closed.", line)
                    }
                }
                character == '(' || character == '[' || character == '{' ->
                    stack.addLast(character.toString())
                character == ')' || character == ']' || character == '}' -> {
                    val expected = when (character) {
                        ')' -> "("
                        ']' -> "["
                        else -> "{"
                    }
                    val open = stack.removeLastOrNull()
                    if (open != expected) {
                        return ValidationOutcome(false, "The bracket " + character + " has no match.", line)
                    }
                }
            }
            index++
        }
        if (stack.isNotEmpty()) {
            return ValidationOutcome(false, "The bracket " + stack.last() + " is never closed.", line)
        }
        return ValidationOutcome(true, "The brackets of the file are balanced.")
    }
}
