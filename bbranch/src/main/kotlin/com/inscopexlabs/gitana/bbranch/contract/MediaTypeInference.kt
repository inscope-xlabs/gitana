package com.inscopexlabs.gitana.bbranch.contract

/**
 * What the setup wizard infers from the extension of a path.
 *
 * @property mediaType the media type of the file.
 * @property validator the validator that the content of the file has to pass.
 * @property encoding the encoding of the content; base64 for binary content.
 * @property defaultMaxBytes the size cap that the wizard offers.
 * @property known true when the extension is known to the wizard.
 */
data class MediaTypeSuggestion(
    val mediaType: String,
    val validator: String?,
    val encoding: String?,
    val defaultMaxBytes: Long,
    val known: Boolean,
)

/**
 * The inference of the media type, of the validator and of the size cap of a deliverable.
 *
 * The wizard uses it to fill the chips of the deliverable editor, so that the operator
 * never has to write a media type (addendum, stage 1).
 *
 * Standard 1, Stage 3: an unknown extension is offered as plain text instead of being
 * refused, so that the operator is never stuck with a file that cannot be declared.
 */
object MediaTypeInference {

    /** The size cap that the wizard offers for a source file. */
    const val SOURCE_MAX_BYTES: Long = 64L * 1024L

    /** The size cap that the wizard offers for a document. */
    const val DOCUMENT_MAX_BYTES: Long = 128L * 1024L

    /** The size cap that the wizard offers for a binary file. */
    const val BINARY_MAX_BYTES: Long = 1024L * 1024L

    private val suggestions: Map<String, MediaTypeSuggestion> = mapOf(
        "kt" to MediaTypeSuggestion("text/x-kotlin", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "kts" to MediaTypeSuggestion("text/x-kotlin", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "java" to MediaTypeSuggestion("text/x-java", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "js" to MediaTypeSuggestion("text/javascript", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "jsx" to MediaTypeSuggestion("text/javascript", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "ts" to MediaTypeSuggestion("text/typescript", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "tsx" to MediaTypeSuggestion("text/typescript", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "py" to MediaTypeSuggestion("text/x-python", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "go" to MediaTypeSuggestion("text/x-go", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "rs" to MediaTypeSuggestion("text/x-rust", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "sh" to MediaTypeSuggestion("text/x-shellscript", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "sql" to MediaTypeSuggestion("application/sql", "non-empty", "utf-8", SOURCE_MAX_BYTES, true),
        "json" to MediaTypeSuggestion("application/json", "json-parse", "utf-8", SOURCE_MAX_BYTES, true),
        "yaml" to MediaTypeSuggestion("application/yaml", "yaml-parse", "utf-8", SOURCE_MAX_BYTES, true),
        "yml" to MediaTypeSuggestion("application/yaml", "yaml-parse", "utf-8", SOURCE_MAX_BYTES, true),
        "xml" to MediaTypeSuggestion("application/xml", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "md" to MediaTypeSuggestion("text/markdown", "markdown-basic", "utf-8", DOCUMENT_MAX_BYTES, true),
        "markdown" to MediaTypeSuggestion("text/markdown", "markdown-basic", "utf-8", DOCUMENT_MAX_BYTES, true),
        "txt" to MediaTypeSuggestion("text/plain", "utf8-valid", "utf-8", DOCUMENT_MAX_BYTES, true),
        "csv" to MediaTypeSuggestion("text/csv", "utf8-valid", "utf-8", DOCUMENT_MAX_BYTES, true),
        "html" to MediaTypeSuggestion("text/html", "brackets-balanced", "utf-8", DOCUMENT_MAX_BYTES, true),
        "css" to MediaTypeSuggestion("text/css", "brackets-balanced", "utf-8", SOURCE_MAX_BYTES, true),
        "png" to MediaTypeSuggestion("image/png", "png-signature", "base64", BINARY_MAX_BYTES, true),
        "jpg" to MediaTypeSuggestion("image/jpeg", null, "base64", BINARY_MAX_BYTES, true),
        "jpeg" to MediaTypeSuggestion("image/jpeg", null, "base64", BINARY_MAX_BYTES, true),
        "gif" to MediaTypeSuggestion("image/gif", null, "base64", BINARY_MAX_BYTES, true),
        "pdf" to MediaTypeSuggestion("application/pdf", null, "base64", BINARY_MAX_BYTES, true),
    )

    /**
     * The suggestion for the path.
     *
     * An unknown extension is offered as plain text, and the wizard says so.
     */
    fun suggest(path: String): MediaTypeSuggestion {
        val extension = extensionOf(path)
        return suggestions[extension]
            ?: MediaTypeSuggestion("text/plain", "utf8-valid", "utf-8", SOURCE_MAX_BYTES, false)
    }

    /** The extension of the path, in lower case and without the dot. */
    fun extensionOf(path: String): String {
        val name = path.substringAfterLast('/')
        if (!name.contains('.')) {
            return ""
        }
        return name.substringAfterLast('.').lowercase()
    }

    /** The suggestions that the wizard offers, keyed by extension. */
    fun knownExtensions(): Set<String> = suggestions.keys
}
