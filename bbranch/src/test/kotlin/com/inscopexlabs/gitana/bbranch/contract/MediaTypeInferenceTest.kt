package com.inscopexlabs.gitana.bbranch.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The inference fills the chips of the deliverable editor, so the operator never has to
 * write a media type.
 */
class MediaTypeInferenceTest {

    @Test
    fun `a Kotlin file is a source file`() {
        val suggestion = MediaTypeInference.suggest("src/main/kotlin/Hello.kt")

        assertEquals("text/x-kotlin", suggestion.mediaType)
        assertEquals("brackets-balanced", suggestion.validator)
        assertEquals("utf-8", suggestion.encoding)
        assertEquals(MediaTypeInference.SOURCE_MAX_BYTES, suggestion.defaultMaxBytes)
        assertTrue(suggestion.known)
    }

    @Test
    fun `a JSON file is parsed`() {
        assertEquals("json-parse", MediaTypeInference.suggest("config/app.json").validator)
    }

    @Test
    fun `a Markdown file is a document`() {
        val suggestion = MediaTypeInference.suggest("docs/notes.md")

        assertEquals("text/markdown", suggestion.mediaType)
        assertEquals(MediaTypeInference.DOCUMENT_MAX_BYTES, suggestion.defaultMaxBytes)
    }

    @Test
    fun `a PNG file is binary`() {
        val suggestion = MediaTypeInference.suggest("assets/logo.png")

        assertEquals("image/png", suggestion.mediaType)
        assertEquals("base64", suggestion.encoding)
        assertEquals("png-signature", suggestion.validator)
        assertEquals(MediaTypeInference.BINARY_MAX_BYTES, suggestion.defaultMaxBytes)
    }

    @Test
    fun `an unknown extension is offered as plain text`() {
        val suggestion = MediaTypeInference.suggest("notes.unknownext")

        assertEquals("text/plain", suggestion.mediaType)
        assertFalse(suggestion.known)
    }

    @Test
    fun `the extension is read from the name of the file`() {
        assertEquals("kt", MediaTypeInference.extensionOf("src/main/kotlin/Hello.kt"))
        assertEquals("md", MediaTypeInference.extensionOf("docs/notes.MD"))
        assertEquals("", MediaTypeInference.extensionOf("README"))
    }
}
